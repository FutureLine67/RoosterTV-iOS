#!/usr/bin/env python3
"""Add a published iOS IPA release to the SideStore/Feather source manifest."""

import argparse
import json
import re
import sys
from datetime import datetime
from pathlib import Path


def load_json(path: Path):
    with path.open(encoding="utf-8") as stream:
        return json.load(stream)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--template", required=True, type=Path)
    parser.add_argument("--manifest", required=True, type=Path)
    parser.add_argument("--release", required=True, type=Path)
    args = parser.parse_args()

    template = load_json(args.template)
    release = load_json(args.release)
    tag = release.get("tagName", "")
    match = re.fullmatch(r"ios-v(.+)-build([0-9]+)", tag)
    if not match:
        sys.exit("Release tag must use ios-v<version>-build<number> format.")
    version, build_version = match.groups()

    ipa_assets = [asset for asset in release.get("assets", []) if asset.get("name") == "Nuvio-full-unsigned-arm64.ipa"]
    if len(ipa_assets) != 1:
        sys.exit("Expected exactly one Nuvio-full-unsigned-arm64.ipa release asset.")
    ipa = ipa_assets[0]
    download_url = ipa.get("url", "")
    if not download_url.startswith("https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/releases/download/"):
        sys.exit("IPA release URL does not point to the public iOS fork release.")
    if not isinstance(ipa.get("size"), int) or ipa["size"] <= 0:
        sys.exit("IPA release asset has no valid size.")
    published_at = release.get("publishedAt", "")
    try:
        datetime.fromisoformat(published_at.replace("Z", "+00:00"))
    except (TypeError, ValueError):
        sys.exit("Release does not have a valid publishedAt timestamp.")

    apps = template.get("apps", [])
    if len(apps) != 1 or apps[0].get("bundleIdentifier") != "com.nuvio.iptv.app":
        sys.exit("Source template must contain exactly the Nuvio iOS app.")
    app = apps[0]
    min_os_version = app.pop("_minOSVersion", None)
    if not min_os_version:
        sys.exit("Source template must specify _minOSVersion.")

    previous_versions = []
    if args.manifest.is_file():
        previous = load_json(args.manifest)
        previous_apps = [item for item in previous.get("apps", []) if item.get("bundleIdentifier") == app["bundleIdentifier"]]
        if previous_apps:
            previous_versions = previous_apps[0].get("versions", [])

    release_version = {
        "version": version,
        "buildVersion": build_version,
        "date": published_at,
        "downloadURL": download_url,
        "size": ipa["size"],
        "minOSVersion": min_os_version,
    }
    versions = [release_version]
    versions.extend(
        item for item in previous_versions
        if (item.get("version"), str(item.get("buildVersion", ""))) != (version, build_version)
    )
    versions.sort(key=lambda item: (item.get("date", ""), int(item.get("buildVersion", 0))), reverse=True)
    app["versions"] = versions[:10]
    app["version"] = version
    app["versionDate"] = published_at
    app["size"] = ipa["size"]
    app["downloadURL"] = download_url

    template["apps"] = [app]
    args.manifest.parent.mkdir(parents=True, exist_ok=True)
    args.manifest.write_text(json.dumps(template, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
