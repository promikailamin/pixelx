"""Trains inside a time budget on a CPU or GPU, checkpoints often, resumes, and exports.

    python train.py --data ../data --out ../out --hours 5
    python train.py --data ../data --probe          (only measure the machine)
"""
import argparse
import array
import json
import lzma
import math
import os
import struct
import subprocess
import time
from pathlib import Path

import numpy as np
import torch
import torch.nn.functional as F

from complete import score, score_fixes, score_repairs
from repair import Repairs
from export import export
from model import PRESETS, Model
from tokenizer import BOS, Tokenizer

NEWLINE = 10
BATCH = 32
AUTO = ("small", "medium")
# The large/xlarge models are trained over many runs: one learning-rate curve over all of them.
LARGE_TOKENS = 800_000_000
XLARGE_TOKENS = 2_000_000_000
# The second stage (--context data3): project facts and repairs, over a longer window.
CONTEXT, CONTEXT_TOKENS, FIX_SHARE = 768, 300_000_000, 0.2
# The third stage (--repair): repairs that say what is wrong, made afresh for every batch.
REPAIR_TOKENS, REPAIR_SHARE = 500_000_000, 0.35


def load(paths):
    records = []
    for p in paths:
        with lzma.open(p) as f:
            raw = f.read()
        at = 0
        while at < len(raw):
            h, b = struct.unpack_from("<HI", raw, at)
            at += 6
            ids = np.frombuffer(raw, "<u2", h + b, at)
            at += 2 * (h + b)
            records.append((ids[:h], ids[h:]))
    return records


class Batches:
    def __init__(self, records, ctx, seed, facts_weight=5, at_end=False):
        self.records, self.ctx, self.at_end = records, ctx, at_end
        self.rng = np.random.default_rng(seed)
        # Long files are seen more often; files that show layout ids five times more.
        w = np.array([len(b) * (facts_weight if len(h) > 12 else 1) for h, b in records], dtype=np.float64)
        self.total = np.cumsum(w / w.sum())
        self.starts = [np.concatenate(([0], np.flatnonzero(b[:-1] == NEWLINE) + 1)) for _, b in records]

    def __call__(self, batch=None):
        batch = batch or BATCH
        x = np.zeros((batch, self.ctx + 1), dtype=np.int64)
        y = np.full((batch, self.ctx + 1), -100, dtype=np.int64)
        picks = np.searchsorted(self.total, self.rng.random(batch))
        for row, i in enumerate(picks):
            header, body = self.records[min(i, len(self.records) - 1)]
            header = header[: self.ctx // 2]
            lines = self.starts[i]
            room = self.ctx - len(header)
            last = np.searchsorted(lines, max(len(body) - room // 2, 0), side="right")
            s = lines[self.rng.integers(0, max(last, 1))]
            if self.at_end:                         # a repair: the line to write is the last one
                first = np.searchsorted(lines, len(body) - room, side="left")
                s = lines[first] if first < len(lines) else len(body) - room
            seq = np.concatenate(([BOS], header, body[s:s + room]))
            x[row, : len(seq)] = seq
            y[row, : len(seq)] = seq
        return torch.from_numpy(x[:, :-1]), torch.from_numpy(y[:, 1:])


def machine():
    info = {"cpus": os.cpu_count(), "torch": torch.__version__, "threads": torch.get_num_threads()}
    try:
        text = Path("/proc/cpuinfo").read_text()
        info["cpu"] = text.split("model name")[1].split("\n")[0].strip(" \t:")
        info["flags"] = [f for f in ("avx2", "avx512f", "avx512_bf16", "amx_bf16") if f" {f}" in text]
        mem = Path("/proc/meminfo").read_text().split("MemTotal:")[1].split()[0]
        info["ram_gb"] = round(int(mem) / 1e6, 1)
    except (OSError, IndexError):
        pass
    return info


def loss_of(model, x, y, bf16):
    if x.is_cuda:                           # T4: half precision, not bfloat16
        context = torch.autocast("cuda", dtype=torch.float16)
    else:
        context = torch.autocast("cpu", dtype=torch.bfloat16, enabled=bf16)
    with context:
        logits = model(x)
    return F.cross_entropy(logits.float().flatten(0, 1), y.flatten())


def speed(preset, bf16, steps=12, seconds=45):
    """Training tokens per second of one preset, from a few steps or a fixed time, whichever ends first."""
    model = Model(PRESETS[preset])
    opt = torch.optim.AdamW(model.parameters(), 1e-3, fused=True)
    ctx = model.config["ctx"]
    x = torch.randint(128, 4096, (BATCH, ctx))
    start, done = None, 0
    for i in range(steps + 1):              # the first step only warms up
        loss_of(model, x, x, bf16).backward()
        opt.step()
        opt.zero_grad(set_to_none=True)
        if i == 0:
            start = time.time()
        else:
            done += 1
            if time.time() - start > seconds:
                break
    return BATCH * ctx * done / (time.time() - start), model.count()


def probe(hours, presets=AUTO):
    info = machine()
    print("machine", json.dumps(info), flush=True)
    # Without hardware support bfloat16 is emulated and many times slower: don't even try it.
    fast_bf16 = any(f in info.get("flags", []) for f in ("avx512_bf16", "amx_bf16"))
    results = {}
    for preset in presets:
        for bf16 in (False, True) if fast_bf16 else (False,):
            tps, params = speed(preset, bf16)
            results[(preset, bf16)] = tps
            print(f"{preset:7s} bf16={bf16!s:5s} {params / 1e6:.2f}M params {tps:7.0f} tokens/s "
                  f"-> {tps * hours * 3600 / 1e6:.0f}M tokens in {hours} h", flush=True)
    # The larger model only if it still reads the data set about 1.3 times.
    preset = presets[0]
    if len(presets) > 1 and "medium" in presets and max(v for (p, _), v in results.items() if p == "medium") * hours * 3600 >= 110e6:
        preset = "medium"
    bf16 = results.get((preset, True), 0) > results[(preset, False)] * 1.05
    # Half the "cpus" of a runner are second threads of a core; using them can cost speed.
    all_threads = torch.get_num_threads()
    half = max(1, all_threads // 2)
    torch.set_num_threads(half)
    tps = speed(preset, bf16)[0]
    print(f"{half} threads: {tps:.0f} tokens/s ({all_threads} threads: {results[(preset, bf16)]:.0f})", flush=True)
    if tps <= results[(preset, bf16)] * 1.05:
        torch.set_num_threads(all_threads)
    print("chosen:", preset, "bf16:", bf16, "threads:", torch.get_num_threads(), flush=True)
    return preset, bf16


def publish(files):
    tag = os.environ.get("PXAI_RELEASE")
    if tag:
        r = subprocess.run(["gh", "release", "upload", tag, *map(str, files), "--clobber"])
        print("published" if r.returncode == 0 else "publishing failed", flush=True)


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--data", default="data")
    p.add_argument("--out", default="out")
    p.add_argument("--hours", type=float, default=5.0)
    p.add_argument("--size", default="auto", choices=["auto", *PRESETS])
    p.add_argument("--resume", default="")
    p.add_argument("--probe", action="store_true")
    p.add_argument("--context", default="", help="data3/: run the second stage")
    p.add_argument("--repair", action="store_true", help="third stage, with --context")
    a = p.parse_args()
    began = time.time()
    torch.set_num_threads(os.cpu_count())
    torch.manual_seed(1)

    state = torch.load(a.resume, map_location="cpu") if a.resume and os.path.exists(a.resume) else None
    if a.probe:
        probe(a.hours, AUTO if a.size == "auto" else (a.size,))
        return
    # A checkpoint fixes the size, so only that one is measured.
    sizes = tuple(n for n, c in PRESETS.items() if state and c == state["config"])
    sizes = sizes or (AUTO if a.size == "auto" else (a.size,))
    gpu = torch.cuda.is_available()
    if gpu:
        preset, bf16 = sizes[0], False
        print("GPU", torch.cuda.get_device_name(0), flush=True)
    else:
        preset, bf16 = probe(a.hours, sizes)
    device = "cuda" if gpu else "cpu"
    data, out = Path(a.data), Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    tok = Tokenizer.load(data / "tokenizer.json")
    val = load([data / "val.bin.xz"])
    train = load(sorted(data.glob("train-*.bin.xz")))
    fixes, fix_val = [], []
    if a.context:
        more = Path(a.context)
        java = tok.encode("//:java\n")                 # data3 has its own, fuller, Java files
        train = [(h, b) for h, b in train if h[:len(java)].tolist() != java]
        train += load(sorted(more.glob("train-*.bin.xz")))
        fixes, fix_val = load(sorted(more.glob("fix-[0-9]*.bin.xz"))), load([more / "fix-val.bin.xz"])
        val = load([more / "val.bin.xz"])
    print("files", len(train), "tokens", sum(len(h) + len(b) for h, b in train), "repairs", len(fixes), flush=True)

    config = state["config"] if state else PRESETS[preset if a.size == "auto" else a.size]
    xlarge = config["dim"] >= 640
    large = config["dim"] >= 384
    step_size = (16 if xlarge else BATCH * 2) if gpu else (8 if xlarge else BATCH)
    if a.context:
        config = dict(config, ctx=CONTEXT)          # no weight depends on the window's length
        step_size = max(1, step_size * 384 // CONTEXT)
    model = Model(config).to(device)
    done_tokens = 0
    decay = [p for p in model.parameters() if p.dim() > 1]
    rest = [p for p in model.parameters() if p.dim() <= 1]
    peak = 6e-4 if xlarge else 1.5e-3 if large else 3e-3 if config["dim"] <= 192 else 2.2e-3
    target_tokens = XLARGE_TOKENS if xlarge else LARGE_TOKENS
    opt = torch.optim.AdamW([{"params": decay, "weight_decay": 0.1}, {"params": rest, "weight_decay": 0.0}],
                            lr=peak, betas=(0.9, 0.95), fused=True)
    if state:
        model.load_state_dict(state["model"])
        opt.load_state_dict(state["opt"])
        done_tokens = state["tokens"]
        if not large:
            peak *= 0.5
        print("resumed after", done_tokens, "tokens", flush=True)
    stage = "repair" if a.repair else "context" if a.context else "base"
    before = state.get("stage", "context" if "stage_start" in state else "base") if state else None
    stage_start = state.get("stage_start", done_tokens) if before == stage and a.context else done_tokens
    # New data in the folders: the curve starts again, or it would be read at the lowest rate.
    data_tokens = sum(len(h) + len(b) for h, b in train)
    if state and a.context and data_tokens > 1.1 * state.get("data_tokens", 0):
        stage_start = done_tokens
        print("more data than last time: the learning rate starts again", flush=True)
    stage_tokens, share = (REPAIR_TOKENS, REPAIR_SHARE) if a.repair else (CONTEXT_TOKENS, FIX_SHARE)
    print("model", config, f"{model.count() / 1e6:.2f}M parameters", "batch", step_size, flush=True)

    batches = Batches(train, config["ctx"], seed=done_tokens % 100003 + 1, facts_weight=2 if a.context else 5)
    repairs = Batches(fixes, config["ctx"], seed=done_tokens % 99991 + 3, facts_weight=1, at_end=True) if fixes else None
    check = Batches(val, config["ctx"], seed=2)
    held_out = None
    if a.repair:                                    # Java files only: their header starts "//:java"
        java_train = [(h, b) for h, b in train if h[:len(java)].tolist() == java]
        repairs = Repairs(java_train, tok, config["ctx"], seed=done_tokens % 99991 + 3)
        held_out = Repairs([r for r in val if r[0][:len(java)].tolist() == java], tok, config["ctx"], seed=4)
    fixed = [check() for _ in range(8)]          # stays on the CPU, with the int8 copy
    scaler = torch.amp.GradScaler("cuda", enabled=gpu)
    budget = a.hours * 3600 - 600 - (time.time() - began)  # the rest is for scoring and export
    start, step, running, last_save = time.time(), 0, None, time.time()

    def save(with_score):
        torch.save({"config": config, "model": model.state_dict(), "opt": opt.state_dict(),
                    "tokens": done_tokens, "stage_start": stage_start, "stage": stage,
                    "data_tokens": data_tokens}, out / "checkpoint.pt")
        model.eval()
        quantized = export(model, tok, out / "pixelx-ai.bin")
        with torch.no_grad():
            val_loss = sum(loss_of(quantized, x, y, False).item() for x, y in fixed) / len(fixed)
        report = dict(machine=machine(), config=config, parameters=model.count(), tokens=done_tokens,
                      val_loss_int8=round(val_loss, 4), model_bytes=(out / "pixelx-ai.bin").stat().st_size)
        if with_score:
            quantized.to(device)
            report["completion"] = score(quantized, tok, val, count=100 if large else 300)
            if held_out:
                report["repaired"] = score_repairs(quantized, held_out)
            elif fix_val:
                report["repaired"] = score_fixes(quantized, tok, fix_val)
        (out / "report.json").write_text(json.dumps(report, indent=1))
        print("report", json.dumps(report), flush=True)
        publish([out / "pixelx-ai.bin", out / "checkpoint.pt", out / "report.json"])
        model.train()

    while (elapsed := time.time() - start) < budget:
        if a.context:
            done = done_tokens - stage_start
            warm = min(1.0, (done + step_size * config["ctx"]) / 4e6)
            curve = 0.5 * (1 + math.cos(math.pi * min(done / stage_tokens, 1.0)))
            lr = (3e-4 if a.repair else 4e-4) * warm * max(0.1, curve)
        elif large:
            warm = min(1.0, (done_tokens + step_size * config["ctx"]) / 4e6)
            curve = 0.5 * (1 + math.cos(math.pi * min(done_tokens / target_tokens, 1.0)))
            lr = peak * warm * max(0.1, curve)
        else:
            warm = min(1.0, (step + 1) / 300)
            lr = peak * warm * (0.05 + 0.95 * 0.5 * (1 + math.cos(math.pi * elapsed / budget)))
        for g in opt.param_groups:
            g["lr"] = lr
        fix = repairs is not None and (step * share) % 1 + share >= 1
        x, y = (t.to(device) for t in (repairs if fix else batches)(step_size))
        loss = loss_of(model, x, y, bf16)
        scaler.scale(loss).backward()
        scaler.unscale_(opt)
        torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
        scaler.step(opt)
        scaler.update()
        opt.zero_grad(set_to_none=True)
        step += 1
        done_tokens += x.numel()
        running = loss.item() if running is None else 0.98 * running + 0.02 * loss.item()
        if step % (20 if large else 100) == 0 or step == 10:
            print(f"step {step} loss {running:.3f} lr {lr:.2e} tokens {done_tokens / 1e6:.1f}M "
                  f"{step * x.numel() / elapsed:.0f} tok/s {elapsed / 3600:.2f} h", flush=True)
        if time.time() - last_save > 1800:
            save(False)
            last_save = time.time()
    save(True)
    print("finished in", round((time.time() - began) / 3600, 2), "h", flush=True)


if __name__ == "__main__":
    main()
