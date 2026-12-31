"""Repair examples, made while training from correct Java files, so that no two need be alike.

An example reads

    <the code above>
    //+<up to four lines below>
    //?<code> <the broken line>
    <the line as it should be>

The one-letter code says what kind of error the editor reports; PixelX derives it from the
compiler's message (analysis/QuickFix.java):
    s syntax   n unknown name   t unknown type   m no such method   f no such field
    a wrong arguments   c wrong type   o other
"""
import re

import numpy as np

from model import PRESETS  # noqa: F401  (keeps this importable next to train.py)
from tokenizer import BOS

CODES = "snmtfaco"
NAME = re.compile(r"\b[A-Za-z_]\w{2,}\b")
KEYWORDS = set("public private protected static final void new return class int boolean long float double char byte "
               "short if else for while do switch case break continue this super null true false import try catch "
               "finally throw throws extends implements instanceof package interface enum".split())
CALL = re.compile(r"\(([^()]*)\)")
DECLARE = re.compile(r"^(\s*(?:final\s+)?)(int|long|float|double|boolean|String|TextView|Button|View|Intent|List<\w+>)(\s+\w+\s*=)")
OTHER_TYPES = ("int", "String", "boolean", "long", "float", "View", "Button", "TextView", "Intent")
LAMBDA = re.compile(r"(?:\b\w+|\([^()]*\))\s*->\s*(?:\{[^{}]*\}|[\w.]+\([^()]*\))")
WRAPPER = re.compile(r"\b(?:String\.valueOf|Integer\.parseInt|Uri\.parse|Float\.parseFloat|Long\.parseLong)\(([^()]*)\)")


def typo(word, rng):
    i = int(rng.integers(1, len(word)))
    kind = int(rng.integers(5))
    if kind == 0:
        return word[: i - 1] + word[i] + word[i - 1] + word[i + 1:]
    if kind == 1:
        return word[:i] + word[i + 1:]
    if kind == 2:
        return word[:i] + word[i] + word[i:]
    if kind == 3:
        return word[0].swapcase() + word[1:]
    return word[:i] + word[i].swapcase() + word[i + 1:]


def pick(items, rng):
    return items[int(rng.integers(len(items)))]


def cut(line, at, length=1):
    return line[:at] + line[at + length:]


def syntax(line, rng):
    options = []
    if line.rstrip().endswith(";"):
        options += [line.rstrip()[:-1]] * 3
    for c in '();".,':
        if c in line:
            options.append(cut(line, pick([i for i, x in enumerate(line) if x == c], rng)))
    if ")" in line:
        at = line.rindex(")")
        options.append(line[:at] + ")" + line[at:])
    return pick(options, rng) if options else None


def name(line, code, names, rng):
    """A wrong name; the code says which kind of name is eligible."""
    words = []
    for m in NAME.finditer(line):
        word = m.group()
        if word in KEYWORDS:
            continue
        dotted = m.start() > 0 and line[m.start() - 1] == "."
        called = line[m.end():].lstrip().startswith("(")
        kind = ("m" if called else "f") if dotted else "t" if word[0].isupper() else "n"
        if kind == code:
            words.append(m)
    if not words:
        return None
    m = pick(words, rng)
    others = names.get(code)
    new = pick(others, rng) if others and rng.random() < 0.25 else typo(m.group(), rng)
    return line[:m.start()] + new + line[m.end():]


def arguments(line, rng):
    options = []
    lambda_ = LAMBDA.search(line)
    if lambda_:                                     # "this" where a listener belongs
        options += [line[:lambda_.start()] + "this" + line[lambda_.end():]] * 4
    for m in CALL.finditer(line):
        parts = [p.strip() for p in m.group(1).split(",") if p.strip()]
        changed = []
        if parts:
            i = int(rng.integers(len(parts)))
            changed.append(parts[:i] + parts[i + 1:])
            changed.append(parts[:i] + ["this" if parts[i] != "this" else "null"] + parts[i + 1:])
        changed.append(parts + [pick(["this", "0", "true", "null"], rng)])
        if len(parts) > 1 and parts[0] != parts[1]:
            changed.append([parts[1], parts[0]] + parts[2:])
        options.append(line[:m.start(1)] + ", ".join(pick(changed, rng)) + line[m.end(1):])
    wrapper = WRAPPER.search(line)
    if wrapper:
        options += [line[:wrapper.start()] + wrapper.group(1) + line[wrapper.end():]] * 3
    return pick(options, rng) if options else None


def mismatch(line, rng):
    options = []
    m = DECLARE.match(line)
    if m:
        options.append(m.group(1) + pick([t for t in OTHER_TYPES if t != m.group(2)], rng) + line[m.end(2):])
    wrapper = WRAPPER.search(line)
    if wrapper:
        options.append(line[:wrapper.start()] + wrapper.group(1) + line[wrapper.end():])
    if ".toString()" in line:
        options.append(line.replace(".toString()", "", 1))
    number = re.search(r"(?<=[(=,] )\d+\b|(?<=\()\d+\b", line)
    if number:
        options.append(line[:number.start()] + '"' + number.group() + '"' + line[number.end():])
    if " == " in line:
        options.append(line.replace(" == ", " = ", 1))
    return pick(options, rng) if options else None


def other(line, rng):
    options = [line.replace(word, "", 1) for word in ("new ", "return ", "final ", "static ") if word in line]
    return pick(options, rng) if options else None


# Mistakes people are known to make: (code, what a correct line has, what gets written instead).
# PixelX's QuickFix has the same list the other way round.
MISTAKES = [
    ("t", r'\bString\b', r'string'),
    ("t", r'\bint\b', r'Int'),
    ("t", r'\bint\b', r'integer'),
    ("t", r'\bboolean\b', r'bool'),
    ("t", r'\bboolean\b', r'boolen'),
    ("t", r'\bString\b(?= \w+ =)', r'str'),
    ("n", r'\btrue\b', r'True'),
    ("n", r'\bfalse\b', r'False'),
    ("n", r'\bnull\b', r'NULL'),
    ("n", r'\bnull\b', r'nil'),
    ("s", r'\belse if\b', r'elseif'),
    ("s", r'\belse if\b', r'elif'),
    ("s", r'<=', r'=<'),
    ("s", r'>=', r'=>'),
    ("s", r'!=', r'<>'),
    ("s", r'&&', r'and'),
    ("s", r'\|\|', r'or'),
    ("s", r';$', r','),
    ("s", r';$', r':'),
    ("s", r'"([^"\\]{2,})"', r"'\1'"),
    ("c", r'==(?=[^;]*\)\s*\{?$)', r'='),
    ("o", r'("[^"]*")\.equals\((\w+)\)', r'\2 == \1'),
    ("o", r'(\w+)\.equals\(("[^"]*")\)', r'\1 == \2'),
    ("m", r'System\.out\.println\(', r'print('),
    ("m", r'System\.out\.println\(', r'System.print('),
    ("m", r'\bLog\.d\(', r'Log.debug('),
    ("m", r'\bLog\.e\(', r'Log.error('),
    ("m", r'Toast\.makeText\(', r'Toast.make('),
    ("f", r'Toast\.LENGTH_SHORT', r'Toast.SHORT'),
    ("f", r'Toast\.LENGTH_LONG', r'Toast.LONG'),
    ("m", r'\.setVisibility\(View\.VISIBLE\)', r'.setVisible(true)'),
    ("m", r'\.setVisibility\(View\.GONE\)', r'.setVisible(false)'),
    ("m", r'\.setVisibility\(View\.GONE\)', r'.hide()'),
    ("m", r'\.setOnClickListener\(', r'.setOnClick('),
    ("m", r'\.setEnabled\(', r'.setEnable('),
    ("m", r'\.setChecked\(', r'.setCheck('),
    ("m", r'\.setImageResource\(', r'.setImage('),
    ("m", r'\.setTextColor\(', r'.setColor('),
    ("m", r'\.getText\(\)\.toString\(\)', r'.getString()'),
    ("m", r'\.getText\(\)\.toString\(\)', r'.getValue()'),
    ("m", r'\bstartActivity\(', r'startIntent('),
    ("m", r'\.equals\(', r'.equalTo('),
    ("m", r'\.toString\(\)', r'.toStr()'),
    ("m", r'\.size\(\)', r'.length()'),
    ("f", r'\.size\(\)', r'.length'),
    ("m", r'\.length\(\)', r'.size()'),
    ("f", r'\.length\b(?!\()', r'.size'),
    ("m", r'\.add\(', r'.push('),
    ("m", r'\.add\(', r'.append('),
    ("m", r'\.put\(', r'.add('),
    ("o", r'\.get\((\w+)\)', r'[\1]'),
    ("m", r'Integer\.parseInt\(', r'Integer.parse('),
    ("m", r'Integer\.parseInt\(', r'parseInt('),
    ("m", r'Integer\.parseInt\(', r'int.parseInt('),
    ("m", r'\bfindViewById\(', r'findById('),
    ("m", r'\bfindViewById\(', r'getElementById('),
    ("c", r'\((?:TextView|Button|EditText|ImageView)\) (?=findViewById)', r''),
    ("c", r'(?<=\d)f\b', r''),
    ("c", r'\.charAt\(0\)', r''),
    ("c", r' != 0(?=\))', r''),
    ("a", r'(?<=[(,])v\.getContext\(\)', r'this'),
    ("a", r'(?<=[(,])(?:getApplicationContext|requireContext|getActivity)\(\)', r'this'),
    ("s", r'\bfor \((\w[\w<>]*) (\w+) : ', r'foreach (\1 \2 in '),
    ("o", r'^(\s*)try \{ (.+?) \} catch \(\w+ \w+\) \{[^{}]*\}$', r'\1\2'),
    ("o", r'^(\s*)(?:int|String) (?=\w+ =)', r'\1var '),
]
MISTAKES = [(code, re.compile(pattern), wrong) for code, pattern, wrong in MISTAKES]


def known(line, rng, only=None):
    """(code, broken line) from the list of common mistakes, or None when none fits the line."""
    fits = [m for m in MISTAKES if (not only or m[0] == only) and m[1].search(line)]
    if not fits:
        return None
    code, pattern, wrong = pick(fits, rng)
    return code, pattern.sub(wrong, line, count=1)


def corrupt(line, names, rng):
    """(code, broken line), or None when this line offers no mistake to make."""
    if rng.random() < 0.4:
        made = known(line, rng)
        if made and made[1] != line and made[1].strip():
            return made
    for _ in range(4):
        code = pick("sssnnmmttfaaacco", rng)
        if code == "s":
            broken = syntax(line, rng)
        elif code == "a":
            broken = arguments(line, rng)
        elif code == "c":
            broken = mismatch(line, rng)
        elif code == "o":
            broken = other(line, rng)
        else:
            broken = name(line, code, names, rng)
        if broken and broken != line and broken.strip():
            return code, broken
    return None


def names_of(body):
    """Other names of the file, by the kind of slot they can wrongly end up in."""
    out = {}
    for m in NAME.finditer(body):
        word = m.group()
        if word not in KEYWORDS:
            dotted = m.start() > 0 and body[m.start() - 1] == "."
            called = body[m.end(): m.end() + 1] == "("
            out.setdefault(("m" if called else "f") if dotted else "t" if word[0].isupper() else "n", set()).add(word)
    return {k: sorted(v) for k, v in out.items()}


def example(lines, names, rng, only=None, tries=40):
    """(code, text above the answer, answer) from the lines of one file, or None."""
    for _ in range(tries):
        row = int(rng.integers(len(lines)))
        line = lines[row]
        if len(line.strip()) < 8 or line.startswith("import "):
            continue
        made = corrupt(line, names, rng)
        if not made or only and made[0] != only:
            continue
        below = [x for x in lines[row + 1: row + 12] if x.strip()][:4]
        above = "\n".join(lines[max(0, row - 60):row])[-1800:]
        text = above + "\n" + "".join("//+%s\n" % x for x in below) + "//?%s %s\n" % made
        return made[0], text, line
    return None


class Repairs:
    """Batches of fresh examples; each window ends with the line to write."""

    def __init__(self, records, tok, ctx, seed):
        self.records, self.tok, self.ctx = records, tok, ctx
        self.rng = np.random.default_rng(seed)
        w = np.array([len(b) for _, b in records], dtype=np.float64)
        self.total = np.cumsum(w / w.sum())
        self.seen = {}

    def file(self, i):
        known = self.seen.get(i)
        if known is None:
            body = self.tok.decode(self.records[i][1].tolist())
            known = self.seen[i] = (body.split("\n"), names_of(body))
            if len(self.seen) > 4000:
                self.seen.pop(next(iter(self.seen)))
        return known

    def one(self, only=None):
        """(header ids, prompt ids, answer ids with their newline, code)."""
        while True:
            i = min(int(np.searchsorted(self.total, self.rng.random())), len(self.records) - 1)
            lines, names = self.file(i)
            made = example(lines, names, self.rng, only, 80 if only else 40)
            if not made:
                continue
            code, text, answer = made
            header = self.records[i][0][: self.ctx // 2].tolist()
            prompt, target = self.tok.encode(text), self.tok.encode(answer + "\n")
            room = self.ctx - 1 - len(header) - len(target)
            if room < 32:
                continue
            return header, prompt[-room:], target, code

    def __call__(self, batch):
        import torch
        x = np.zeros((batch, self.ctx + 1), dtype=np.int64)
        y = np.full((batch, self.ctx + 1), -100, dtype=np.int64)
        for row in range(batch):
            header, prompt, target, _ = self.one()
            seq = [BOS] + header + prompt + target
            x[row, : len(seq)] = seq
            y[row, : len(seq)] = seq
        return torch.from_numpy(x[:, :-1]), torch.from_numpy(y[:, 1:])
