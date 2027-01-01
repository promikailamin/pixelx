"""Byte-level BPE for code. The Java twin is plugin/.../Tokenizer.java: keep both in step.

Text is ASCII only (tabs become four spaces, anything else non-ASCII becomes '?').
Id 0 is the start-of-file mark, ids 1..127 are the ASCII characters, merges follow.
"""
import heapq
import json
import re
from collections import Counter, defaultdict

BOS = 0
BASE = 128
PIECE = re.compile(r"[A-Z]?[a-z]+|[A-Z]+(?![a-z])|[0-9]| +|\n|[^A-Za-z0-9 \n]")


def clean(text):
    text = text.replace("\r", "").replace("\t", "    ").replace("\0", "")
    return text.encode("ascii", "replace").decode("ascii")


class Tokenizer:
    def __init__(self, merges):
        self.merges = [tuple(m) for m in merges]
        self.rank = {m: BASE + i for i, m in enumerate(self.merges)}
        self.text = [""] + [chr(i) for i in range(1, BASE)]
        for a, b in self.merges:
            self.text.append(self.text[a] + self.text[b])
        self.cache = {}

    @property
    def size(self):
        return len(self.text)

    def piece(self, word):
        out = self.cache.get(word)
        if out is None:
            ids = [ord(c) for c in word]
            while len(ids) > 1:
                best, at = None, -1
                for i in range(len(ids) - 1):
                    r = self.rank.get((ids[i], ids[i + 1]))
                    if r is not None and (best is None or r < best):
                        best, at = r, i
                if best is None:
                    break
                ids[at:at + 2] = [best]
            out = self.cache[word] = tuple(ids)
        return out

    def encode(self, text):
        out = []
        for word in PIECE.findall(text):
            out.extend(self.piece(word))
        return out

    def decode(self, ids):
        return "".join(self.text[i] for i in ids)

    def save(self, path):
        with open(path, "w") as f:
            json.dump({"merges": self.merges}, f, separators=(",", ":"))

    @staticmethod
    def load(path):
        with open(path) as f:
            return Tokenizer(json.load(f)["merges"])

    @staticmethod
    def train(texts, vocab_size):
        counts = Counter()
        for text in texts:
            counts.update(PIECE.findall(text))
        words = [[ord(c) for c in w] for w in counts]
        freq = list(counts.values())
        pairs, where = Counter(), defaultdict(set)
        for n, w in enumerate(words):
            for p in zip(w, w[1:]):
                pairs[p] += freq[n]
                where[p].add(n)
        heap = [(-c, p) for p, c in pairs.items()]
        heapq.heapify(heap)
        merges = []
        while len(merges) < vocab_size - BASE and heap:
            c, pair = heapq.heappop(heap)
            if pairs.get(pair, 0) != -c:
                continue
            new = BASE + len(merges)
            merges.append(pair)
            changed = set()
            for n in where.pop(pair, ()):
                w, f = words[n], freq[n]
                for p in zip(w, w[1:]):
                    pairs[p] -= f
                    changed.add(p)
                i, merged = 0, []
                while i < len(w):
                    if i + 1 < len(w) and (w[i], w[i + 1]) == pair:
                        merged.append(new)
                        i += 2
                    else:
                        merged.append(w[i])
                        i += 1
                words[n] = merged
                for p in zip(merged, merged[1:]):
                    pairs[p] += f
                    where[p].add(n)
                    changed.add(p)
            pairs.pop(pair, None)
            for p in changed:
                if pairs.get(p, 0) > 0:
                    heapq.heappush(heap, (-pairs[p], p))
        return Tokenizer(merges)
