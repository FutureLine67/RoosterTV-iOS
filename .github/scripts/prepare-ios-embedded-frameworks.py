"""Remove linked static SPM framework wrappers, retaining runtime dylibs.

Xcode can copy static XCFramework slices (or inject codeless dylib stubs for
them) into the app. Their code is already linked into the executable. They
must not be submitted as separately signed runtime frameworks.
"""
from pathlib import Path
import plistlib
import re
import shutil
import struct
import subprocess
import sys


def static_archive(data):
    if data.startswith(b"!<arch>\n"):
        return True
    formats = {
        b"\xca\xfe\xba\xbe": (">", False),
        b"\xbe\xba\xfe\xca": ("<", False),
        b"\xca\xfe\xba\xbf": (">", True),
        b"\xbf\xba\xfe\xca": ("<", True),
    }
    if data[:4] not in formats or len(data) < 8:
        return False
    endian, wide = formats[data[:4]]
    count = struct.unpack_from(endian + "I", data, 4)[0]
    entry_size = 32 if wide else 20
    if not 0 < count <= 64 or len(data) < 8 + count * entry_size:
        raise ValueError("Invalid universal binary header")
    for index in range(count):
        entry = 8 + index * entry_size
        offset, size = struct.unpack_from(endian + ("QQ" if wide else "II"), data, entry + 8)
        if not size or offset + size > len(data):
            raise ValueError("Invalid universal binary slice")
        if not static_archive(data[offset:offset + size]):
            return False
    return True


def executable(bundle):
    info = plistlib.loads((bundle / "Info.plist").read_bytes())
    name = info["CFBundleExecutable"]
    path = bundle / name
    if path.parent != bundle or not path.is_file():
        raise ValueError(f"Invalid bundle executable in {bundle.name}")
    return path


def static_ios_sources(roots):
    roots = [root for root in roots if root.is_dir()]
    if not roots:
        raise ValueError("No Swift package artifact directories found")
    names = set()
    for xcframework in (path for root in roots for path in root.rglob("*.xcframework")):
        info = plistlib.loads((xcframework / "Info.plist").read_bytes())
        for library in info.get("AvailableLibraries", []):
            if library.get("SupportedPlatform") != "ios" or library.get("SupportedPlatformVariant"):
                continue
            framework = xcframework / library["LibraryIdentifier"] / library["LibraryPath"]
            if framework.suffix == ".framework" and static_archive(executable(framework).read_bytes()):
                names.add(framework.name)
    return names


def loaded_frameworks(binary):
    output = subprocess.check_output(["otool", "-L", str(binary)], text=True)
    return set(re.findall(r"/([^/\s]+\.framework)/", output))


def prepare(app, *artifact_roots, inspect=loaded_frameworks):
    app = app.resolve()
    frameworks = list((app / "Frameworks").glob("*.framework"))
    sources = static_ios_sources(artifact_roots)
    remove = [framework for framework in frameworks if framework.name in sources
              or static_archive(executable(framework).read_bytes())]
    keep = [framework for framework in frameworks if framework not in remove]
    binaries = [executable(app)] + [executable(path) for path in app.glob("PlugIns/*.appex")]
    binaries += [executable(path) for path in keep]
    binaries += list(app.rglob("*.dylib"))
    needed = set().union(*(inspect(binary) for binary in binaries))
    for framework in remove:
        if framework.name in needed:
            raise ValueError(f"Runtime linkage still requires {framework.name}; refusing to remove it")
        allowed = {framework.stem, "Info.plist", "Headers", "PrivateHeaders", "Modules", "_CodeSignature"}
        if any(path.name not in allowed for path in framework.iterdir()):
            raise ValueError(f"Static framework {framework.name} contains resources; preserve them explicitly")
        if not framework.resolve().is_relative_to(app):
            raise ValueError("Framework resolves outside the app")
    for framework in remove:
        shutil.rmtree(framework)
        print(f"Removed linked static framework wrapper: {framework.name}")
    for framework in keep:
        if static_archive(executable(framework).read_bytes()):
            raise ValueError(f"Static framework remains embedded: {framework.name}")
    print(f"Retained {len(keep)} runtime frameworks; checked executable and extension linkage.")


if __name__ == "__main__":
    prepare(Path(sys.argv[1]), *(Path(root) for root in sys.argv[2:]))
