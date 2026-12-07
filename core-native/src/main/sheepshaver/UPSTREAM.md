# SheepShaver

The source is from the [macemu repository](https://github.com/cebix/macemu/tree/0fc600a0ea8424130dbde627f6f3f752a229e978/SheepShaver)
at commit `0fc600a0ea8424130dbde627f6f3f752a229e978` (the same commit as
`../basilisk2`). Files that upstream links into `BasiliskII/src` were copied
as regular files.

Vendored: the kpx PowerPC interpreter (no JIT/dyngen), SheepShaver emulator
glue, ROM patches, drivers and dummy device implementations. The Android port
is in `../cpp/sheepshaver/` (target `cm_powermac`, arm64-v8a only).

Changes to upstream files are guarded by `MAMULATOR_GUEST_BASE` /
`MAMULATOR_SHEEPSHAVER`:

* `vm.hpp`: guest memory through one 4 GiB host window with a runtime base;
  ROM writes are dropped in the interpreter instead of mprotect + SIGSEGV.
* `spcflags.hpp`, `ppc-cpu.cpp`, `sheepshaver_glue.cpp`: time-slice end flag so
  the bridge can run the interpreter in bounded `tick()` slices; the SIGSEGV
  handler is not installed.
* `Unix/sysdeps.h`, `adb.cpp`, `include/adb.h`: ARM `testandset`, ADB key queue.

Run `tools/generate-sheepshaver-cpu.sh` to regenerate
`generated/ppc-execute-impl.cpp`.

See `COPYING` and the individual source headers for license details.
