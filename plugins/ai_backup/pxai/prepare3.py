"""Data for the second stage (data3/): Java files with project facts, and lines to repair.

    python pxai/prepare3.py <src> data3

Uses the tokenizer of data2/. A repair example ends in the broken line, marked "//?", followed
by the line as it should be.
"""
import array
import hashlib
import lzma
import os
import random
import re
import struct
import sys

from context import facts, members
from prepare import SHARD_TOKENS
from prepare2 import records_of
from tokenizer import Tokenizer

JAVA_TOKENS, FIXES = 48_000_000, 80_000
NAME = re.compile(r"\b[A-Za-z_]\w{2,}\b")
KEYWORDS = set("public private protected static final void new return class int boolean long float double "
               "if else for while this super null true false import try catch throw".split())


def break_line(line, names, rng):
    """One of the mistakes the editor underlines, or None if this line offers none."""
    words = [m for m in NAME.finditer(line) if m.group() not in KEYWORDS]
    kind = rng.randrange(8)
    if kind == 0 and line.rstrip().endswith(";"):
        return line.rstrip()[:-1]
    if kind == 1 and ")" in line:
        at = line.rindex(")")
        return line[:at] + line[at + 1:]
    if kind == 2 and '"' in line:
        at = line.rindex('"')
        return line[:at] + line[at + 1:]
    if not words:
        return None
    m = rng.choice(words)
    word = m.group()
    if kind == 3:                                   # two letters swapped
        i = rng.randrange(len(word) - 1)
        new = word[:i] + word[i + 1] + word[i] + word[i + 2:]
    elif kind == 4:                                 # a letter missing
        i = rng.randrange(1, len(word))
        new = word[:i] + word[i + 1:]
    elif kind == 5:                                 # wrong capital
        new = word[0].swapcase() + word[1:]
    elif kind == 6 and names:                       # another name of the file
        new = rng.choice(names)
    elif kind == 7 and "." in line:
        at = line.index(".")
        return line[:at] + line[at + 1:]
    else:
        return None
    return None if new == word else line[:m.start()] + new + line[m.end():]


def main(src, out):
    rng = random.Random(5)
    os.makedirs(out, exist_ok=True)
    tok = Tokenizer.load(os.path.join(os.path.dirname(os.path.abspath(out)), "data2", "tokenizer.json"))
    files, seen = [], set()
    for repo in sorted(os.listdir(src)):
        java = [(h, b) for kind, h, b in records_of(os.path.join(src, repo)) if kind == "java"]
        project = {}
        for _, body in java:
            for name, list_ in members(body).items():
                project.setdefault(name, list_)
        for header, body in java:
            key = hashlib.sha1(body.encode()).digest()
            if key not in seen:
                seen.add(key)
                files.append((header + facts(body, project), body))
        print(repo, len(java), flush=True)
    rng.shuffle(files)
    # Files that use other classes of their project are what this stage is about.
    files.sort(key=lambda r: 0 if "// class " in r[0] else 1)

    def record(header, ids):
        h = tok.encode(header)[:384]
        return len(h) + len(ids), struct.pack("<HI", len(h), len(ids)) + array.array("H", h + ids).tobytes()

    train, val, total = [], [], 0
    for i, (header, body) in enumerate(files):
        rec = record(header, tok.encode(body))
        (val if i % 100 == 50 else train).append(rec)
        total += rec[0]
        if total >= JAVA_TOKENS:
            break
    print("java with facts", len(train) + len(val), "files", total, "tokens", flush=True)

    fixes, fix_val, tries = [], [], 0
    while len(fixes) + len(fix_val) < FIXES and tries < FIXES * 6:
        tries += 1
        header, body = rng.choice(files)
        lines = body.split("\n")
        row = rng.randrange(len(lines))
        if len(lines[row].strip()) < 8 or lines[row].startswith("import "):
            continue
        broken = break_line(lines[row], sorted(set(NAME.findall(body)) - KEYWORDS), rng)
        if broken is None or broken == lines[row]:
            continue
        before = "\n".join(lines[max(0, row - 60):row])[-1800:]
        text = before + "\n//?" + broken + "\n" + lines[row] + "\n"
        rec = record(header, tok.encode(text))
        (fix_val if tries % 100 == 0 else fixes).append(rec)
    print("repairs", len(fixes) + len(fix_val), "tokens", sum(r[0] for r in fixes + fix_val), flush=True)

    def write(name, records):
        with lzma.open(os.path.join(out, name), "wb", preset=6) as f:
            f.writelines(r for _, r in records)
        print(name, round(os.path.getsize(os.path.join(out, name)) / 1e6, 1), "MB", flush=True)

    for prefix, records, checks in (("train", train, val), ("fix", fixes, fix_val)):
        write("val.bin.xz" if prefix == "train" else "fix-val.bin.xz", checks)
        rng.shuffle(records)
        shard, size, index = [], 0, 0
        for r in records:
            shard.append(r)
            size += r[0]
            if size >= SHARD_TOKENS:
                write("%s-%02d.bin.xz" % (prefix, index), shard)
                shard, size, index = [], 0, index + 1
        if shard:
            write("%s-%02d.bin.xz" % (prefix, index), shard)


if __name__ == "__main__":
    main(*sys.argv[1:])
