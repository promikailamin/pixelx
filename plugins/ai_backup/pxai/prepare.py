"""Turns the fetched sources into token shards.

Each record is one file: a header with the ids of the layouts it uses (the same
"facts" line PixelX sends when completing), then the code without comments.
Shard format, little endian: repeated [u16 header_len][u32 body_len][u16 * (header_len + body_len)],
xz compressed.
"""
import array
import hashlib
import lzma
import os
import random
import re
import struct
import sys
import xml.etree.ElementTree as ET

from tokenizer import Tokenizer, clean

VOCAB = 4096
SHARD_TOKENS = 12_000_000
MAX_TOKENS = int(os.environ.get("PXAI_MAX_TOKENS", 110_000_000))
ANDROID = "{http://schemas.android.com/apk/res/android}"
STRIP = re.compile(r'("(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])*\')|//[^\n]*|/\*.*?\*/', re.S)
LAYOUT_USE = re.compile(r"\bR\.layout\.(\w+)")


def strip_comments(text):
    text = STRIP.sub(lambda m: m.group(1) or "", text)
    lines = [ln.rstrip() for ln in text.split("\n")]
    out = []
    for ln in lines:
        if ln.startswith("package ") or (not ln and (not out or not out[-1])):
            continue
        out.append(ln)
    return "\n".join(out).strip("\n") + "\n"


def layout_ids(path):
    out = []
    try:
        for node in ET.parse(path).iter():
            i = node.get(ANDROID + "id")
            if i and i.startswith("@+id/"):
                out.append(node.tag.rsplit(".", 1)[-1] + " id=" + i[5:])
    except (ET.ParseError, OSError):
        pass
    return out


def facts(name, ids):
    return "// layout %s: %s\n" % (name, ", ".join(ids[:24]))


def usable(text):
    return 200 <= len(text) <= 120_000 and max(map(len, text.split("\n"))) <= 220


def files(root):
    """Yields (kind, header, body) for every useful file of one repository."""
    layouts, java = {}, []
    for base, dirs, names in os.walk(root):
        dirs.sort()
        if ".git" in dirs:
            dirs.remove(".git")
        folder = os.path.basename(base)
        for n in sorted(names):
            path = os.path.join(base, n)
            if n.endswith(".java"):
                java.append(path)
            elif n.endswith(".xml") and folder.startswith("layout"):
                if folder == "layout" or n[:-4] not in layouts:
                    layouts[n[:-4]] = path
    seen_ids = {name: layout_ids(path) for name, path in layouts.items()}
    for path in java:
        try:
            with open(path, encoding="utf-8", errors="replace") as f:
                body = strip_comments(clean(f.read()))
        except OSError:
            continue
        if not usable(body):
            continue
        header = ""
        for name in list(dict.fromkeys(LAYOUT_USE.findall(body)))[:3]:
            if seen_ids.get(name):
                header += facts(name, seen_ids[name])
        yield "java", header, body
    for name, path in layouts.items():
        if not os.path.isfile(path):
            continue
        with open(path, encoding="utf-8", errors="replace") as f:
            body = re.sub(r"<!--.*?-->|<\?xml.*?\?>", "", clean(f.read()), flags=re.S)
        body = re.sub(r"\n\s*\n+", "\n", body).strip("\n") + "\n"
        if usable(body):
            yield "xml", "", body


def main(src, out):
    random.seed(7)
    records, seen = [], set()
    for repo in sorted(os.listdir(src)):
        n = 0
        for kind, header, body in files(os.path.join(src, repo)):
            key = hashlib.sha1(body.encode()).digest()
            if key not in seen:
                seen.add(key)
                records.append((kind, header, body))
                n += 1
        print(repo, n, "files", flush=True)
    random.shuffle(records)
    # App-like files (they use a layout) come first so that the token limit never drops them.
    records.sort(key=lambda r: 0 if r[1] else 1)

    tok = Tokenizer.train((h + b for _, h, b in random.sample(records, min(12000, len(records)))), VOCAB)
    tok.save(os.path.join(out, "tokenizer.json"))
    print("vocabulary", tok.size, flush=True)

    val, train, total, with_facts = [], [], 0, 0
    for i, (kind, header, body) in enumerate(records):
        h, b = tok.encode(header)[:160], tok.encode(body)
        rec = struct.pack("<HI", len(h), len(b)) + array.array("H", h + b).tobytes()
        total += len(h) + len(b)
        with_facts += bool(h)
        (val if i % 100 == 0 else train).append((len(h) + len(b), rec))
        if total >= MAX_TOKENS:
            break
    random.shuffle(train)

    def write(name, recs):
        with lzma.open(os.path.join(out, name), "wb", preset=9) as f:
            for _, r in recs:
                f.write(r)
        print(name, round(os.path.getsize(os.path.join(out, name)) / 1e6, 1), "MB", flush=True)

    write("val.bin.xz", val)
    shard, size, index = [], 0, 0
    for r in train:
        shard.append(r)
        size += r[0]
        if size >= SHARD_TOKENS:
            write("train-%02d.bin.xz" % index, shard)
            shard, size, index = [], 0, index + 1
    if shard:
        write("train-%02d.bin.xz" % index, shard)
    print("files", len(train) + len(val), "tokens", total, "files with layout facts", with_facts)


def extend(src, data, prefix):
    """Adds shards of new sources to an existing data set, with the same tokenizer and check files."""
    from train import load                  # only needed here
    tok = Tokenizer.load(os.path.join(data, "tokenizer.json"))
    existing = sorted(n for n in os.listdir(data) if n.endswith(".bin.xz") and not n.startswith(prefix))
    seen = {hashlib.sha1(b.tobytes()).digest() for _, b in load(os.path.join(data, n) for n in existing)}
    records = []
    for repo in sorted(os.listdir(src)):
        n = 0
        for _, header, body in files(os.path.join(src, repo)):
            h, b = tok.encode(header)[:160], tok.encode(body)
            ids = array.array("H", b)
            key = hashlib.sha1(ids.tobytes()).digest()
            if key not in seen:
                seen.add(key)
                records.append(struct.pack("<HI", len(h), len(b)) + array.array("H", h + b).tobytes())
                n += 1
        print(repo, n, "new files", flush=True)
    random.Random(8).shuffle(records)
    shard, size, index, total = [], 0, 0, 0
    for i, rec in enumerate(records):
        shard.append(rec)
        size += (len(rec) - 6) // 2
        if size >= SHARD_TOKENS or i == len(records) - 1:
            name = "%s-%02d.bin.xz" % (prefix, index)
            with lzma.open(os.path.join(data, name), "wb", preset=9) as f:
                f.writelines(shard)
            total += size
            print(name, round(os.path.getsize(os.path.join(data, name)) / 1e6, 1), "MB", flush=True)
            shard, size, index = [], 0, index + 1
    print("added", len(records), "files,", total, "tokens")


if __name__ == "__main__":
    # prepare.py <src> <data>            builds the data set
    # prepare.py <src> <data> <prefix>   adds more sources as <prefix>-NN.bin.xz
    (extend if len(sys.argv) > 3 else main)(*sys.argv[1:])
