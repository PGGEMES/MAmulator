# Mini vMac 37.03

The upstream tree in `src/main/minivmac` comes from the Gryphel release
`minivmac-37.03.src.tgz`. The archive SHA-256 is
`5f840fa5943dae6dcb6c0d81d1d78381795b89de1efea33e9d819d0a676d1ac7`.
[Official source archive](https://www.gryphel.com/d/minivmac/minivmac-37.03/minivmac-37.03.src.tgz)

Run `sh tools/generate-minivmac.sh` at the repository root with a host C
compiler to regenerate the checked-in build profiles. The generator's
`lx64` target supplies portable fixed-width C types and compile-time Mac
hardware settings. CMake uses the generated list of core translation units
with the Android glue and NDK compiler for each ABI. The original Mac 512K
uses the 128K target with 512 KiB of RAM.
