#!/usr/bin/env bash
# Signs a release APK with the new key only (APK Signature Scheme v3, one signer, plus the
# lineage that proves the rotation from the original key) and checks the result. Used by
# release.yml with the real key and by android-release-smoke.yml with throwaway keys.
#
# Usage: sign-release.sh <in.apk> <out.apk>
#
# Environment:
#   SIGNING_KEYSTORE   path to the keystore of the new key
#   KEY_ALIAS          key alias (the same alias is used for the key and the store)
#   STORE_PASSWORD     password of the keystore and of the key
#   SIGNING_LINEAGE    path to the lineage file (original key, then new key)
#   EXPECT_NEW_SHA256  SHA-256 of the new certificate, hex, lower case
#   EXPECT_OLD_SHA256  SHA-256 of the original certificate, hex, lower case
#   ANDROID_HOME       Android SDK; apksigner comes from its build-tools/<buildToolsVersion>
#
# minSdk is 31, so every device checks v3 and no v1/v2 signature is needed. The original key
# only lives on in the lineage. The password is passed as env:STORE_PASSWORD, never on the
# command line, and the script never prints it (no set -x).
set -euo pipefail

if [[ $# -ne 2 ]]; then
    echo "usage: $0 <in.apk> <out.apk>" >&2
    exit 2
fi
in_apk=$1
out_apk=$2

for var in SIGNING_KEYSTORE KEY_ALIAS STORE_PASSWORD SIGNING_LINEAGE EXPECT_NEW_SHA256 \
        EXPECT_OLD_SHA256 ANDROID_HOME; do
    if [[ -z "${!var:-}" ]]; then
        echo "sign-release: $var is not set" >&2
        exit 2
    fi
done
export STORE_PASSWORD

# Same version the Gradle build uses, never "the newest installed".
build_tools=$(sed -n "s/^ *buildToolsVersion *= *'\([^']*\)'.*/\1/p" app/build.gradle)
min_sdk=$(sed -n 's/^ *minSdk *\([0-9][0-9]*\).*/\1/p' app/build.gradle)
if [[ -z "$build_tools" ]]; then
    echo "sign-release: buildToolsVersion not found in app/build.gradle" >&2
    exit 1
fi
if [[ -z "$min_sdk" ]] || (( min_sdk < 28 )); then
    echo "sign-release: minSdk '$min_sdk' in app/build.gradle is below 28; v3 only is not enough" >&2
    exit 1
fi
apksigner="$ANDROID_HOME/build-tools/$build_tools/apksigner"
if [[ ! -x "$apksigner" ]]; then
    echo "sign-release: $apksigner is missing (buildToolsVersion $build_tools)" >&2
    exit 1
fi
echo "sign-release: using $apksigner, minSdk $min_sdk"
"$apksigner" version

"$apksigner" sign --in "$in_apk" --out "$out_apk" \
    --v1-signing-enabled false --v2-signing-enabled false --v3-signing-enabled true \
    --lineage "$SIGNING_LINEAGE" --rotation-min-sdk-version "$min_sdk" \
    --ks "$SIGNING_KEYSTORE" --ks-key-alias "$KEY_ALIAS" \
    --ks-pass env:STORE_PASSWORD --key-pass env:STORE_PASSWORD

# Capture first: grep -q on a pipe could kill apksigner with SIGPIPE under pipefail.
verify=$("$apksigner" verify -v --print-certs --min-sdk-version "$min_sdk" "$out_apk")
lineage=$("$apksigner" lineage --in "$out_apk" --print-certs)

if grep -qE 'Verified using v(1 scheme \(JAR signing\)|2 scheme \(APK Signature Scheme v2\)): true' \
        <<< "$verify"; then
    echo "unexpected v1/v2 signature" >&2
    exit 1
fi
grep -qF 'Verified using v3 scheme (APK Signature Scheme v3): true' <<< "$verify" \
    || { echo "v3 signature is missing" >&2; exit 1; }
grep -qE "V3(\\.0|\\.1)? Signer: certificate SHA-256 digest: $EXPECT_NEW_SHA256\$" <<< "$verify" \
    || { echo "v3 signature is not the new key" >&2; exit 1; }
if [[ $(grep -c 'Signer #[0-9]* in lineage certificate SHA-256 digest' <<< "$lineage") -ne 2 ]]; then
    echo "Lineage does not have exactly two signers" >&2
    exit 1
fi
grep -qE "Signer #1 in lineage certificate SHA-256 digest: $EXPECT_OLD_SHA256\$" <<< "$lineage" \
    || { echo "Lineage does not start with the original key" >&2; exit 1; }
grep -qE "Signer #2 in lineage certificate SHA-256 digest: $EXPECT_NEW_SHA256\$" <<< "$lineage" \
    || { echo "Lineage does not end with the new key" >&2; exit 1; }
echo "sign-release: $out_apk is signed with v3 only, new key $EXPECT_NEW_SHA256, lineage from $EXPECT_OLD_SHA256"
