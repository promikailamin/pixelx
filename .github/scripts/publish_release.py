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
RETRY_CODES = {404, 409, 429, 500, 502, 503, 504}


def api_request(method, url, token, body=None, retries=5, ignore_404=False):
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

    for attempt in range(retries):
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=60) as resp:
                raw = resp.read().decode("utf-8")
                return json.loads(raw) if raw.strip() else {}
        except urllib.error.HTTPError as e:
            if ignore_404 and e.code == 404:
                return None
            if e.code in RETRY_CODES and attempt + 1 < retries:
                wait = 1.5 * (attempt + 1) + random.random() * 1.5
                print(f"HTTP {e.code} on {method} {url}, retrying in {wait:.1f}s ({attempt + 1}/{retries})...")
                time.sleep(wait)
                continue
            raise
        except urllib.error.URLError as e:
            if attempt + 1 < retries:
                wait = 1.5 * (attempt + 1) + random.random() * 1.5
                print(f"URLError {e} on {method} {url}, retrying in {wait:.1f}s ({attempt + 1}/{retries})...")
                time.sleep(wait)
                continue
            raise


def ensure_release(repo, token):
    base = f"https://api.github.com/repos/{repo}/releases"
    rel = api_request("GET", f"{base}/tags/{TAG}", token, retries=1, ignore_404=True)
    if rel is not None:
        return rel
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
            retries=3,
        )
    except urllib.error.HTTPError as e:
        if e.code in (409, 422):
            # Created concurrently by another workflow.
            time.sleep(2 + random.random() * 1.5)
            return api_request("GET", f"{base}/tags/{TAG}", token, retries=6)
        raise


def delete_old_asset(repo, token, release, asset_name):
    base = f"https://api.github.com/repos/{repo}/releases"
    rel = api_request("GET", f"{base}/{release['id']}", token, retries=5, ignore_404=True) or release
    for asset in rel.get("assets", []):
        if asset.get("name") == asset_name:
            aid = asset["id"]
            url = f"{base}/assets/{aid}"
            print(f"Deleting old asset {asset_name} (id={aid})")
            api_request("DELETE", url, token, retries=3, ignore_404=True)


def upload_asset(repo, token, asset_name, apk_path):
    with tempfile.TemporaryDirectory() as tmp:
        dest = os.path.join(tmp, asset_name)
        shutil.copy2(apk_path, dest)
        env = os.environ.copy()
        env["GH_TOKEN"] = token
        for attempt in range(4):
            print(f"Uploading {asset_name} ({os.path.getsize(dest)} bytes) [attempt {attempt + 1}/4]")
            proc = subprocess.run(
                ["gh", "release", "upload", TAG, dest, "--repo", repo, "--clobber"],
                env=env,
                capture_output=True,
                text=True,
            )
            if proc.returncode == 0:
                return
            print(f"gh upload failed (code {proc.returncode}): {proc.stderr.strip()}")
            if attempt + 1 < 4:
                time.sleep(2.5 * (attempt + 1) + random.random() * 2.0)
            else:
                sys.exit(proc.returncode)


def update_body_json(repo, token, release_id, entry_key, entry_data):
    base = f"https://api.github.com/repos/{repo}/releases"
    rel_url = f"{base}/{release_id}"
    for attempt in range(6):
        rel = api_request("GET", rel_url, token, retries=5)
        raw_body = (rel.get("body") or "").strip()
        try:
            manifest = json.loads(raw_body) if raw_body else {}
            if not isinstance(manifest, dict):
                manifest = {}
        except ValueError:
            manifest = {}

        manifest[entry_key] = entry_data
        new_body = json.dumps(manifest, indent=2, sort_keys=True)
        api_request("PATCH", rel_url, token, {"body": new_body}, retries=5)

        # Verify another concurrent workflow didn't race right over our write.
        time.sleep(1.5 + random.random() * 2.0)
        verify = api_request("GET", rel_url, token, retries=5)
        try:
            v_json = json.loads((verify.get("body") or "").strip())
            if v_json.get(entry_key, {}).get("commit") == entry_data["commit"]:
                print(f"Verified JSON manifest updated for '{entry_key}' -> {entry_data['commit'][:7]}")
                return
        except ValueError:
            pass
        print(f"Concurrent update detected for '{entry_key}', retrying ({attempt + 1}/6)...")
    raise RuntimeError(f"Failed to verify JSON manifest update for '{entry_key}' after 6 attempts")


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
    upload_asset(repo, token, args.asset, args.file)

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
    update_body_json(repo, token, release["id"], args.key, entry)


if __name__ == "__main__":
    main()
