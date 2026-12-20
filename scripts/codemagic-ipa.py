#!/usr/bin/env python3
"""Trigger one Codemagic build, wait, and retrieve its unsigned IPA."""
import json
import os
import pathlib
import re
import subprocess
import sys
import time
import urllib.request
import urllib.parse
import zipfile
import signal

API = "https://codemagic.io"
ARTIFACT_API = "https://api.codemagic.io"
token = os.environ.get("CM_API_TOKEN", "")
app = os.environ.get("CM_APP_ID", "")
branch = os.environ["BUILD_BRANCH"]
configuration = os.environ["IOS_CONFIGURATION"]
if not token or not re.fullmatch(r"[A-Za-z0-9_-]+", app):
    sys.exit("Set CODEMAGIC_API_TOKEN secret and CODEMAGIC_APP_ID repository variable.")
if configuration not in ("Debug", "Release"):
    sys.exit("Invalid build configuration")
subprocess.run(["git", "check-ref-format", "--branch", branch], check=True, stdout=subprocess.DEVNULL)
sha = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
if not pathlib.Path("codemagic.yaml").is_file():
    sys.exit("Selected branch must contain codemagic.yaml.")

def request(path, payload=None):
    url = (API if path.startswith('/api/v3/') else ARTIFACT_API) + path
    req = urllib.request.Request(url, data=None if payload is None else json.dumps(payload).encode(),
                                 headers={"x-auth-token": token, "Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=60) as response:
        return json.load(response)

build_id = None
terminal = False
def cancel_remote():
    if build_id and not terminal:
        try:
            req = urllib.request.Request(API + f"/api/v3/builds/{build_id}/cancel", data=b"",
                                         headers={"x-auth-token": token}, method="POST")
            urllib.request.urlopen(req, timeout=20).close()
        except Exception:
            print("Could not cancel remote build; check Codemagic dashboard.", file=sys.stderr)
def cancel(*_):
    cancel_remote()
    raise SystemExit(1)
signal.signal(signal.SIGTERM, cancel)
signal.signal(signal.SIGINT, cancel)

app_keys = ["NUVIO_BACKEND_URL","NUVIO_BACKEND_KEY","LIVETV_APP_KEY","TRAKT_CLIENT_ID","SIMKL_CLIENT_ID","MDBLIST_CLIENT_ID"]
app_config = {key: os.environ.get(key, "") for key in app_keys}
for key in app_keys[:3]:
    if not app_config[key]:
        sys.exit(f"Required GitHub app configuration {key} is missing.")

try:
    result = request(f"/api/v3/apps/{app}/builds", {
        "workflow_id": "unsigned-ios-ipa", "branch": branch,
        "environment": {"variables": {"IOS_CONFIGURATION": configuration, "EXPECTED_SHA": sha, **app_config}}
    })
    build_id = result["data"]["id"]
    if not re.fullmatch(r"[A-Za-z0-9_-]+", build_id):
        raise ValueError("Unexpected build ID")
    print(f"Codemagic build: https://codemagic.io/app/{app}/build/{build_id}", flush=True)
    deadline = time.monotonic() + 140 * 60
    previous = None
    while time.monotonic() < deadline:
        status = request(f"/api/v3/builds/{build_id}")["data"]["status"]
        if status != previous:
            print(f"Codemagic: {status}", flush=True)
            previous = status
        if status in ("finished", "failed", "canceled", "timeout", "skipped"):
            terminal = True
            if status != "finished":
                sys.exit(f"Codemagic ended: {status}")
            break
        time.sleep(30)
    else:
        cancel()
    # Documented artifact endpoint exposes authenticated URLs; obtain short-lived download URL.
    artifacts = request(f"/builds/{build_id}")["build"]["artefacts"]
    candidates = [a for a in artifacts if a.get("name", "").endswith(".ipa")]
    if len(candidates) != 1:
        sys.exit("Expected exactly one IPA artifact")
    artifact = candidates[0]
    name = artifact["name"]
    if not re.fullmatch(r"[A-Za-z0-9._-]+\.ipa", name):
        sys.exit("Invalid IPA filename")
    parsed = urllib.parse.urlsplit(artifact["url"])
    if parsed.scheme != "https" or parsed.netloc != "api.codemagic.io" or not parsed.path.startswith("/artifacts/"):
        sys.exit("Unexpected artifact origin")
    public_url = request(parsed.path + "/public-url", {"expiresAt": int(time.time()) + 300})["url"]
    if urllib.parse.urlsplit(public_url).scheme != "https":
        sys.exit("Invalid download URL")
    output = pathlib.Path("codemagic-artifacts") / name
    output.parent.mkdir(exist_ok=True)
    with urllib.request.urlopen(public_url, timeout=120) as response, output.open("wb") as sink:
        import shutil
        shutil.copyfileobj(response, sink)
    with zipfile.ZipFile(output) as ipa:
        if "Payload/RoosterTV.app/Info.plist" not in ipa.namelist() or ipa.testzip() is not None:
            sys.exit("Invalid IPA archive")
    print(f"Verified IPA: {name}")
finally:
    if build_id and not terminal:
        cancel_remote()
