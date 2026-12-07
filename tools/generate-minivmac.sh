#!/bin/sh
set -eu

root=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
vendor="$root/core-native/src/main/minivmac"
configs="$root/core-native/src/main/cpp/configs"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT HUP INT TERM
"${CC:-cc}" "$vendor/setup/tool.c" -O2 -o "$work/setup"

generate() {
    name=$1
    model=$2
    memory=$3
    drives=$4
    mkdir -p "$work/$name" "$configs/$name"
    (
        cd "$work/$name"
        ../setup -t lx64 -m "$model" -mem "$memory" -drives "$drives" \
            -sound 1 -sss 3 -speed z -sony-sum 1 -sony-tag 1 > setup.sh
        sh setup.sh
        for header in CNFUIALL CNFUDALL CNFUDPIC CNFUIPIC CNFUDOSG; do
            cp "cfg/$header.h" "$configs/$name/$header.h"
        done
        # The Android port supplies its own OS glue.
        sed -n 's|^bld/\([^/]*\)\.o : src/.*|\1.c|p' Makefile |
            sed '/^OSGLUXWN\.c$/d' > "$configs/$name/sources.txt"
    )
}

generate mac128 128K 128K 2
generate mac512 128K 512K 2
generate mac512e 512Ke 512K 6
generate plus1024 Plus 1M 6
generate plus2048 Plus 2M 6
generate plus4096 Plus 4M 6
generate se1024 SE 1M 6
generate se2048 SE 2M 6
generate se4096 SE 4M 6
