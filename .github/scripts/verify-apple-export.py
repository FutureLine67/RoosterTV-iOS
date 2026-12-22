import datetime
import os
from pathlib import Path
import plistlib
import re
import subprocess
import sys
import tempfile

root, platform = Path(sys.argv[1]), sys.argv[2]
mac = platform == "macOS"
packages = list(root.glob("*.pkg" if mac else "*.ipa"))
if len(packages) != 1:
    sys.exit("Expected one App Store Connect package")

def run(*args):
    return subprocess.check_output(args, stderr=subprocess.DEVNULL)

def verify(bundle, expected_id):
    contents = bundle / "Contents" if mac else bundle
    info = plistlib.loads((contents / "Info.plist").read_bytes())
    assert info["CFBundleIdentifier"] == expected_id
    assert str(info["CFBundleVersion"]) == os.environ["BUILD"]
    assert info["CFBundleShortVersionString"] == os.environ["VERSION"]
    flags = ["--deep"] if platform == "iOS" else []
    subprocess.run(["codesign", "--verify", "--strict", *flags, str(bundle)], check=True)
    signed = plistlib.loads(run("codesign", "-d", "--entitlements", ":-", "--xml", str(bundle)))
    profile_path = contents / ("embedded.provisionprofile" if mac else "embedded.mobileprovision")
    profile = plistlib.loads(run("security", "cms", "-D", "-i", str(profile_path)))
    key = "com.apple.application-identifier" if mac else "application-identifier"
    assert os.environ["TEAM"].strip() in profile["TeamIdentifier"]
    assert profile["ExpirationDate"] > datetime.datetime.now(datetime.timezone.utc).replace(tzinfo=None)
    assert signed[key] in [prefix+"."+expected_id for prefix in profile["ApplicationIdentifierPrefix"]]
    assert signed[key] == profile["Entitlements"][key]
    assert not signed.get("get-task-allow") and not signed.get("com.apple.security.get-task-allow")
    if mac:
        assert signed.get("com.apple.security.app-sandbox") and signed.get("com.apple.security.network.client")


def version_tuple(version):
    return tuple(int(part) for part in (version.split(".") + ["0", "0"])[:3])


def verify_ios_frameworks(app):
    app_minimum = version_tuple(plistlib.loads((app / "Info.plist").read_bytes())["MinimumOSVersion"])
    for framework in (app / "Frameworks").glob("*.framework"):
        info = plistlib.loads((framework / "Info.plist").read_bytes())
        binary = framework / info["CFBundleExecutable"]
        build = run("xcrun", "vtool", "-show-build", str(binary)).decode()
        # Legacy LC_VERSION_MIN_IPHONEOS commands use "version" for the OS field.
        field = "minos" if "LC_BUILD_VERSION" in build else "version"
        minimums = re.findall(rf"^\s+{field} (\d+(?:\.\d+){{0,2}})$", build, re.MULTILINE)
        declared = info.get("MinimumOSVersion")
        if not minimums or any(
            version_tuple(value) > min(app_minimum, version_tuple(declared) if declared else app_minimum)
            for value in minimums
        ):
            raise ValueError(f"{framework.name} has incompatible minimum OS metadata: {declared}, {minimums}")


with tempfile.TemporaryDirectory(dir=root.parent) as work:
    extracted = Path(work) / "expanded"
    if mac:
        run("pkgutil", "--check-signature", str(packages[0]))
        run("pkgutil", "--expand-full", str(packages[0]), str(extracted))
        apps = list(extracted.rglob("RoosterTV.app"))
    else:
        run("ditto", "-x", "-k", str(packages[0]), str(extracted))
        apps = list((extracted / "Payload").glob("*.app"))
    assert len(apps) == 1
    verify(apps[0], os.environ["APP_ID"])
    if platform == "iOS":
        verify(apps[0] / "PlugIns" / "DownloadsWidgetExtension.appex", os.environ["APP_ID"]+".DownloadsWidgetExtension")
        verify_ios_frameworks(apps[0])
print("Verified distribution signatures, identifiers, versions and embedded profiles.")
