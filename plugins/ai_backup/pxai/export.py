"""Writes the model the phone loads: tokenizer merges and int8 weights (one scale per row).

    python export.py checkpoint.pt ../data/tokenizer.json pixelx-ai.bin
"""
import struct
import sys

import numpy as np
import torch

from model import Model
from tokenizer import Tokenizer


def matrix(f, t):
    a = t.detach().cpu().float().numpy()
    scale = np.maximum(np.abs(a).max(axis=1), 1e-8) / 127.0
    q = np.clip(np.rint(a / scale[:, None]), -127, 127).astype(np.int8)
    f.write(struct.pack("<ii", *a.shape))
    f.write(scale.astype("<f4").tobytes())
    f.write(q.tobytes())
    return torch.from_numpy(q.astype(np.float32) * scale.astype(np.float32)[:, None])


def vector(f, t):
    f.write(t.detach().cpu().float().numpy().astype("<f4").tobytes())


def export(model, tok, path):
    """Returns a copy of the model with exactly the weights that were written."""
    c = model.config
    quantized = Model(c)
    quantized.load_state_dict({k: v.detach().cpu() for k, v in model.state_dict().items()})
    with open(path, "wb") as f, torch.no_grad():
        f.write(b"PXAI")
        f.write(struct.pack("<7i", 1, c["vocab"], c["dim"], c["layers"], c["heads"], c["ff"], c["ctx"]))
        for i in range(c["vocab"] - 128):
            a, b = tok.merges[i] if i < len(tok.merges) else (0, 0)
            f.write(struct.pack("<HH", a, b))
        quantized.emb.weight.copy_(matrix(f, quantized.emb.weight))
        for b in quantized.blocks:
            vector(f, b.n1.weight)
            for layer in (b.qkv, b.o):
                layer.weight.copy_(matrix(f, layer.weight))
            vector(f, b.n2.weight)
            for layer in (b.g, b.u, b.d):
                layer.weight.copy_(matrix(f, layer.weight))
        vector(f, quantized.norm.weight)
    return quantized.eval()


if __name__ == "__main__":
    state = torch.load(sys.argv[1], map_location="cpu")
    model = Model(state["config"])
    model.load_state_dict(state["model"])
    export(model, Tokenizer.load(sys.argv[2]), sys.argv[3])
