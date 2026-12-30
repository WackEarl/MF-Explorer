#!/usr/bin/env bash
# Update test for the signing change: installs an APK signed like release 2.6.0 (v3 only, new
# key plus lineage) and updates it with `adb install -r` to an APK signed like the next release
# (v3 only, new key, no lineage). Android must drop the past signatures with the update.
# Runs on the booted emulator, started by reactivecircus/android-emulator-runner.
#
# Usage: test-signing-update.sh <lineage-signed.apk> <new-signed.apk>
set -euo pipefail

if [[ $# -ne 2 ]]; then
    echo "usage: $0 <lineage-signed.apk> <new-signed.apk>" >&2
    exit 2
fi
with_lineage=$1
updated=$2
pkg=com.wackearl.mfexplorer

fail() {
    echo "test-signing-update: $1" >&2
    exit 1
}

# Prints the signature lines of the package and sets $past to their "past signatures" lists.
read_past_signatures() {
    local dump
    dump=$(adb shell dumpsys package "$pkg")
    grep 'signatures' <<< "$dump" || true
    past=$(grep -o 'past signatures:\[[^]]*\]' <<< "$dump") || fail "no past signatures field in dumpsys"
}

adb uninstall "$pkg" || true

adb install "$with_lineage"

read_past_signatures
grep -qv '^past signatures:\[\]$' <<< "$past" || fail "past signatures empty before the update"

# Capture first, and keep going on a non-zero exit so the output is printed either way.
status=0
result=$(adb install -r "$updated" 2>&1) || status=$?
echo "$result"
if [[ $status -ne 0 ]] || ! grep -q 'Success' <<< "$result"; then
    fail "the update to the APK without lineage failed"
fi

read_past_signatures
if grep -qv '^past signatures:\[\]$' <<< "$past"; then
    fail "past signatures not empty after the update"
fi
echo "test-signing-update: update succeeded, past signatures filled before and empty after"
