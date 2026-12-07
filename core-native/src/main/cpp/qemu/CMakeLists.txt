# SPDX-License-Identifier: GPL-2.0-only
# QEMU-backed Power Macintosh core: runs the stock qemu-system-ppc executable
# (tools/qemu/build-android.sh) as a child process, draws its VNC output and drives it by QMP.
add_library(cm_qemu SHARED session.c ../timing.c)
target_include_directories(cm_qemu PRIVATE ".." ".")
target_compile_options(cm_qemu PRIVATE -O2 -Wall -Wextra)
target_compile_definitions(cm_qemu PRIVATE _GNU_SOURCE=1)
target_link_libraries(cm_qemu PRIVATE dl)
if(ANDROID)
    target_link_libraries(cm_qemu PRIVATE log)
endif()
