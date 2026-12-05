#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-only
set -eu

root=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
src="$root/core-native/src/main/basilisk2/src"
port="$root/core-native/src/main/cpp/basilisk2"
output="$root/core-native/src/main/basilisk2/generated"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT HUP INT TERM
cd "$tmp"

compile() {
    "$@" -I"$port" -I"$src/Unix" -I"$src/include" -I"$src/uae_cpu"
}
compile "${CC:-cc}" "$src/uae_cpu/build68k.c" -o build68k
./build68k < "$src/uae_cpu/table68k" > cpudefs.cpp
compile "${CC:-cc}" -c "$src/uae_cpu/gencpu.c" -o gencpu.o
compile "${CXX:-c++}" gencpu.o "$src/uae_cpu/readcpu.cpp" cpudefs.cpp -o gencpu
./gencpu

mkdir -p "$output"
cp cpudefs.cpp cpuemu.cpp cpustbl.cpp cputbl.h "$output/"
