#!/usr/bin/env python3
"""Publish an APK asset to the single rolling `latest` GitHub Release and update its JSON-only body.

Usage:
  python3 .github/scripts/publish_release.py \
      --key pixelx \
      --name "PixelX" \
      --package pro.pixelx \
      --version-code 1 \
      --version-name 0.0.1 \
      --commit "$GITHUB_SHA" \
      --asset pixelx.apk \
      --file app/build/outputs/apk/release/app-release.apk
"""
import argparse
import datetime
import json
import os
import random
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

TAG = "latest"
RELEASE_NAME = "PixelX Latest Releases"


def api_request(method, url, token, body=None):
    headers = {
        "Authorization": f"Bearer {token}",
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "pixelx-release-bot",
    }
    data = None
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=60) as resp:
        raw = resp.read().decode("utf-8")
        return json.loads(raw) if raw.strip() else {}


def ensure_release(repo, token):
    base = f"https://api.github.com/repos/{repo}/releases"
    try:
        return api_request("GET", f"{base}/tags/{TAG}", token)
    except urllib.error.HTTPError as e:
        if e.code != 404:
            raise
    try:
        return api_request(
            "POST",
            base,
            token,
            {
                "tag_name": TAG,
                "name": RELEASE_NAME,
                "body": "{}",
                "draft": False,
                "prerelease": False,
            },
        )
    except urllib.error.HTTPError as e:
        if e.code == 422:
            # Created concurrently by another workflow.
            time.sleep(2)
            return api_request("GET", f"{base}/tags/{TAG}", token)
        raise


def delete_old_asset(repo, token, release, asset_name):
    for asset in release.get("assets", []):
        if asset.get("name") == asset_name:
            aid = asset["id"]
            url = f"https://api.github.com/repos/{repo}/releases/assets/{aid}"
            print(f"Deleting old asset {asset_name} (id={aid})")
            api_request("DELETE", url, token)


def upload_asset(repo, token, release, asset_name, apk_path):
    with tempfile.TemporaryDirectory() as tmp:
        dest = os.path.join(tmp, asset_name)
        shutil.copy2(apk_path, dest)
        env = os.environ.copy()
        env["GH_TOKEN"] = token
        print(f"Uploading {asset_name} ({os.path.getsize(dest)} bytes)")
        subprocess.run(
            ["gh", "release", "upload", TAG, dest, "--repo", repo, "--clobber"],
            check=True,
            env=env,
        )


def update_body_json(repo, token, entry_key, entry_data):
    base = f"https://api.github.com/repos/{repo}/releases"
    for attempt in range(5):
        rel = api_request("GET", f"{base}/tags/{TAG}", token)
        raw_body = (rel.get("body") or "").strip()
        try:
            manifest = json.loads(raw_body) if raw_body else {}
            if not isinstance(manifest, dict):
                manifest = {}
        except ValueError:
            manifest = {}

        manifest[entry_key] = entry_data
        new_body = json.dumps(manifest, indent=2, sort_keys=True)
        api_request("PATCH", f"{base}/{rel['id']}", token, {"body": new_body})

        # Verify another concurrent workflow didn't race right over our write.
        time.sleep(1.5 + random.random() * 1.5)
        verify = api_request("GET", f"{base}/tags/{TAG}", token)
        try:
            v_json = json.loads((verify.get("body") or "").strip())
            if v_json.get(entry_key, {}).get("commit") == entry_data["commit"]:
                print(f"Verified JSON manifest updated for '{entry_key}' -> {entry_data['commit'][:7]}")
                return
        except ValueError:
            pass
        print(f"Concurrent update detected for '{entry_key}', retrying ({attempt + 1}/5)...")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--key", required=True)
    ap.add_argument("--name", required=True)
    ap.add_argument("--package", required=True)
    ap.add_argument("--version-code", type=int, required=True)
    ap.add_argument("--version-name", required=True)
    ap.add_argument("--commit", required=True)
    ap.add_argument("--asset", required=True)
    ap.add_argument("--file", required=True)
    args = ap.parse_args()

    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    repo = os.environ.get("GITHUB_REPOSITORY")
    if not token or not repo:
        print("Missing GH_TOKEN/GITHUB_TOKEN or GITHUB_REPOSITORY", file=sys.stderr)
        sys.exit(1)
    if not os.path.isfile(args.file):
        print(f"APK file not found: {args.file}", file=sys.stderr)
        sys.exit(1)

    release = ensure_release(repo, token)
    delete_old_asset(repo, token, release, args.asset)
    upload_asset(repo, token, release, args.asset, args.file)

    entry = {
        "name": args.name,
        "package": args.package,
        "versionCode": args.version_code,
        "versionName": args.version_name,
        "commit": args.commit.strip(),
        "asset": args.asset,
        "url": f"https://github.com/{repo}/releases/download/{TAG}/{args.asset}",
        "updatedAt": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    }
    update_body_json(repo, token, args.key, entry)


if __name__ == "__main__":
    main()
