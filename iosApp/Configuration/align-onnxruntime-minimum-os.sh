#!/bin/sh
set -eu

[ "$PLATFORM_NAME" = iphoneos ] || exit 0

framework="$TARGET_BUILD_DIR/$FRAMEWORKS_FOLDER_PATH/onnxruntime.framework"
plist="$framework/Info.plist"
executable=$(/usr/libexec/PlistBuddy -c 'Print :CFBundleExecutable' "$plist")
binary="$framework/$executable"

# The static XCFramework has no framework-level Mach-O deployment target.
if /usr/bin/file -b "$binary" | grep -q 'current ar archive'; then
    exit 0
fi

load_commands=$(xcrun vtool -arch arm64 -show-build "$binary")
minimum_os=$(printf '%s\n' "$load_commands" | awk '$1 == "minos" { print $2; exit }')
if [ -z "$minimum_os" ]; then
    echo "error: Could not read the iOS minimum version from ONNX Runtime." >&2
    exit 1
fi

declared_os=$(/usr/libexec/PlistBuddy -c 'Print :MinimumOSVersion' "$plist")
[ "$declared_os" != "$minimum_os" ] || exit 0

# SwiftPM has already embedded the framework. Refresh its signature after editing
# the copied plist so Xcode can sign the enclosing application afterward.
/usr/libexec/PlistBuddy -c "Set :MinimumOSVersion $minimum_os" "$plist"
if [ "${CODE_SIGNING_ALLOWED:-NO}" = YES ] && [ -n "${EXPANDED_CODE_SIGN_IDENTITY:-}" ]; then
    /usr/bin/codesign --force --sign "$EXPANDED_CODE_SIGN_IDENTITY" --preserve-metadata=identifier,entitlements,flags "$framework"
fi
