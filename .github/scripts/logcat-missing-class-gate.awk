# Fail (exit 1) when a missing class or method concerns com.wackearl.mfexplorer.
# Needs `logcat -v threadtime` and the same file twice: the first pass collects
# the pids of the app's processes (not of its test package), the second prints
# the error lines of those pids and the ones naming the app's packages.
# Finding no app process fails too, so the check cannot pass without looking.
# Only END calls exit, see logcat-crash-gate.awk.
FNR == 1 { pass++ }
pass == 1 {
    if (match($0, /Start proc [0-9]+:com[.]wackearl[.]mfexplorer(:[^\/ ]+)?\//)) {
        own[substr($0, RSTART + length("Start proc ")) + 0] = 1
        started = 1
    }
    next
}
/ClassNotFoundException|NoSuchMethodError|NoSuchAlgorithmException|NoClassDefFoundError/ {
    if (($3 in own) || /com[.]wackearl[.]mfexplorer|me[.]zhanghai[.]android[.]files/) {
        print
        found = 1
    }
}
END {
    if (!started) {
        print "logcat-missing-class-gate: no start of a com.wackearl.mfexplorer process found"
        exit 1
    }
    exit found
}
