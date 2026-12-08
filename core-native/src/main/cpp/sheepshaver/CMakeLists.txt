# SPDX-License-Identifier: GPL-2.0-only
# Power Macintosh core: SheepShaver (PowerPC interpreter) for Mac OS 9.x.
set(SS "${CMAKE_CURRENT_SOURCE_DIR}/../../sheepshaver")
set(SRC "${SS}/src")
set(KPX "${SRC}/kpx_cpu")

if(NOT CMAKE_SIZEOF_VOID_P EQUAL 8)
    # The guest window is a single 4 GiB reservation; that needs a 64-bit address space.
    message(STATUS "cm_powermac is only built for 64-bit ABIs")
    return()
endif()

set(sheepshaver_sources
    adb.cpp audio.cpp cdrom.cpp disk.cpp emul_op.cpp ether.cpp gfxaccel.cpp macos_util.cpp
    main.cpp name_registry.cpp prefs.cpp prefs_items.cpp rom_patches.cpp rsrc_patches.cpp
    scsi.cpp serial.cpp sony.cpp thunks.cpp timer.cpp user_strings.cpp video.cpp xpram.cpp
    dummy/clip_dummy.cpp dummy/ether_dummy.cpp dummy/scsi_dummy.cpp dummy/serial_dummy.cpp
    Unix/timer_unix.cpp Unix/user_strings_unix.cpp CrossPlatform/vm_alloc.cpp
    kpx_cpu/sheepshaver_glue.cpp
    kpx_cpu/src/cpu/ppc/ppc-cpu.cpp kpx_cpu/src/cpu/ppc/ppc-decode.cpp
    kpx_cpu/src/cpu/ppc/ppc-execute.cpp kpx_cpu/src/cpu/ppc/ppc-translate.cpp
    kpx_cpu/src/mathlib/ieeefp.cpp kpx_cpu/src/mathlib/mathlib.cpp
    kpx_cpu/src/utils/utils-cpuinfo.cpp
)
list(TRANSFORM sheepshaver_sources PREPEND "${SRC}/")

add_library(cm_powermac SHARED
    session.cpp media.cpp video.cpp audio.cpp ../timing.c ${sheepshaver_sources}
)
target_include_directories(cm_powermac PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}" ".." "${SS}/generated"
    "${SRC}/include" "${SRC}/Unix" "${SRC}/CrossPlatform"
    "${KPX}" "${KPX}/include" "${KPX}/src" "${KPX}/src/cpu" "${KPX}/src/cpu/ppc"
    "${KPX}/src/mathlib" "${KPX}/src/utils"
)
target_compile_features(cm_powermac PRIVATE cxx_std_20)
target_compile_definitions(cm_powermac PRIVATE HAVE_CONFIG_H=1 _FILE_OFFSET_BITS=64)
# The upstream sources predate several C++ rules (implicit pointer/int conversions, register).
target_compile_options(cm_powermac PRIVATE -O2 -fno-strict-aliasing -fpermissive
    -Wno-deprecated-declarations -Wno-register -Wno-narrowing)
if(CMAKE_CXX_COMPILER_ID MATCHES "Clang")
    target_compile_options(cm_powermac PRIVATE -Wno-c++11-narrowing -Wno-int-to-pointer-cast
        -Wno-pointer-to-int-cast -Wno-invalid-offsetof)
endif()
set_target_properties(cm_powermac PROPERTIES CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN YES)
target_link_libraries(cm_powermac PRIVATE m)
if(ANDROID)
    target_link_libraries(cm_powermac PRIVATE log)
endif()
if(CMAKE_SYSTEM_NAME MATCHES "Android|Linux")
    target_link_options(cm_powermac PRIVATE -Wl,--no-undefined)
endif()
