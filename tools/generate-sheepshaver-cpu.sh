#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-only
# Regenerates core-native/src/main/sheepshaver/generated/ppc-execute-impl.cpp
# (explicit template instantiations of the kpx PowerPC interpreter) the same way
# SheepShaver's Unix Makefile does: cpp -DGENEXEC ppc-decode.cpp | perl genexec.pl
set -eu

root=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
src="$root/core-native/src/main/sheepshaver/src"
port="$root/core-native/src/main/cpp/sheepshaver"
kpx="$src/kpx_cpu/src"
output="$root/core-native/src/main/sheepshaver/generated"

mkdir -p "$output"
"${CXX:-c++}" -E -DGENEXEC -DHAVE_CONFIG_H -DMAMULATOR_SHEEPSHAVER -DMAMULATOR_GUEST_BASE \
    -I"$port" -I"$src/Unix" -I"$src/include" -I"$src/CrossPlatform" \
    -I"$src/kpx_cpu/include" -I"$kpx" -I"$kpx/include" -I"$kpx/cpu" -I"$kpx/cpu/ppc" -I"$kpx/mathlib" -I"$kpx/utils" \
    "$kpx/cpu/ppc/ppc-decode.cpp" | perl "$kpx/cpu/ppc/genexec.pl" > "$output/ppc-execute-impl.cpp"
