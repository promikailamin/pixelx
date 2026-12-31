# PixelX AI

A very small model that finishes the line of code at the cursor, made only for
[PixelX](https://github.com/promikailamin/pixelx). No chat, no prompts, no natural-language data:
it reads the code before the cursor (and the ids of the layouts the file uses) and writes the rest
of the line, plus further lines while it stays sure and they belong to the same statement or block.

| Part | Where |
|---|---|
| Data set: Android Java and layout XML, tokenized | `data/` |
| Tokenizer, model, training, export | `pxai/` |
| PixelX AI plugin app (pure Java runner) | `plugin/` |
| Checks that the runner matches PyTorch | `tests/` |

## Train

Edit `train.request` and push it, or run **Train model** under Actions. A short `probe` job first
shows what the runner can do; the `train` job then stays inside the time budget (6 h job limit).
The model, checkpoint and `report.json` go to the release `model-latest`, every 30 minutes and at
the end.

**Chained runs.** With `chain=true` each successful run starts the next one from its checkpoint,
until the validation loss of three runs in a row improves by less than 0.5% (`history.json` in the
release). To stop earlier, set `chain=false` in `train.request` on `main`, or cancel the run. A
failed run does not start another one; push `train.request` (with `resume=true`) to go on.

`report.json` measures completion on files the model never saw: how often it shows something,
how often that is correct, and how often it gets the whole line.

## Plugin

**Build PixelX AI plugin** puts the released model into an APK. Add the secrets
`PIXELX_KEYSTORE_BASE64` and `PIXELX_KEYSTORE_PASSWORD` (the same as in PixelX) so that updates
install over each other.

## What to expect

A 3-6 million parameter model learns common Android idioms, names already in view and layout
ids. It does not reason about program logic. Java and layout XML only; no Kotlin yet.

## The large model (~28M)

`data2/` is a code-only mix of Java, Kotlin, XML, C/C++, build files and `config.json` (about 150M tokens),
built by `pxai/fetch2.sh` and `pxai/prepare2.py` from `data2/sources.txt`. Comments, licence text, documents
and string resources are left out; licences are in `data2/licenses/`. Each record starts with a file-type
line (`//:java`, `//:kt`, `//:xml`, `//:cpp`, `//:build`, `//:json`). It is trained with `size=large` and
released in `model`. A second stage (`pxai/prepare3.py`, `data3/`, stage `context`) teaches it facts about the project's other
classes and repairing a marked line; every stage upgrades that one release, `model`, which the plugin ships. On the phone
it runs in C (`plugin/src/main/cpp`).

## Data

Built by `pxai/fetch.sh` and `pxai/prepare.py` from the repositories in `data/sources.txt` and
`data/sources-2.txt` (`train-more-*`, added with the same tokenizer)
(commits in `data/commits.txt`). Comments and package lines were removed, non-ASCII characters
replaced, then tokenized. The code stays under its original licences: see `data/licenses/`.
