"""After a training run: note its result and say whether another run is worth it.

    python rounds.py out/report.json history.json train.request   ->  prints "continue" or "stop: why"
"""
import json
import os
import sys

report, history_path, request = sys.argv[1:]
with open(report) as f:
    now = json.load(f)
history = []
if os.path.exists(history_path):
    with open(history_path) as f:
        history = json.load(f)
history.append({k: now.get(k) for k in ("tokens", "val_loss_int8", "completion")})
with open(history_path, "w") as f:
    json.dump(history, f, indent=1)

with open(request) as f:
    settings = dict(line.strip().split("=", 1) for line in f if "=" in line and not line.startswith("#"))
losses = [h["val_loss_int8"] for h in history]
if settings.get("chain") != "true":
    print("stop: chain is not true in train.request")
elif len(losses) >= 4 and min(losses[-3:]) > min(losses[:-3]) * 0.995:
    print("stop: the last three runs improved the validation loss by less than 0.5%")
else:
    print("continue")
