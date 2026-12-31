"""Runs on Kaggle's GPU: continues the large model from its last checkpoint.

Pushed by .github/workflows/ai_kaggle.yml. It holds no password: the repository and its releases are
public, and the workflow fetches the results from Kaggle and publishes them.
"""
import subprocess
import urllib.error
import urllib.request

REPO = "https://github.com/promikailamin/pixelx"
HOURS = "4.5"
STAGE = "base"         # the workflow writes "context" here for the second stage


def run(*command):
    subprocess.run(command, check=True)


run("git", "clone", "-q", "--depth", "1", REPO, "/tmp/pixelx")
AI = "/tmp/pixelx/plugins/ai"
resume = []
# There is one model, in the release "pixelx_model".
releases = ["pixelx_model"]
for release in releases:
    try:
        urllib.request.urlretrieve(REPO + "/releases/download/" + release + "/checkpoint.pt", "/tmp/checkpoint.pt")
        resume = ["--resume", "/tmp/checkpoint.pt"]
        print("continuing from", release)
        break
    except urllib.error.HTTPError as e:
        if e.code != 404:       # anything else must not restart the model from nothing
            raise
if STAGE != "base" and not resume:
    raise SystemExit("this stage needs the large model's checkpoint")
context = ["--context", AI + "/data3"] if STAGE != "base" else []
if STAGE == "repair":
    context.append("--repair")
run("python", "-u", AI + "/pxai/train.py", "--data", AI + "/data2", "--out", "/kaggle/working",
    "--size", "large", "--hours", HOURS, *resume, *context)
