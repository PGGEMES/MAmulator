# SPDX-License-Identifier: GPL-2.0-only
set(B2 "${CMAKE_CURRENT_SOURCE_DIR}/../../basilisk2")
set(SRC "${B2}/src")
set(GENERATED "${B2}/generated")

set(basilisk_sources
    adb.cpp audio.cpp cdrom.cpp disk.cpp emul_op.cpp ether.cpp macos_util.cpp
    main.cpp prefs.cpp prefs_items.cpp rom_patches.cpp rsrc_patches.cpp scsi.cpp
    serial.cpp slot_rom.cpp sony.cpp timer.cpp user_strings.cpp video.cpp xpram.cpp
    dummy/clip_dummy.cpp dummy/ether_dummy.cpp dummy/scsi_dummy.cpp dummy/serial_dummy.cpp
    Unix/timer_unix.cpp Unix/user_strings_unix.cpp
    uae_cpu/basilisk_glue.cpp uae_cpu/memory.cpp uae_cpu/newcpu.cpp uae_cpu/readcpu.cpp
    uae_cpu/fpu/fpu_ieee.cpp
)
list(TRANSFORM basilisk_sources PREPEND "${SRC}/")
add_library(cm_quadra SHARED
    session.cpp media.cpp video.cpp audio.cpp ../timing.c
    ${basilisk_sources} "${GENERATED}/cpudefs.cpp" "${GENERATED}/cpustbl.cpp"
)

# The upstream generator groups opcodes so they can be compiled in parallel.
foreach(part RANGE 1 8)
    set(wrapper "${CMAKE_CURRENT_BINARY_DIR}/cpuemu${part}.cpp")
    file(GENERATE OUTPUT "${wrapper}" CONTENT "#define PART_${part} 1\n#include \"cpuemu.cpp\"\n")
    target_sources(cm_quadra PRIVATE "${wrapper}")
endforeach()

target_include_directories(cm_quadra PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}" ".." "${SRC}/include" "${SRC}/Unix"
    "${SRC}/uae_cpu" "${GENERATED}"
)
target_compile_features(cm_quadra PRIVATE cxx_std_20)
target_compile_definitions(cm_quadra PRIVATE _FILE_OFFSET_BITS=64)
target_compile_options(cm_quadra PRIVATE -O2 -fno-strict-aliasing)
set_target_properties(cm_quadra PROPERTIES CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN YES)
target_link_libraries(cm_quadra PRIVATE m)
if(ANDROID)
    target_link_libraries(cm_quadra PRIVATE log)
endif()
if(CMAKE_SYSTEM_NAME MATCHES "Android|Linux")
    target_link_options(cm_quadra PRIVATE -Wl,--no-undefined)
endif()
