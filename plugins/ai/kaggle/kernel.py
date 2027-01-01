"""Runs on Kaggle's GPU: continues the PixelX AI model from its last checkpoint.

Pushed by .github/workflows/ai_kaggle.yml. It holds no password: the repository and its releases
are public, and the workflow fetches the results from Kaggle and publishes them.
"""
import subprocess
import urllib.error
import urllib.request

REPO = "https://github.com/promikailamin/pixelx"
HOURS = "4.5"
STAGE = "repair"       # the workflow writes its choices into these three lines
SIZE = "large"         # "large" (~28M) or "xlarge" (~98.3M)


def run(*command):
    subprocess.run(command, check=True)


run("git", "clone", "-q", "--depth", "1", REPO, "/tmp/pixelx")
AI = "/tmp/pixelx/plugins/ai"
resume = []
# The newest checkpoint of the size; each size keeps its own, so shapes never collide.
releases = ["model-100m"] if SIZE == "xlarge" else ["model", "pixelx_model"]
for release in releases:
    try:
        urllib.request.urlretrieve(REPO + "/releases/download/" + release + "/checkpoint.pt", "/tmp/checkpoint.pt")
        resume = ["--resume", "/tmp/checkpoint.pt"]
        print("continuing from the release", release, flush=True)
        break
    except urllib.error.HTTPError as e:
        if e.code != 404:       # anything else must not restart the model from nothing
            raise
if not resume and (STAGE != "base" or SIZE == "large"):
    raise SystemExit("no checkpoint found: not starting the model again from nothing")
context = ["--context", AI + "/data3"] if STAGE != "base" else []
if STAGE == "repair":
    context.append("--repair")
run("python", "-u", AI + "/pxai/train.py", "--data", AI + "/data2", "--out", "/kaggle/working",
    "--size", SIZE, "--hours", HOURS, *resume, *context)
