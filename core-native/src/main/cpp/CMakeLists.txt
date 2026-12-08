# SPDX-License-Identifier: GPL-2.0-only
cmake_minimum_required(VERSION 3.22.1)
project(ClassicMac LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_VISIBILITY_PRESET hidden)
set(MINIVMAC "${CMAKE_CURRENT_SOURCE_DIR}/../minivmac/src")

if(ANDROID)
    add_library(classicmac SHARED jni.c timing.c)
    target_link_libraries(classicmac PRIVATE dl log)
endif()

function(add_mac variant)
    set(config "${CMAKE_CURRENT_SOURCE_DIR}/configs/${variant}")
    file(STRINGS "${config}/sources.txt" generated_sources)
    list(TRANSFORM generated_sources PREPEND "${MINIVMAC}/")
    add_library(cm_${variant} SHARED platform.c timing.c ${generated_sources})
    target_include_directories(cm_${variant} PRIVATE "${config}" "${MINIVMAC}" "${CMAKE_CURRENT_SOURCE_DIR}")
    target_compile_definitions(cm_${variant} PRIVATE CLASSICMAC_ANDROID=1)
    target_compile_options(cm_${variant} PRIVATE -O2 -fno-strict-aliasing)
    target_link_libraries(cm_${variant} PRIVATE z)
endfunction()

foreach(variant mac128 mac512 mac512e plus1024 plus2048 plus4096 se1024 se2048 se4096)
    add_mac(${variant})
endforeach()

add_subdirectory(basilisk2)
add_subdirectory(sheepshaver)
add_subdirectory(qemu)
