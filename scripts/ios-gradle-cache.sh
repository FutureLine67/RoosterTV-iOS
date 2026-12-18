#!/usr/bin/env bash
# Only ciphertext goes to Actions. Gradle verifies task inputs on every build.
set -euo pipefail

: "${IOS_GRADLE_CACHE_KEY:?Missing Gradle cache key}"
gradle_home="${GRADLE_USER_HOME:-$HOME/.gradle}"
archive="$RUNNER_TEMP/ios-gradle-tasks.gpg"
scratch=$(mktemp -d "$RUNNER_TEMP/ios-cache.XXXXXXXX")
trap 'rm -rf "$scratch"' EXIT

# Keep the passphrase out of process arguments and the agent's key cache.
passphrase=$IOS_GRADLE_CACHE_KEY
unset IOS_GRADLE_CACHE_KEY
gpg_args=(--no-options --homedir "$scratch" --batch --pinentry-mode loopback --no-symkey-cache --passphrase-fd 3)

case "$1" in
  restore)
    # Authenticate the entire archive before extracting any files.
    gpg "${gpg_args[@]}" --status-fd 4 --output "$scratch/tasks.tar.gz" --decrypt "$archive" \
      3<<<"$passphrase" 4>"$scratch/status"
    grep -qxF '[GNUPG:] DECRYPTION_OKAY' "$scratch/status"
    tar -xzf "$scratch/tasks.tar.gz" -C "$scratch"
    mkdir -p "$gradle_home/caches" composeApp/build
    cp -R "$scratch/caches/build-cache-1" "$gradle_home/caches/"
    cp -R "$scratch/composeApp/build/"* composeApp/build/
    ;;
  save)
    # Keep the framework's symlinks and the signature of its link inputs.
    tar -cf - --exclude='*.lock' --exclude='gc.properties' \
      composeApp/build/ios-link-inputs.sha256 \
      composeApp/build/bin/iosArm64/releaseFramework \
      -C "$gradle_home" caches/build-cache-1 |
      gzip -1 |
      gpg "${gpg_args[@]}" --compress-algo none --cipher-algo AES256 --symmetric \
        --output "$scratch/tasks.gpg" 3<<<"$passphrase"
    mv "$scratch/tasks.gpg" "$archive"
    ;;
  *) exit 2 ;;
esac
