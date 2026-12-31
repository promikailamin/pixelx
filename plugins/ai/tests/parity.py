"""Exports a model and writes what the Java runner must reproduce.

    python tests/parity.py data/tokenizer.json <dir> [checkpoint.pt]
"""
import sys
from pathlib import Path

import torch

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "pxai"))
from export import export  # noqa: E402
from model import PRESETS, Model  # noqa: E402
from tokenizer import Tokenizer  # noqa: E402

CODE = """public class Main extends Activity {
    private int count = 0;
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        findViewById(R.id.save).setOnClickListener(v -> { count++; });
"""

tok = Tokenizer.load(sys.argv[1])
out = Path(sys.argv[2])
out.mkdir(parents=True, exist_ok=True)
torch.manual_seed(3)
if len(sys.argv) > 3:
    state = torch.load(sys.argv[3], map_location="cpu")
    model = Model(state["config"])
    model.load_state_dict(state["model"])
else:
    model = Model(PRESETS["small"])
    with torch.no_grad():  # larger than initial weights, so that every part matters
        for p in model.parameters():
            if p.dim() > 1:
                p.normal_(0, 0.08)
quantized = export(model, tok, out / "model.bin")
ids = tok.encode(CODE)
with torch.no_grad():
    logits = quantized(torch.tensor([ids]))[0, -1]
(out / "code.txt").write_text(CODE)
(out / "expect.txt").write_text(" ".join(map(str, ids)) + "\n" + " ".join("%.5f" % v for v in logits.tolist()))
