#!/usr/bin/env bash

set -euo pipefail

repository_root="$(cd "$(dirname "$0")/.." && pwd -P)"
engine_version=0.1.6
engine_checksum=f556718ec0fd122a61bc5408307b19fcd54397595954c46c6ff8db1e5a179421
engine_root="${repository_root}/build/ios-dependencies/nuvio-engine"
engine_framework="${engine_root}/platform/apple/NuvioEngine.xcframework"

if [[ -f "${engine_framework}/Info.plist" \
    && -f "${engine_framework}/ios-arm64/libCNuvioEngine.a" \
    && -f "${engine_framework}/ios-arm64_x86_64-simulator/libCNuvioEngine.a" ]]; then
    exit 0
fi

temporary_directory="$(mktemp -d "${TMPDIR:-/tmp}/nuvio-ios-dependencies.XXXXXX")"
trap 'rm -rf "${temporary_directory}"' EXIT

archive="${temporary_directory}/nuvio-engine-apple-${engine_version}.zip"
curl --fail --location --retry 5 --retry-all-errors --silent --show-error \
    --output "${archive}" \
    "https://github.com/NuvioMedia/nuvio-engine/releases/download/v${engine_version}/nuvio-engine-apple-${engine_version}.zip"

actual_checksum="$(shasum -a 256 "${archive}" | awk '{print $1}')"
if [[ "${actual_checksum}" != "${engine_checksum}" ]]; then
    echo "Nuvio Engine Apple package checksum mismatch." >&2
    exit 1
fi

extraction_root="${temporary_directory}/extracted"
mkdir -p "${extraction_root}"
unzip -q "${archive}" -d "${extraction_root}"
source_framework="$(find "${extraction_root}" -type d -name NuvioEngine.xcframework -print -quit)"
if [[ -z "${source_framework}" \
    || ! -f "${source_framework}/ios-arm64/libCNuvioEngine.a" \
    || ! -f "${source_framework}/ios-arm64_x86_64-simulator/libCNuvioEngine.a" ]]; then
    echo "Nuvio Engine Apple package does not contain the required iOS slices." >&2
    exit 1
fi

mkdir -p "$(dirname "${engine_framework}")"
ditto "${source_framework}" "${engine_framework}"

echo "Prepared Nuvio Engine ${engine_version} at ${engine_framework}"
