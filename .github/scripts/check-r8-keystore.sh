#!/usr/bin/env bash
# Fails if R8 removed or renamed the default keystore type of Android (BKS). The app replaces the
# "BC" provider of Android with its own BouncyCastle (see SecurityProviderHelper and the keep rule
# in app/proguard-rules.pro). Without these classes no TLS context can be created, and connecting
# to a WebDAV server crashes the release, which neither the debug build nor the unit tests show.
# Usage: check-r8-keystore.sh <mapping.txt>
set -euo pipefail

mapping=${1:-app/build/outputs/mapping/release/mapping.txt}
package=org.bouncycastle.jcajce.provider.keystore

for class in "$package.BC\$Mappings" "$package.bc.BcKeyStoreSpi\$Std"; do
    if ! grep -qxF "$class -> $class:" "$mapping"; then
        echo "check-r8-keystore: R8 removed or renamed $class" >&2
        exit 1
    fi
done
echo "check-r8-keystore: the default keystore classes keep their names"
