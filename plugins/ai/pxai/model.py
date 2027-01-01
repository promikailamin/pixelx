"""The model: a tiny causal transformer (RoPE, RMSNorm, gated feed-forward, tied embeddings).

The Java twin is plugin/.../Model.java: keep both in step.
"""
import torch
import torch.nn as nn
import torch.nn.functional as F

PRESETS = {
    "small": dict(vocab=4096, dim=192, layers=6, heads=6, ff=512, ctx=256),
    "medium": dict(vocab=4096, dim=256, layers=6, heads=8, ff=640, ctx=256),
    # ~28M parameters, for the multi-language data of data2/. Never chosen by "auto".
    "large": dict(vocab=8192, dim=448, layers=10, heads=7, ff=1216, ctx=384),
    # ~98.3M parameters (int8 ~98 MB), Android code-only model for Kaggle T4 GPU training.
    "xlarge": dict(vocab=8192, dim=768, layers=12, heads=12, ff=2304, ctx=512),
}


class Norm(nn.Module):
    def __init__(self, dim):
        super().__init__()
        self.weight = nn.Parameter(torch.ones(dim))

    def forward(self, x):
        return x * torch.rsqrt(x.pow(2).mean(-1, keepdim=True) + 1e-6) * self.weight


def rotary(dim, length):
    freq = 10000.0 ** (-torch.arange(0, dim, 2).float() / dim)
    angle = torch.outer(torch.arange(length).float(), freq)
    return angle.cos(), angle.sin()


def rotate(x, cos, sin):
    a, b = x[..., 0::2], x[..., 1::2]
    return torch.stack((a * cos - b * sin, a * sin + b * cos), -1).flatten(-2)


class Block(nn.Module):
    def __init__(self, c):
        super().__init__()
        dim, ff = c["dim"], c["ff"]
        self.heads = c["heads"]
        self.n1, self.n2 = Norm(dim), Norm(dim)
        self.qkv = nn.Linear(dim, 3 * dim, bias=False)
        self.o = nn.Linear(dim, dim, bias=False)
        self.g = nn.Linear(dim, ff, bias=False)
        self.u = nn.Linear(dim, ff, bias=False)
        self.d = nn.Linear(ff, dim, bias=False)

    def forward(self, x, cos, sin):
        b, t, d = x.shape
        q, k, v = self.qkv(self.n1(x)).view(b, t, 3, self.heads, d // self.heads).permute(2, 0, 3, 1, 4)
        a = F.scaled_dot_product_attention(rotate(q, cos, sin), rotate(k, cos, sin), v, is_causal=True)
        x = x + self.o(a.transpose(1, 2).reshape(b, t, d))
        h = self.n2(x)
        return x + self.d(F.silu(self.g(h)) * self.u(h))


class Model(nn.Module):
    def __init__(self, config):
        super().__init__()
        self.config = config
        self.emb = nn.Embedding(config["vocab"], config["dim"])
        self.blocks = nn.ModuleList(Block(config) for _ in range(config["layers"]))
        self.norm = Norm(config["dim"])
        for name, p in self.named_parameters():
            if p.dim() > 1:
                out = name.endswith(("o.weight", "d.weight"))
                nn.init.normal_(p, 0, 0.02 / (2 * config["layers"]) ** 0.5 if out else 0.02)
        cos, sin = rotary(config["dim"] // config["heads"], config["ctx"])
        self.register_buffer("cos", cos, persistent=False)
        self.register_buffer("sin", sin, persistent=False)

    def forward(self, ids):
        t = ids.shape[1]
        x = self.emb(ids)
        for block in self.blocks:
            x = block(x, self.cos[:t], self.sin[:t])
        return F.linear(self.norm(x), self.emb.weight)

    def count(self):
        return sum(p.numel() for p in self.parameters())
