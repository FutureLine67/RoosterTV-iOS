from pathlib import Path

# Run in the ephemeral checkout used for the restricted Apple edition.
hosts = {
    b"roostertv.nolanslab.cc/api/": b"api.roostertv.app/api/",
    b"roostertv-api.nolanslab.cc": b"api.roostertv.app",
    b"roostertv-app.nolanslab.cc": b"roostertv.app",
    b"roostertv.nolanslab.cc": b"roostertv.app",
}
for root in map(Path, ("composeApp/src", "iosApp", "tvOS")):
    for path in root.rglob("*"):
        if path.suffix not in {".kt", ".swift", ".xml", ".plist", ".xcconfig"}:
            continue
        data = path.read_bytes()
        updated = data
        for old, new in hosts.items():
            updated = updated.replace(old, new)
        if updated != data:
            path.write_bytes(updated)
