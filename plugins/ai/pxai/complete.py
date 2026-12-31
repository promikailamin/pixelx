"""Line completion the way the phone does it (greedy, with token healing) and how good it is."""
import random
import re

import numpy as np
import torch

from repair import CODES
from tokenizer import BOS

NEWLINE = 10
HEAL = re.compile(r"(?:[A-Z]?[a-z]+|[A-Z]+| +)$")


def complete(model, tok, header, prefix, max_tokens=24, min_prob=0.3):
    """Returns the rest of the cursor line, as far as the model is sure enough."""
    ctx = model.config["ctx"]
    m = HEAL.search(prefix)
    heal = m.group() if m else ""
    head = tok.encode(header)[:ctx // 2]
    body = tok.encode(prefix[:len(prefix) - len(heal)][-4000:])
    room = ctx - max_tokens - len(head) - 1
    if len(body) > room:
        start = len(body) - room
        while start < len(body) and body[start - 1] != NEWLINE:
            start += 1
        body = body[start:] if start < len(body) else body[-room:]
    ids = [BOS] + head + body
    out = ""
    for _ in range(max_tokens):
        with torch.no_grad():
            p = model(torch.tensor([ids], device=model.emb.weight.device))[0, -1].float().softmax(-1).cpu()
        if heal:
            mask = torch.tensor([bool(t) and (t.startswith(heal) or heal.startswith(t)) for t in tok.text])
            p = p * mask[:p.numel()]
            p = p / p.sum().clamp_min(1e-9)
        prob, best = p.max(-1)
        best = int(best)
        if best in (BOS, NEWLINE) or float(prob) < min_prob:
            break
        ids.append(best)
        text = tok.text[best]
        if heal:
            used = min(len(heal), len(text))
            heal, text = heal[used:], text[used:]
        out += text
    return out


def samples(records, tok, count, seed=1):
    """(header, prefix, rest of line) triples cut at random places of held-out files."""
    rng = random.Random(seed)
    out = []
    while len(out) < count:
        header, body = rng.choice(records)
        lines = tok.decode(body.tolist()).split("\n")
        if len(lines) < 8:
            continue
        row = rng.randrange(3, len(lines))
        line = lines[row]
        indent = len(line) - len(line.lstrip())
        if len(line.strip()) < 12:
            continue
        col = rng.randrange(indent + 3, len(line) - 3)
        out.append((tok.decode(header.tolist()), "\n".join(lines[:row] + [line[:col]]), line[col:]))
    return out


def score(model, tok, records, count=300, thresholds=(0.3, 0.6)):
    report = {}
    cases = samples(records, tok, count)
    for t in thresholds:
        shown = right = whole = 0
        for header, prefix, rest in cases:
            got = complete(model, tok, header, prefix, min_prob=t)
            if got.strip():
                shown += 1
                right += rest.startswith(got)
                whole += got == rest
        report[str(t)] = dict(
            shown=round(shown / count, 3),
            correct_when_shown=round(right / max(shown, 1), 3),
            whole_line=round(whole / count, 3),
        )
    return report


def score_fixes(model, tok, records, count=60):
    """How often the broken line of a held-out example comes back exactly as it was."""
    ctx, right, tried = model.config["ctx"], 0, 0
    for header, body in records[:count]:
        lines = tok.decode(body.tolist()).rstrip("\n").split("\n")
        prompt = tok.encode("\n".join(lines[:-1]) + "\n")
        ids = [BOS] + tok.encode(tok.decode(header.tolist())) + prompt[-(ctx // 2):]
        out = []
        for _ in range(64):
            if len(ids) >= ctx:
                break
            with torch.no_grad():
                logits = model(torch.tensor([ids], device=model.emb.weight.device))[0, -1]
            best = int(logits.argmax())
            if best in (BOS, NEWLINE):
                break
            ids.append(best)
            out.append(best)
        tried += 1
        right += tok.decode(out) == lines[-1]
    return round(right / max(tried, 1), 3)


def score_repairs(model, source, count=30):
    """For every kind of error, how often the broken line comes back exactly as it was."""
    ctx, out = model.config["ctx"], {}
    source.rng = np.random.default_rng(4)           # the same examples every time
    for code in CODES:
        right = 0
        for _ in range(count):
            header, prompt, target, _ = source.one(only=code)
            ids, made = [BOS] + header + prompt, []
            while len(made) < 64 and len(ids) < ctx:
                with torch.no_grad():
                    logits = model(torch.tensor([ids], device=model.emb.weight.device))[0, -1]
                best = int(logits.argmax())
                if best in (BOS, NEWLINE):
                    break
                ids.append(best)
                made.append(best)
            right += made == target[:-1]
        out[code] = round(right / count, 3)
    out["all"] = round(sum(out.values()) / len(CODES), 3)
    return out
