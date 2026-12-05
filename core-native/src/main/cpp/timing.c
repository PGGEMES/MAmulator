// SPDX-License-Identifier: GPL-2.0-only
#include <time.h>
#include "core.h"

int64_t cm_monotonic_ns(void) {
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (int64_t)now.tv_sec * 1000000000LL + now.tv_nsec;
}
