#!/usr/bin/env bash

set -euo pipefail

repository_root="$(cd "$(dirname "$0")/.." && pwd -P)"
prepare_google_cast() (
    local artifact_directory="${repository_root}/build/ios-dependencies/google-cast"
    local framework="${artifact_directory}/GoogleCast.xcframework"
    local version=4.8.6
    local checksum=55f6c21291a1315c68063f07e7d76225564bff70f2fd38caad135c71d66eb310

    if [[ -f "${framework}/Info.plist" \
        && -f "${framework}/ios-arm64/GoogleCast.framework/GoogleCast" \
        && -f "${framework}/ios-arm64_x86_64-simulator/GoogleCast.framework/GoogleCast" \
        && -f "${artifact_directory}/.google-cast-version" \
        && "$(cat "${artifact_directory}/.google-cast-version")" == "${version}" ]]; then
        return
    fi

    mkdir -p "${artifact_directory}"
    local temporary_directory
    temporary_directory="$(mktemp -d "${artifact_directory}/.google-cast.XXXXXX")"
    trap 'rm -rf "${temporary_directory}"' EXIT

    local archive="${temporary_directory}/GoogleCast.zip"
    curl --fail --location --retry 5 --retry-all-errors --silent --show-error \
        --output "${archive}" \
        "https://dl.google.com/dl/chromecast/sdk/ios/GoogleCastSDK-ios-${version}_dynamic.zip"
    if [[ "$(shasum -a 256 "${archive}" | awk '{print $1}')" != "${checksum}" ]]; then
        echo "Google Cast iOS package checksum mismatch." >&2
        return 1
    fi

    unzip -q "${archive}" -d "${temporary_directory}"
    local extracted
    extracted="$(find "${temporary_directory}" -type d -name GoogleCast.xcframework -print -quit)"
    if [[ -z "${extracted}" \
        || ! -f "${extracted}/ios-arm64/GoogleCast.framework/GoogleCast" \
        || ! -f "${extracted}/ios-arm64_x86_64-simulator/GoogleCast.framework/GoogleCast" ]]; then
        echo "Google Cast iOS package does not contain the required slices." >&2
        return 1
    fi

    rm -rf "${framework}"
    mv "${extracted}" "${framework}"
    printf '%s\n' "${version}" > "${artifact_directory}/.google-cast-version"
    echo "Prepared Google Cast ${version} at ${framework}"
)

prepare_ios_static_framework() (
    local framework_name="$1"
    local executable_name="$2"
    local url="$3"
    local checksum="$4"
    local artifact_directory="${repository_root}/build/ios-dependencies/speech"
    local framework="${artifact_directory}/${framework_name}.xcframework"
    local stamp="${artifact_directory}/.${framework_name}-sha256"
    local executable="${executable_name}.framework/${executable_name}"

    if [[ -f "${framework}/Info.plist" \
        && -f "${framework}/ios-arm64/${executable}" \
        && -f "${framework}/ios-arm64_x86_64-simulator/${executable}" \
        && -f "${stamp}" && "$(cat "${stamp}")" == "${checksum}" ]]; then
        return
    fi

    mkdir -p "${artifact_directory}"
    local temporary_directory
    temporary_directory="$(mktemp -d "${artifact_directory}/.${framework_name}.XXXXXX")"
    trap 'rm -rf "${temporary_directory}"' EXIT

    local archive="${temporary_directory}/framework.zip"
    curl --fail --location --retry 5 --retry-all-errors --silent --show-error \
        --output "${archive}" "${url}"
    if [[ "$(shasum -a 256 "${archive}" | awk '{print $1}')" != "${checksum}" ]]; then
        echo "${framework_name} iOS package checksum mismatch." >&2
        return 1
    fi

    unzip -q "${archive}" -d "${temporary_directory}"
    local extracted
    extracted="$(find "${temporary_directory}" -type d -name "${framework_name}.xcframework" -print -quit)"
    if [[ -z "${extracted}" || ! -f "${extracted}/Info.plist" \
        || ! -f "${extracted}/ios-arm64/${executable}" \
        || ! -f "${extracted}/ios-arm64_x86_64-simulator/${executable}" ]]; then
        echo "${framework_name} iOS package does not contain the required slices." >&2
        return 1
    fi

    rm -rf "${framework}"
    mv "${extracted}" "${framework}"
    printf '%s\n' "${checksum}" > "${stamp}"
    echo "Prepared ${framework_name} at ${framework}"
)

prepare_google_cast
prepare_ios_static_framework sherpa-onnx SherpaOnnxC \
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/xcframework/sherpa-onnx-v1.13.8-ios-static.xcframework.zip" \
    "6b8e769cb153343270fdccbe92e3b3db0d1c421d67fa0989ab01fdf5b2fcf2de"
prepare_ios_static_framework onnxruntime onnxruntime \
    "https://github.com/csukuangfj/onnxruntime-libs/releases/download/v1.28.2/onnxruntime-ios-static-xcframework-1.28.2.xcframework.zip" \
    "2c2299acbb461d26d4bac4bc85985d40e7c7177ed6072703ae0846d88b0b4599"

engine_version=0.1.7
engine_checksum=be47a8726c00b990baecd5a41cfe0ba4cc4065d50cdc56020d44c710ee6f5b87
engine_root="${repository_root}/build/ios-dependencies/nuvio-engine"
engine_framework="${engine_root}/platform/apple/NuvioEngine.xcframework"

if [[ -f "${engine_root}/.engine-version" \
    && "$(cat "${engine_root}/.engine-version")" == "${engine_version}" \
    && -f "${engine_framework}/Info.plist" \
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
rm -rf "${engine_framework}"
ditto "${source_framework}" "${engine_framework}"
printf '%s\n' "${engine_version}" > "${engine_root}/.engine-version"

echo "Prepared Nuvio Engine ${engine_version} at ${engine_framework}"
