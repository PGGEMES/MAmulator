// SPDX-License-Identifier: GPL-2.0-only
// Hand-written replacement for the autoconf-generated SheepShaver config.h.
#pragma once

#define MAMULATOR_SHEEPSHAVER 1

// PowerPC interpreter only (no dyngen/JIT: Android forbids W+X pages for apps).
#define EMULATED_PPC 1
// Guest memory is one reserved 4 GiB window; the base is chosen at run time.
// sysdeps.h only tests that this is defined; kpx_cpu/src/cpu/vm.hpp reads the
// run-time variable `VMBaseDiff` when MAMULATOR_GUEST_BASE is set.
#define NATMEM_OFFSET 0
#define MAMULATOR_GUEST_BASE 1

#define STDC_HEADERS 1
#define HAVE_UNISTD_H 1
#define HAVE_FCNTL_H 1
#define HAVE_SYS_TIME_H 1
#define TIME_WITH_SYS_TIME 1
#define HAVE_SYS_MMAN_H 1
#define HAVE_MMAP_VM 1
#define HAVE_MMAP_ANONYMOUS 1
#define HAVE_MMAP_ANON 1
#define HAVE_PTHREADS 1
#define HAVE_PTHREAD_CANCEL 1
#define HAVE_CLOCK_GETTIME 1
#define HAVE_BYTESWAP_H 1
#define HAVE_FENV_H 1
#define HAVE_CADDR_T 1
#define HAVE_LOFF_T 1
#define HAVE_ROUND 1
#define HAVE_ROUNDF 1
#define HAVE_TRUNC 1
#define HAVE_TRUNCF 1
#define HAVE_FLOOR 1
#define HAVE_FLOORF 1
#define HAVE_CEIL 1
#define HAVE_CEILF 1
#define HAVE_EXP2 1
#define HAVE_EXP2F 1
#define HAVE_LOG2 1
#define HAVE_LOG2F 1
#define HAVE_LRINT 1
#define USE_FENV_H 1
#define SIZEOF_SHORT __SIZEOF_SHORT__
#define SIZEOF_INT __SIZEOF_INT__
#define SIZEOF_LONG __SIZEOF_LONG__
#define SIZEOF_LONG_LONG __SIZEOF_LONG_LONG__
#define SIZEOF_VOID_P __SIZEOF_POINTER__
#define SIZEOF_FLOAT __SIZEOF_FLOAT__
#define SIZEOF_DOUBLE __SIZEOF_DOUBLE__
#define SIZEOF_LONG_DOUBLE __SIZEOF_LONG_DOUBLE__
#define HOST_FLOAT_FORMAT IEEE_FLOAT_FORMAT

#ifdef __BIG_ENDIAN__
#define WORDS_BIGENDIAN 1
#endif
