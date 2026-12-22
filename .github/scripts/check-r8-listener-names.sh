#!/usr/bin/env bash
# Fails if R8 renamed a method of Player.Listener that the audio player matches by name (see
# AudioMetadataPlayer.MergingListener and the keep rule in app/proguard-rules.pro). A renamed
# method makes the audio player pass the event on unmerged: no file name and no folder cover
# in the release, which neither the debug build nor the unit tests show.
# Usage: check-r8-listener-names.sh <mapping.txt>
set -euo pipefail

mapping=${1:-app/build/outputs/mapping/release/mapping.txt}

awk '
    BEGIN { split("onMediaMetadataChanged onMediaItemTransition", wanted, " "); found = 0; bad = 0 }
    /^[^ #]/ { inside = ($0 ~ /^androidx\.media3\.common\.Player\$Listener -> /); if (inside) { classes++ } next }
    inside {
        for (i in wanted) {
            if (index($0, " " wanted[i] "(") > 0) {
                found++
                if ($NF != wanted[i]) {
                    print "check-r8-listener-names: R8 renamed " wanted[i] ": " $0 > "/dev/stderr"
                    bad++
                }
            }
        }
    }
    END {
        if (classes == 0) { print "check-r8-listener-names: Player$Listener is not in the mapping" > "/dev/stderr"; exit 1 }
        if (found < 2) { print "check-r8-listener-names: found " found " of 2 methods in the mapping" > "/dev/stderr"; exit 1 }
        exit bad > 0 ? 1 : 0
    }
' "$mapping"
echo "check-r8-listener-names: onMediaMetadataChanged and onMediaItemTransition keep their names"
