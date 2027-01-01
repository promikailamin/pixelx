"""Adds more code to data2/ and data3/ without touching the tokenizer or the existing shards, so
that a checkpoint can go on learning. Validation sets stay as they are, to compare models.

    python pxai/prepare_more.py <core> <apps>

<core> and <apps> are folders of fetched repositories; core (AndroidX, Material, the framework)
fills the limits first. New Java goes to data3/ with its project facts, everything else to data2/.
"""
import array
import glob
import hashlib
import lzma
import multiprocessing
import os
import random
import shutil
import struct
import sys

from context import facts, members
from prepare import SHARD_TOKENS
from prepare2 import records_of
from tokenizer import Tokenizer

LIMITS = {"java": 100_000_000, "kt": 60_000_000, "xml": 14_000_000, "cpp": 10_000_000,
          "build": 2_000_000}
CORE_SHARE = 0.6            # of a limit, at most, for the core libraries when apps can fill the rest


def digest(ids):
    return hashlib.sha1(array.array("H", ids).tobytes()).digest()


def existing(pattern):
    """The bodies the shards already hold."""
    seen = set()
    for path in glob.glob(pattern):
        with lzma.open(path) as f:
            raw = f.read()
        at = 0
        while at < len(raw):
            h, b = struct.unpack_from("<HI", raw, at)
            at += 6
            seen.add(hashlib.sha1(raw[at + 2 * h:at + 2 * (h + b)]).digest())
            at += 2 * (h + b)
    return seen


def start(path):
    global TOK
    TOK = Tokenizer.load(path)


def encode(repo):
    """[(kind, body digest, tokens, record, uses project classes)] of one repository (or module)."""
    records = list(records_of(repo))
    project = {}
    for kind, _, body in records:
        if kind == "java":
            for name, list_ in members(body).items():
                project.setdefault(name, list_)
    out = []
    for kind, header, body in records:
        if kind not in LIMITS:
            continue
        uses = False
        if kind == "java":
            more = facts(body, project)
            uses = bool(more)
            header += more
        h, b = TOK.encode(header)[:384 if kind == "java" else 192], TOK.encode(body)
        rec = struct.pack("<HI", len(h), len(b)) + array.array("H", h + b).tobytes()
        out.append((kind, digest(b), len(h) + len(b), rec, uses))
    return out


def modules(root, split):
    """The repositories of a folder; big ones ("split") are read one top folder at a time."""
    for name in sorted(os.listdir(root)):
        path = os.path.join(root, name)
        if not os.path.isdir(path):
            continue
        if split:
            subs = [os.path.join(path, s) for s in sorted(os.listdir(path))]
            for sub in [s for s in subs if os.path.isdir(s) and not s.endswith(".git")]:
                yield sub
        else:
            yield path


def licences(root, out):
    for repo in sorted(os.listdir(root)):
        folder = os.path.join(root, repo)
        for n in sorted(os.listdir(folder)) if os.path.isdir(folder) else []:
            if n.upper().startswith(("LICENSE", "NOTICE")) and os.path.isfile(os.path.join(folder, n)):
                shutil.copyfile(os.path.join(folder, n), os.path.join(out, "licenses", repo + "-" + n))


def main(core, apps):
    rng = random.Random(31)
    tok = os.path.abspath("data2/tokenizer.json")
    seen = existing("data2/*.bin.xz") | existing("data3/train-*.bin.xz") | existing("data3/val.bin.xz")
    print("already there:", len(seen), "files", flush=True)
    total = {k: 0 for k in LIMITS}
    chosen = {k: [] for k in LIMITS}
    with multiprocessing.Pool(os.cpu_count(), start, (tok,)) as pool:
        for root, split, share in ((core, True, CORE_SHARE), (apps, False, 1.0)):
            found = {k: [] for k in LIMITS}
            for n, results in enumerate(pool.imap(encode, list(modules(root, split)))):
                for kind, key, tokens, rec, uses in results:
                    if key not in seen:
                        seen.add(key)
                        found[kind].append((uses, tokens, rec))
                if n % 50 == 0:
                    print(root, n, {k: sum(t for _, t, _ in v) // 1_000_000 for k, v in found.items()},
                          flush=True)
            for kind, records in found.items():
                rng.shuffle(records)
                records.sort(key=lambda r: not r[0])      # files that show project classes first
                for _, tokens, rec in records:
                    if total[kind] >= LIMITS[kind] * share:
                        break
                    total[kind] += tokens
                    chosen[kind].append((tokens, rec))
            licences(root, "data2")
    for kind in LIMITS:
        print(kind, "added", len(chosen[kind]), "files", total[kind], "tokens", flush=True)

    def write(folder, records):
        rng.shuffle(records)
        index = len(glob.glob(folder + "/train-*.bin.xz"))
        shard, size = [], 0
        for tokens, rec in records + [(None, None)]:
            if rec is not None:
                shard.append(rec)
                size += tokens
            if shard and (rec is None or size >= SHARD_TOKENS):
                name = "%s/train-%02d.bin.xz" % (folder, index)
                with lzma.open(name, "wb", preset=6) as f:
                    f.writelines(shard)
                print(name, round(os.path.getsize(name) / 1e6, 1), "MB", flush=True)
                shard, size, index = [], 0, index + 1

    write("data3", chosen.pop("java"))
    write("data2", [r for records in chosen.values() for r in records])


if __name__ == "__main__":
    main(*sys.argv[1:])
