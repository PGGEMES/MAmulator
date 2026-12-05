// SPDX-License-Identifier: GPL-2.0-only
#ifndef CLASSICMAC_CORE_H
#define CLASSICMAC_CORE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

enum { CM_WIDTH = 512, CM_HEIGHT = 342, CM_MAX_DRIVES = 6, CM_MAX_RAM_TRANSFER = 64 };
enum {
    CM_OK, CM_ROM_MISSING, CM_ROM_INVALID, CM_UNSUPPORTED,
    CM_INIT_FAILED, CM_BUSY
};
enum {
    CM_DISK_UNAVAILABLE = -1, CM_DISK_FULL = -2, CM_DISK_INVALID = -3,
    CM_DISK_IN_USE = -4, CM_DISK_SHUTDOWN_REQUIRED = -5
};

enum {
    CM_RAM_PATCHED, CM_RAM_CHANGED, CM_RAM_OUT_OF_RANGE, CM_RAM_UNAVAILABLE
};

/* Each library owns its emulator globals. The bridge calls it under one lock. */
typedef struct {
    int (*start)(const char *rom_path, int ram_kib);
    int (*boot)(void);  /* Optional init after startup media have been attached. */
    void (*stop)(void);
    bool (*tick)(int64_t deadline);
    void (*pause)(void);
    int (*insert)(const char *path, int slot);
    bool (*eject)(int slot);
    const char *(*disk_path)(int slot);
    void (*mouse)(int x, int y, bool relative, int button);
    void (*key)(int code, bool down);
    bool (*type_key)(int code, bool shifted);
    void (*release_input)(void);
    void (*speed)(int speed);
    void (*sound)(bool enabled);
    int width, height, pixel_bytes, audio_rate;
    bool (*frame_pending)(void);
    bool (*frame)(uint8_t *pixels, bool force);
    size_t (*audio)(int16_t *samples, size_t limit);
    int (*warning)(void);
    bool (*read_ram)(size_t offset, uint8_t *buffer, size_t length);
    int (*patch_ram)(size_t offset, const uint8_t *expected, const uint8_t *replacement, size_t length);
    uint8_t *(*save)(size_t *length);
    bool (*restore)(uint8_t *data, size_t length);
} ClassicMacCore;

typedef const ClassicMacCore *(*ClassicMacGetCoreFn)(void);

#ifdef __cplusplus
extern "C" {
#endif
int64_t cm_monotonic_ns(void);
#ifdef __cplusplus
}
#endif

#endif
