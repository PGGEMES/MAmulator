# Basilisk II

The source is from the [macemu repository](https://github.com/cebix/macemu/tree/0fc600a0ea8424130dbde627f6f3f752a229e978/BasiliskII)
at commit `0fc600a0ea8424130dbde627f6f3f752a229e978`. The upstream GitHub
source tarball has SHA-256
`934520c65685779823625dafd07e1c77dd4da5e0775de497b4211ce93dcaebc5`.

The vendored files include the 68k interpreter, Macintosh drivers, portable
Unix definitions and timer, and dummy implementations for unused devices.
The Android port is in `../cpp/basilisk2/`. The port executes the banked
interpreter in bounded slices and leaves guest disk I/O in Basilisk II's
Macintosh drivers. The bridge serializes CPU and device access. The changes
to the upstream interpreter, ADB queue and Unix definitions are guarded
by `B2_MAMULATOR`.

From the repository root, run `tools/generate-basilisk-cpu.sh` with a native C
and C++ compiler to regenerate `generated/` from the upstream `table68k`.
The output is checked in so cross-compiling the Android libraries does not
require running a target binary on the build host.

See `COPYING` and the individual source headers for license details.
