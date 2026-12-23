#!/usr/bin/env bash
# Update test for the signing change: installs an APK signed the way the old release workflow
# did (v1/v2 with the original key, v3 with the new key plus lineage) and updates it with
# `adb install -r` to an APK signed like the new release (v3 only, new key plus lineage).
# Runs on the booted emulator, started by reactivecircus/android-emulator-runner.
#
# Usage: test-signing-update.sh <legacy-signed.apk> <new-signed.apk>
set -euo pipefail

if [[ $# -ne 2 ]]; then
    echo "usage: $0 <legacy-signed.apk> <new-signed.apk>" >&2
    exit 2
fi
legacy=$1
updated=$2
pkg=com.wackearl.mfexplorer

adb uninstall "$pkg" || true

adb install "$legacy"

# Capture first, and keep going on a non-zero exit so the output is printed either way.
status=0
result=$(adb install -r "$updated" 2>&1) || status=$?
echo "$result"
if [[ $status -ne 0 ]] || ! grep -q 'Success' <<< "$result"; then
    echo "test-signing-update: the update from the legacy signature to v3 only failed" >&2
    exit 1
fi
echo "test-signing-update: update from the legacy signature to v3 only succeeded"
