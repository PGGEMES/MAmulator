// SPDX-License-Identifier: GPL-2.0-only
#pragma once

// Portable, banked UAE interpreter with no process-wide signal handlers.
#define B2_MAMULATOR 1
#define STDC_HEADERS 1
#define HAVE_UNISTD_H 1
#define HAVE_FCNTL_H 1
#define TIME_WITH_SYS_TIME 1
#define HAVE_CLOCK_GETTIME 1
#define HAVE_CADDR_T 1
#define HAVE_LOFF_T 1
#define HAVE_TM_GMTOFF 1
#define HAVE_FENV_H 1
#define HAVE_MATH_H 1
#define SIZEOF_SHORT __SIZEOF_SHORT__
#define SIZEOF_INT __SIZEOF_INT__
#define SIZEOF_LONG __SIZEOF_LONG__
#define SIZEOF_LONG_LONG __SIZEOF_LONG_LONG__
#define SIZEOF_VOID_P __SIZEOF_POINTER__
#define HOST_FLOAT_FORMAT IEEE_FLOAT_FORMAT
#define SIZEOF_FLOAT __SIZEOF_FLOAT__
#define SIZEOF_DOUBLE __SIZEOF_DOUBLE__
#define SIZEOF_LONG_DOUBLE __SIZEOF_LONG_DOUBLE__
#define FPU_IEEE 1
