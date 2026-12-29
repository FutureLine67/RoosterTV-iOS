#!/usr/bin/env bash
set -euo pipefail
test -n "$BACKEND_KEY"
flags=()
if [[ "${CONNECT_LAN_ONLY:-}" = true ]]; then flags+=(-D CONNECT_LAN_ONLY); fi
if [[ "$EDITION" = full ]]; then flags+=(-D FULL); else test "$EDITION" = appstore; flags+=(-D STORE); fi
app=Payload/RoosterTV.app
mkdir -p "$app"
xcrun --sdk appletvos swiftc -parse-as-library -swift-version 5 -target arm64-apple-tvos17.0 -O "${flags[@]}" tvOS/*.swift iosApp/iosApp/RoosterOpening.swift -o "$app/RoosterTV"
cp iosApp/iosApp/rooster-tv-opening.mp4 "$app"
cp tvOS/Brand.png tvOS/sportsLeagues.json tvOS/leagueNetworks.json tvOS/Reactions/*.png "$app"
python3 - <<'PY'
import os,plistlib
from pathlib import Path
config = dict(line.strip().split('=', 1) for line in
              Path('tvOS/Version.xcconfig').read_text().splitlines()
              if '=' in line and not line.startswith('//'))
marketing = config['MARKETING_VERSION'].split('-')[0]
build = config['CURRENT_PROJECT_VERSION']
assert build.isdigit() and all(p.isdigit() for p in marketing.split('.'))
info = dict(CFBundleDisplayName='RoosterTV', CFBundleName='RoosterTV',CFBundlePackageType='APPL',
    CFBundleExecutable='RoosterTV', CFBundleSupportedPlatforms=['AppleTVOS'], UIDeviceFamily=[3],
    CFBundleIdentifier='cc.nolanslab.roostertv.tvos.'+os.environ['EDITION'],MinimumOSVersion='17.0',
    RoosterRelease="v"+config["MARKETING_VERSION"],CFBundleShortVersionString=marketing, CFBundleVersion=build,RoosterKey=os.environ['BACKEND_KEY'],
    LSRequiresIPhoneOS=True,CFBundleInfoDictionaryVersion='6.0',UILaunchScreen={},
    NSLocalNetworkUsageDescription='RoosterTV Connect lets paired devices control this Apple TV on your local network.',
    NSBonjourServices=['_roostertv-connect._tcp'])
with open('Payload/RoosterTV.app/Info.plist','wb') as f: plistlib.dump(info,f)
PY
if [[ "$EDITION" = appstore ]]; then
python3 - <<'PYVERIFY'
from pathlib import Path
binary = Path("Payload/RoosterTV.app/RoosterTV").read_bytes()
for marker in [b"/api/account/addons", b"/manifest.json", b"HTTPS manifest URL", b"Invalid manifest.", b"strem.io", b"/subtitles/", b"/downloads/tvos/info", b"Sign the Apple TV package"]:
    if marker in binary:
        raise SystemExit("Store build contains add-on capability marker: " + marker.decode())
print("Store executable excludes add-on installation and provider endpoints.")
PYVERIFY
fi
plutil -lint "$app/Info.plist"
file "$app/RoosterTV" | grep arm64
name="RoosterTV-tvos-$EDITION-unsigned.ipa"
ditto -c -k --keepParent Payload "$name"
unzip -tq "$name"
