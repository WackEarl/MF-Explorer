#!/usr/bin/env bash
# Installs the minified release APK on the booted emulator, starts it and some screens that
# R8 likes to strip, and fails on a crash or on a missing class in logcat. Started by
# reactivecircus/android-emulator-runner after stabilize-emulator.sh. Logcat goes to
# app/build/ci-artifacts/.
set -uo pipefail

out=app/build/ci-artifacts
apk=app/build/outputs/apk/release/app-release.apk
pkg=com.wackearl.mfexplorer
mkdir -p "$out"

# stabilize-emulator.sh turns this on so a Pixel Launcher ANR dialog cannot
# steal focus. Restore it even if the smoke test fails.
restore_error_dialogs() {
    adb shell settings put global hide_error_dialogs 0 >/dev/null 2>&1 || true
}
trap restore_error_dialogs EXIT

adb logcat -c
adb logcat -v threadtime > "$out/logcat.txt" &
logcat_pid=$!

status=0

if ! adb install -r "$apk"; then
    echo "release-smoke: could not install $apk" >&2
    kill "$logcat_pid" 2>/dev/null || true
    wait "$logcat_pid" 2>/dev/null || true
    exit 1
fi

adb shell am start -W -n "$pkg/me.zhanghai.android.files.filelist.FileListActivity" \
    -a android.intent.action.MAIN -c android.intent.category.LAUNCHER
sleep 20

if [[ -z "$(adb shell pidof -s "$pkg" 2>/dev/null | tr -d '\r')" ]]; then
    echo "release-smoke: the app is not running" >&2
    status=1
fi

# Screens that load classes R8 tends to remove. The shell may start activities that are not exported.
for activity in me.zhanghai.android.files.settings.SettingsActivity \
    me.zhanghai.android.files.trash.TrashActivity; do
    adb shell am start -W -n "$pkg/$activity" || true
    sleep 3
done

kill "$logcat_pid" 2>/dev/null || true
wait "$logcat_pid" 2>/dev/null || true

if ! awk -f .github/scripts/logcat-crash-gate.awk "$out/logcat.txt"; then
    echo "release-smoke: FATAL EXCEPTION in $pkg (see logcat.txt)" >&2
    status=1
fi

# Only the app's own processes count; the file is read twice to learn their pids first.
if ! missing=$(awk -f .github/scripts/logcat-missing-class-gate.awk "$out/logcat.txt" "$out/logcat.txt"); then
    echo "release-smoke: missing classes or methods in logcat:" >&2
    echo "$missing" >&2
    status=1
fi

exit "$status"
