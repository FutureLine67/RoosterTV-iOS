#!/bin/bash
set -euo pipefail

jdk_home="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home}"
if [[ ! -x "${jdk_home}/bin/java" ]]; then
    brew install openjdk@17
fi

"${CI_PRIMARY_REPOSITORY_PATH}/scripts/prepare-ios-dependencies.sh"
