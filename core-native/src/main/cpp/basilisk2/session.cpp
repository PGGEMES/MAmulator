// SPDX-License-Identifier: GPL-2.0-only
#include "sysdeps.h"

#include <algorithm>
#include <array>
#include <new>

#ifdef __ANDROID__
#include <android/log.h>
#endif

#include "adb.h"
#include "cpu_emulation.h"
#include "main.h"
#include "newcpu.h"
#include "prefs.h"
#include "rom_patches.h"
#include "timer.h"
#include "xpram.h"
#include "android_port.h"

int CPUType, FPUType;
bool CPUIs68060, TwentyFourBitAddressing;
uint32 InterruptFlags;
extern bool quit_program;
extern bool m68k_execute_slice(unsigned instructions);

namespace {
constexpr size_t RomBytes = 1024 * 1024;
constexpr size_t BankBytes = 65536;
constexpr int ShiftKey = 0x38;
constexpr unsigned SliceInstructions = 1024;
std::array<bool, 128> keys;
std::array<bool, 32> mouse_events;
size_t mouse_head, mouse_count;
bool mouse_down;
bool mouse_requested;
bool booted;
bool stopped_by_guest;
unsigned ticks;
int speed = 1;

void alert(const char *message) {
#ifdef __ANDROID__
    __android_log_write(ANDROID_LOG_WARN, "MAmulator/BasiliskII", message);
#else
    fprintf(stderr, "Basilisk II: %s\n", message);
#endif
}

bool supported_rom() {
    if (!CheckROM() || ROMVersion != ROM_VERSION_32) return false;
    uint32_t expected = uint32_t(ROMBaseHost[0]) << 24 | uint32_t(ROMBaseHost[1]) << 16 |
                        uint32_t(ROMBaseHost[2]) << 8 | ROMBaseHost[3];
    uint32_t checksum = 0;
    for (size_t i = 4; i < RomBytes; i += 2)
        checksum += uint32_t(ROMBaseHost[i]) << 8 | ROMBaseHost[i + 1];
    if (checksum != expected) return false;
    // Known Quadra ROM revisions. The same revisions are accepted by the SAF importer.
    switch (checksum) {
        case 0x420dbff3: // Quadra 700/900
        case 0x3dc27823: // Quadra 950
        case 0xf1a6f343: // Quadra/Centris 610/650
        case 0xf1acad13: // Quadra/Centris 610/650/800
        case 0xff7439ee: // Quadra 605
        case 0x06684214: // Quadra 630
            return true;
        default:
            return false;
    }
}

int start(const char *rom_path, int ram_kib) {
    if (ram_kib != 16384 && ram_kib != 32768 && ram_kib != 65536) return CM_UNSUPPORTED;
    FILE *file = fopen(rom_path, "rb");
    if (!file) return CM_ROM_MISSING;
    ROMBaseHost = static_cast<uint8 *>(calloc(RomBytes + BankBytes, 1));
    if (!ROMBaseHost) {
        fclose(file);
        return CM_INIT_FAILED;
    }
    const bool read = fread(ROMBaseHost, 1, RomBytes, file) == RomBytes && fgetc(file) == EOF && !ferror(file);
    fclose(file);
    ROMSize = RomBytes;
    if (!read || !supported_rom()) return CM_ROM_INVALID;
    RAMSize = ram_kib * 1024;
    RAMBaseHost = static_cast<uint8 *>(calloc(RAMSize + BankBytes, 1));
    return RAMBaseHost ? CM_OK : CM_INIT_FAILED;
}

int boot() {
    if (booted) return CM_OK;
    int argc = 0;
    char **argv = nullptr;
    PrefsInit(nullptr, argc, argv);
    PrefsReplaceInt32("cpu", 4);
    PrefsReplaceInt32("modelid", 14); // Quadra 900 (Gestalt 20).
    PrefsReplaceInt32("ramsize", RAMSize);
    PrefsReplaceBool("fpu", true);
    PrefsReplaceBool("idlewait", false);
    add_image_preferences();

    if (!InitAll(nullptr)) {
        // The ROM was checked before initialization, and our video mode is always available.
        // With those checks in place an InitAll failure is a rejected ROM patch.
        Exit680x0();
        ExitAll();
        PrefsExit();
        return CM_ROM_INVALID;
    }
    booted = true;
    stopped_by_guest = false;
    quit_program = false;
    InterruptFlags = 0;
    ticks = 0;
    m68k_reset();
    return CM_OK;
}

void stop() {
    if (booted) {
        Exit680x0();
        ExitAll();
        PrefsExit();
        booted = false;
    }
    close_images();
    clear_audio();
    keys.fill(false);
    mouse_down = mouse_requested = false;
    mouse_head = mouse_count = 0;
    speed = 1;
    free(RAMBaseHost);
    free(ROMBaseHost);
    RAMBaseHost = ROMBaseHost = nullptr;
}

bool tick(int64_t deadline) {
    if (!booted || stopped_by_guest) return false;
    if (mouse_count) {
        mouse_down = mouse_events[mouse_head];
        mouse_head = (mouse_head + 1) % mouse_events.size();
        --mouse_count;
        if (mouse_down) ADBMouseDown(0);
        else ADBMouseUp(0);
    }
    SetInterruptFlag(INTFLAG_60HZ);
    if (++ticks >= 60) {
        ticks = 0;
        WriteMacInt32(0x20c, TimerDateTime());
        SetInterruptFlag(INTFLAG_1HZ);
    }
    schedule_audio();
    TriggerInterrupt();
    // Keep the 60 Hz guest clock and cap the amount of interpreter work per tick.
    const unsigned slices = speed == 0 ? 65536 : 96 * speed;
    for (unsigned i = 0; i < slices; ++i) {
        if (!m68k_execute_slice(SliceInstructions) || cm_monotonic_ns() >= deadline) break;
    }
    return !stopped_by_guest;
}

int insert(const char *path, int slot) {
    return booted ? CM_DISK_SHUTDOWN_REQUIRED : attach_image(path, slot);
}

void mouse(int x, int y, bool relative, int button) {
    const bool button_only = relative && x == 0 && y == 0;
    if (!button_only) {
        ADBSetRelMouseMode(relative);
        if (!relative) {
            x = std::clamp(x, 0, B2Width - 1);
            y = std::clamp(y, 0, B2Height - 1);
        }
        ADBMouseMoved(x, y);
    }
    if (button >= 0 && mouse_requested != (button != 0)) {
        mouse_requested = button != 0;
        // Touch taps arrive as a down/up pair before the guest sees its next VBL.
        if (mouse_count == mouse_events.size()) mouse_head = mouse_count = 0;
        mouse_events[(mouse_head + mouse_count++) % mouse_events.size()] = mouse_requested;
    }
}

void key(int code, bool pressed) {
    if (code < 0 || code >= static_cast<int>(keys.size()) || keys[code] == pressed) return;
    keys[code] = pressed;
    if (pressed) ADBKeyDown(code);
    else ADBKeyUp(code);
}

bool type_key(int code, bool shifted) {
    if (code < 0 || code >= static_cast<int>(keys.size()) || code == ShiftKey || keys[code]) return false;
    const bool shift_held = keys[ShiftKey];
    if (!ADBHasKeySpace(shifted != shift_held ? 4 : 2)) return false;
    key(ShiftKey, shifted);
    key(code, true);
    key(code, false);
    key(ShiftKey, shift_held);
    return true;
}

void release_input() {
    if (!booted) return;
    for (int code = 0; code < static_cast<int>(keys.size()); ++code) key(code, false);
    if (mouse_down) ADBMouseUp(0);
    mouse_down = mouse_requested = false;
    mouse_head = mouse_count = 0;
}

bool ram_range(size_t offset, size_t length) {
    return booted && length > 0 && length <= CM_MAX_RAM_TRANSFER &&
        offset < RAMSize && length <= RAMSize - offset;
}

bool read_ram(size_t offset, uint8_t *buffer, size_t length) {
    if (!ram_range(offset, length)) return false;
    memcpy(buffer, RAMBaseHost + offset, length);
    return true;
}

int patch_ram(size_t offset, const uint8_t *before, const uint8_t *after, size_t length) {
    if (!ram_range(offset, length)) return CM_RAM_OUT_OF_RANGE;
    uint8_t *at = RAMBaseHost + offset;
    if (memcmp(at, before, length) != 0) return CM_RAM_CHANGED;
    memcpy(at, after, length);
    return CM_RAM_PATCHED;
}

const ClassicMacCore core = {
    .start = start,
    .boot = boot,
    .stop = stop,
    .tick = tick,
    .pause = clear_audio,
    .insert = insert,
    .eject = [](int) { return false; },
    .disk_path = attached_image,
    .mouse = mouse,
    .key = key,
    .type_key = type_key,
    .release_input = release_input,
    .speed = [](int value) { speed = std::clamp(value, 0, 2); },
    .sound = set_audio_enabled,
    .width = B2Width,
    .height = B2Height,
    .pixel_bytes = 4,
    .audio_rate = B2AudioRate,
    .frame_pending = color_frame_pending,
    .frame = copy_color_frame,
    .audio = read_audio,
    .warning = [] { return 0; },
    .read_ram = read_ram,
    .patch_ram = patch_ram,
    .save = nullptr,
    .restore = nullptr,
};
}

extern "C" __attribute__((visibility("default"))) const ClassicMacCore *ClassicMacGetCore() {
    return &core;
}

void QuitEmulator() {
    stopped_by_guest = true;
    m68k_emulop_return();
}
void FlushCodeCache(void *, uint32) {}
void ErrorAlert(const char *message) { alert(message); }
void WarningAlert(const char *message) { alert(message); }
bool ChoiceAlert(const char *message, const char *, const char *) {
    alert(message);
    return false;
}

void SetInterruptFlag(uint32 flag) { InterruptFlags |= flag; }
void ClearInterruptFlag(uint32 flag) { InterruptFlags &= ~flag; }

// The MAmulator bridge serializes input, video, and CPU execution.
struct B2_mutex {};
B2_mutex *B2_create_mutex() {
    static B2_mutex unused;
    return &unused;
}
void B2_lock_mutex(B2_mutex *) {}
void B2_unlock_mutex(B2_mutex *) {}
void B2_delete_mutex(B2_mutex *) {}

prefs_desc platform_prefs_items[] = {{nullptr, TYPE_END, false, nullptr}};
void AddPlatformPrefsDefaults() {}
void LoadPrefs(const char *) {}
void SavePrefs() {}
void LoadXPRAM(const char *) { memset(XPRAM, 0, XPRAM_SIZE); }
void SaveXPRAM() {}
void ZapPRAM() { memset(XPRAM, 0, XPRAM_SIZE); }
