"""The multi-language data set (data2/): everything an Android project is made of, code only.

    python pxai/prepare2.py <src> data2

Comments, licence text, documents and string resources are left out. Every record starts with
a file-type line ("//:java", "//:kt", "//:xml", "//:cpp", "//:build", "//:json"), then, for
Java and Kotlin, the layout facts; PixelX has to send the same lines when completing.
"""
import array
import hashlib
import json
import lzma
import os
import random
import re
import shutil
import struct
import sys

from prepare import LAYOUT_USE, SHARD_TOKENS, facts, layout_ids, strip_comments, usable
from tokenizer import Tokenizer, clean

VOCAB = 8192
# Token limit of every file type.
LIMITS = {"java": 90_000_000, "kt": 50_000_000, "xml": 20_000_000, "cpp": 24_000_000,
          "build": 4_000_000, "json": 1_000_000}
SKIP_DIRS = {".git", "third_party", "thirdparty", "external", "node_modules"}
HASH_COMMENT = re.compile(r"(?m)^[ \t]*#.*\n?|[ \t]+#[^\"'\n]*$")
BINDING = re.compile(r"\b([A-Z]\w+?)Binding\b")


def kind_of(name, folder, path):
    ext = name.rsplit(".", 1)[-1]
    if ext in ("java", "kt"):
        return ext
    if ext in ("c", "cc", "cpp", "h", "hpp"):
        return "cpp"
    if ext in ("gradle", "kts", "aidl", "mk", "pro") or name == "CMakeLists.txt":
        return "build"
    if ext == "xml":
        in_res = "/res/" in path and not name.startswith(("string", "plurals", "arrays"))
        return "xml" if in_res or name == "AndroidManifest.xml" else None
    return None


def body_of(kind, name, text):
    text = clean(text)
    if kind == "xml":
        text = re.sub(r"<!--.*?-->|<\?xml.*?\?>", "", text, flags=re.S)
        text = re.sub(r"[ \t]*<(string|plurals|string-array)\b.*?</\1>", "", text, flags=re.S)
        return re.sub(r"\n\s*\n+", "\n", text).strip("\n") + "\n"
    if name.endswith((".mk", ".pro", ".txt")):
        return re.sub(r"\n\s*\n+", "\n", HASH_COMMENT.sub("", text)).strip("\n") + "\n"
    return strip_comments(text)


def layout_name(binding):
    return re.sub(r"(?<!^)(?=[A-Z])", "_", binding).lower()


def records_of(root):
    """Yields (kind, header, body) for every useful file of one repository."""
    layouts, found = {}, []
    for base, dirs, names in os.walk(root):
        dirs[:] = sorted(d for d in dirs if d not in SKIP_DIRS)
        folder = os.path.basename(base)
        for n in sorted(names):
            path = os.path.join(base, n)
            kind = kind_of(n, folder, path)
            if not kind or os.path.islink(path):
                continue
            found.append((kind, n, path))
            if kind == "xml" and folder.startswith("layout") and (folder == "layout" or n[:-4] not in layouts):
                layouts[n[:-4]] = path
    ids = {name: layout_ids(path) for name, path in layouts.items()}
    for kind, name, path in found:
        try:
            if os.path.getsize(path) > 200_000:
                continue
            with open(path, encoding="utf-8", errors="replace") as f:
                body = body_of(kind, name, f.read())
        except OSError:
            continue
        if not (usable(body) or (kind in ("xml", "build") and 60 <= len(body) < 200)):
            continue
        header = "//:%s\n" % kind
        if kind in ("java", "kt"):
            used = LAYOUT_USE.findall(body) + [layout_name(b) for b in BINDING.findall(body)]
            for layout in [u for u in dict.fromkeys(used) if ids.get(u)][:3]:
                header += facts(layout, ids[layout])
        yield kind, header, body


def configs(count):
    """PixelX's config.json files, made up from the keys PixelX reads."""
    rng = random.Random(11)
    words = ["notes", "todo", "player", "chat", "weather", "editor", "game", "shop", "camera", "music"]
    for _ in range(count):
        word = rng.choice(words)
        package = "%s.%s.%s" % (rng.choice(["com", "pro", "org", "io"]), rng.choice(["example", "app", "dev"]), word)
        values = [
            ("package", package), ("applicationId", package), ("versionCode", rng.randint(1, 60)),
            ("versionName", "%d.%d" % (rng.randint(1, 4), rng.randint(0, 9))),
            ("minSdk", rng.choice([21, 23, 24, 26, 28, 29])), ("targetSdk", rng.choice([33, 34, 35, 36])),
            ("debuggable", rng.random() < 0.5), ("androidx", rng.random() < 0.8), ("ndk", rng.random() < 0.3),
            ("javaVersion", rng.choice(["1.8", "11", "17"])), ("viewBinding", rng.random() < 0.7),
            ("buildConfig", rng.random() < 0.7), ("minify", rng.random() < 0.3),
            ("abiFilters", rng.sample(["arm64-v8a", "armeabi-v7a", "x86_64"], rng.randint(1, 2))),
            ("libraryName", word), ("cppStandard", rng.choice(["c++17", "c++20"])),
            ("cppFlags", ["-O2", "-fexceptions"]), ("ldFlags", ["-llog"]),
            ("dependencies", rng.sample([
                "androidx.appcompat:appcompat:1.7.0", "androidx.core:core:1.13.1",
                "androidx.recyclerview:recyclerview:1.3.2", "com.google.android.material:material:1.12.0",
                "com.squareup.okhttp3:okhttp:4.12.0", "com.google.code.gson:gson:2.11.0",
                "androidx.room:room-runtime:2.6.1", "com.squareup.retrofit2:retrofit:2.11.0"], rng.randint(1, 4))),
        ]
        keep = [values[0]] + [v for v in values[1:] if rng.random() < 0.45]
        yield "json", "//:json\n", json.dumps(dict(keep), indent=4) + "\n"


def main(src, out):
    random.seed(7)
    os.makedirs(os.path.join(out, "licenses"), exist_ok=True)
    by_kind, seen = {k: [] for k in LIMITS}, set()

    def add(kind, header, body):
        key = hashlib.sha1(body.encode()).digest()
        if key not in seen:
            seen.add(key)
            by_kind[kind].append((header, body))

    for repo in sorted(os.listdir(src)):
        root = os.path.join(src, repo)
        for n in sorted(os.listdir(root)):
            if n.upper().startswith(("LICENSE", "NOTICE")) and os.path.isfile(os.path.join(root, n)):
                shutil.copyfile(os.path.join(root, n), os.path.join(out, "licenses", repo + "-" + n))
        for record in records_of(root):
            add(*record)
    for record in configs(6000):
        add(*record)
    for kind, records in by_kind.items():
        random.shuffle(records)
        # Files that show layout ids first, so that the limit never drops them.
        records.sort(key=lambda r: 0 if "// layout" in r[0] else 1)
        print(kind, len(records), "files", sum(len(b) for _, b in records) // 1_000_000, "MB", flush=True)

    sample = []
    for kind, share in (("java", 7000), ("kt", 6000), ("xml", 3000), ("cpp", 3000), ("build", 800), ("json", 200)):
        records = by_kind[kind]
        sample += random.sample(records, min(share, len(records)))
    tok = Tokenizer.train((h + b for h, b in sample), VOCAB)
    tok.save(os.path.join(out, "tokenizer.json"))
    print("vocabulary", tok.size, flush=True)

    val, train, totals = [], [], {}
    for kind, records in by_kind.items():
        total = 0
        for i, (header, body) in enumerate(records):
            h, b = tok.encode(header)[:192], tok.encode(body)
            rec = struct.pack("<HI", len(h), len(b)) + array.array("H", h + b).tobytes()
            total += len(h) + len(b)
            (val if i % 100 == 50 else train).append((len(h) + len(b), rec))
            if total >= LIMITS[kind]:
                break
        totals[kind] = total
        print(kind, total, "tokens", flush=True)
    random.shuffle(val)
    random.shuffle(train)

    def write(name, recs):
        with lzma.open(os.path.join(out, name), "wb", preset=6) as f:
            f.writelines(r for _, r in recs)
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
    print("files", len(train) + len(val), "tokens", sum(totals.values()))


if __name__ == "__main__":
    main(*sys.argv[1:])
