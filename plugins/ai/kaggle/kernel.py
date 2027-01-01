"""Runs on Kaggle's GPU: continues the PixelX AI model from its last checkpoint.

Pushed by .github/workflows/ai_kaggle.yml. It holds no password: the repository and its releases
are public, and the workflow fetches the results from Kaggle and publishes them.
"""
import subprocess
import urllib.error
import urllib.request

REPO = "https://github.com/promikailamin/pixelx_ai"
HOURS = "4.5"
STAGE = "base"         # the workflow writes "context" or "repair" here for later stages
SIZE = "xlarge"        # "xlarge" (~98.3M) or "large" (~28M)
# Where each size's checkpoint is: the workflow publishes xlarge to the repository it runs in.
HOMES = {"xlarge": "https://github.com/promikailamin/pixelx", "large": REPO}


def run(*command):
    subprocess.run(command, check=True)


run("git", "clone", "-q", "--depth", "1", REPO, "/tmp/pixelx_ai")
resume = []
# Keep 100M checkpoints separate from the 28M plugin checkpoint so shapes never collide.
releases = ["model-100m"] if SIZE == "xlarge" else ["model", "model-repair", "model-context", "model-large"]
for release in releases:
    try:
        urllib.request.urlretrieve(HOMES[SIZE] + "/releases/download/" + release + "/checkpoint.pt",
                                   "/tmp/checkpoint.pt")
        resume = ["--resume", "/tmp/checkpoint.pt"]
        print("continuing from", release)
        break
    except urllib.error.HTTPError as e:
        if e.code != 404:       # anything else must not restart the model from nothing
            raise
if STAGE != "base" and not resume:
    raise SystemExit("this stage needs the model's checkpoint")
context = ["--context", "/tmp/pixelx_ai/data3"] if STAGE != "base" else []
if STAGE == "repair":
    context.append("--repair")
run("python", "-u", "/tmp/pixelx_ai/pxai/train.py", "--data", "/tmp/pixelx_ai/data2", "--out", "/kaggle/working",
    "--size", SIZE, "--hours", HOURS, *resume, *context)
