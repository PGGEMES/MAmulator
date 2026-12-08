// SPDX-License-Identifier: GPL-2.0-only
// Android port of SheepShaver (PowerPC Mac OS 7.5.2 - 9.0.4) driven by the MAmulator bridge.
//
// Differences from the stock Unix port (Unix/main_unix.cpp):
//  * Single threaded. The bridge calls tick() every 1/60 s; tick() raises the 60 Hz interrupt
//    and runs the PowerPC interpreter until the host deadline. A tiny watchdog thread only
//    sets an atomic CPU flag when the slice is over.
//  * All guest memory lives in one 4 GiB window reserved at start. It is mapped read/write
//    and lazily committed, so stray accesses of the guest to non-existent hardware (the
//    ROM probes serial/SCC addresses) read zero instead of crashing; no SIGSEGV handler.
//  * Writes into the ROM area are dropped by the interpreter (vm.hpp: VM_ROM_GUARD).
//  * SysV shared memory (not available on Android) is replaced by a memfd mapped twice.
#include "sysdeps.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include <fcntl.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifdef __ANDROID__
#include <android/log.h>
#endif

#include "adb.h"
#include "audio.h"
#include "cpu_emulation.h"
#include "emul_op.h"
#include "main.h"
#include "prefs.h"
#include "rom_patches.h"
#include "thunks.h"
#include "timer.h"
#include "vm_alloc.h"
#include "xlowmem.h"
#include "xpram.h"
#include "android_port.h"

// ---- symbols other SheepShaver files expect from main_unix.cpp ------------------------
uint32 RAMBase, RAMSize, ROMBase, KernelDataAddr, BootGlobsAddr, DRCacheAddr, PVR;
int64 CPUClockSpeed, BusClockSpeed, TimebaseSpeed;
uint8 *RAMBaseHost, *ROMBaseHost;
void *TOC = nullptr;
void *R13 = nullptr;
uintptr VMBaseDiff;
uint32 VMRomGuardBase, VMRomGuardSize;
volatile uint32 InterruptFlags;

uint32 SheepMem::page_size;
uintptr SheepMem::zero_page;
uintptr SheepMem::base = 0x60000000;
uintptr SheepMem::proc;
uintptr SheepMem::data;

extern void init_emul_ppc(void);
extern void exit_emul_ppc(void);
extern void emul_ppc(uint32 entry);
extern void emul_ppc_resume(void);
extern void emul_ppc_request_slice_end(void);
extern void emul_ppc_clear_slice_end(void);

namespace {
constexpr uint64_t WindowBytes = 1ull << 32;
constexpr uint32 RamBase = 0x10000000;
constexpr uint32 RomBase = 0x40800000;
constexpr uint32 SigStackSize = 0x10000;
constexpr uint32 MaxRamBytes = 0x30000000 - 0x01000000; // RAM must stay below the ROM at 0x40800000
constexpr int ShiftKey = 0x38;
constexpr uint32 EntryOffset = 0x310000;

uint8_t *window;
uintptr sig_stack;
int kernel_fd = -1;
std::array<bool, 128> keys;
std::array<bool, 32> mouse_events;
size_t mouse_head, mouse_count;
bool mouse_down, mouse_requested;
bool started, booted, rom_loaded, stopped_by_guest;
unsigned ticks;

void alert(const char *message) {
#ifdef __ANDROID__
    __android_log_write(ANDROID_LOG_WARN, "MAmulator/SheepShaver", message);
#else
    fprintf(stderr, "SheepShaver: %s\n", message);
#endif
}

// ---- slice watchdog -------------------------------------------------------------------
class Watchdog {
public:
    Watchdog() : worker([this] { run(); }) {}
    ~Watchdog() {
        {
            std::lock_guard<std::mutex> lock(mutex);
            quit = true;
        }
        wake.notify_all();
        worker.join();
    }
    void arm(int64_t deadline_ns) {
        {
            std::lock_guard<std::mutex> lock(mutex);
            deadline = deadline_ns;
            armed = true;
            ++generation;
        }
        wake.notify_all();
    }
    void disarm() {
        std::lock_guard<std::mutex> lock(mutex);
        armed = false;
        ++generation;
    }

private:
    void run() {
        std::unique_lock<std::mutex> lock(mutex);
        while (!quit) {
            if (!armed) {
                wake.wait(lock);
                continue;
            }
            const auto generation_seen = generation;
            const std::chrono::steady_clock::time_point at{std::chrono::nanoseconds(deadline)};
            wake.wait_until(lock, at);
            if (quit) break;
            if (armed && generation == generation_seen && std::chrono::steady_clock::now() >= at) {
                armed = false;
                emul_ppc_request_slice_end();
            }
        }
    }
    std::mutex mutex;
    std::condition_variable wake;
    int64_t deadline = 0;
    bool armed = false, quit = false;
    uint64_t generation = 0;
    std::thread worker; // declared last: starts after everything else is initialised
};
Watchdog *watchdog;

// ---- guest memory ---------------------------------------------------------------------
bool map_fixed(uint32 address, size_t size) {
    return mmap(window + address, size, PROT_READ | PROT_WRITE,
                MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED | MAP_NORESERVE, -1, 0) != MAP_FAILED;
}

int open_shared_memory(size_t size, const char *scratch_dir) {
    int fd = static_cast<int>(syscall(SYS_memfd_create, "mamulator-kernel", 0));
    if (fd < 0 && scratch_dir) {
        std::string path = std::string(scratch_dir) + "/.kernel-data-XXXXXX";
        std::vector<char> name(path.begin(), path.end());
        name.push_back(0);
        fd = mkstemp(name.data());
        if (fd >= 0) unlink(name.data());
    }
    if (fd >= 0 && ftruncate(fd, size) != 0) {
        close(fd);
        fd = -1;
    }
    return fd;
}

bool map_kernel_data(const char *scratch_dir) {
    const size_t area = (KERNEL_AREA_SIZE + 0xfff) & ~size_t(0xfff);
    kernel_fd = open_shared_memory(area, scratch_dir);
    if (kernel_fd < 0) return false;
    for (uint32 address : {uint32(KERNEL_DATA_BASE) & ~0xfffu, uint32(KERNEL_DATA2_BASE) & ~0xfffu}) {
        if (mmap(window + address, area, PROT_READ | PROT_WRITE, MAP_SHARED | MAP_FIXED, kernel_fd, 0) == MAP_FAILED)
            return false;
    }
    return true;
}

void release_memory() {
    if (kernel_fd >= 0) close(kernel_fd);
    kernel_fd = -1;
    if (window) munmap(window, WindowBytes);
    window = nullptr;
    VMBaseDiff = 0;
    VMRomGuardBase = VMRomGuardSize = 0;
    RAMBaseHost = ROMBaseHost = nullptr;
}

// A "Mac OS ROM" is either a plain 4 MiB image or a CHRP-BOOT file (Mac OS 9.x installs):
// DecodeROM() accepts both, so read the file as is.
constexpr size_t MaxRomFile = 8 * 1024 * 1024;

int read_rom(const char *path, std::vector<uint8> &rom, uint32 &size) {
    FILE *file = fopen(path, "rb");
    if (!file) return CM_ROM_MISSING;
    rom.resize(MaxRomFile + 1);
    const size_t got = fread(rom.data(), 1, rom.size(), file);
    const bool ok = !ferror(file) && got >= 64 * 1024 && got <= MaxRomFile;
    fclose(file);
    if (!ok) {
        char text[96];
        snprintf(text, sizeof text, "ROM file rejected: %zu bytes (need 64 KiB..8 MiB)", got);
        alert(text);
        return CM_ROM_INVALID;
    }
    size = static_cast<uint32>(got);
    // DecodeROM() runs C string searches over CHRP images.
    rom[got] = 0;
    return CM_OK;
}

// The nanokernel id string every supported ROM (Old World and New World) carries.
bool known_rom() {
    static const char *const ids[] = {"Boot TNT", "Boot Alchemy", "Boot Zanzibar", "Boot Gazelle",
                                      "Boot Gossamer", "NewWorld"};
    for (const char *id : ids) {
        if (!memcmp(ROMBaseHost + 0x30d064, id, strlen(id))) return true;
    }
    return false;
}

int start(const char *rom_path, int ram_kib) {
    // SheepShaver needs at least 8 MiB; Mac OS 9 wants 64 MiB or more.
    const uint64_t ram_bytes = uint64_t(ram_kib) * 1024;
    if (ram_kib < 32768 || ram_bytes > MaxRamBytes || ram_kib % 1024 != 0) return CM_UNSUPPORTED;
    std::vector<uint8> rom;
    uint32 rom_size = 0;
    if (int status = read_rom(rom_path, rom, rom_size)) return status;

    void *reserved = mmap(nullptr, WindowBytes, PROT_READ | PROT_WRITE,
                          MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0);
    if (reserved == MAP_FAILED) return CM_INIT_FAILED;
    window = static_cast<uint8_t *>(reserved);
    VMBaseDiff = reinterpret_cast<uintptr>(window);

    // The ROM file normally sits in the app's private files directory, which is a safe
    // place for the fallback scratch file as well.
    std::string dir = rom_path;
    dir = dir.substr(0, dir.find_last_of('/') == std::string::npos ? 0 : dir.find_last_of('/'));
    if (!map_kernel_data(dir.empty() ? nullptr : dir.c_str()) ||
        !map_fixed(DR_EMULATOR_BASE, DR_EMULATOR_SIZE) ||
        !map_fixed(DR_CACHE_BASE, DR_CACHE_SIZE)) {
        release_memory();
        return CM_INIT_FAILED;
    }
    KernelDataAddr = KERNEL_DATA_BASE;
    DRCacheAddr = DR_CACHE_BASE;

    // SheepShaver globals, zero page, interrupt stack.
    if (!SheepMem::Init()) {
        release_memory();
        return CM_INIT_FAILED;
    }

    RAMSize = static_cast<uint32>(ram_bytes);
    RAMBase = RamBase;
    RAMBaseHost = window + RAMBase;
    ROMBase = RomBase;
    ROMBaseHost = window + ROMBase;
    if (!map_fixed(0, 0x3000)) { // low memory (already covered by the window; clears it)
        release_memory();
        return CM_INIT_FAILED;
    }

    if (!DecodeROM(rom.data(), rom_size)) {
        char text[128];
        snprintf(text, sizeof text,
                 "ROM not recognised: %u bytes, not a plain 4 MiB image or a CHRP-BOOT file (head %02x %02x %02x %02x)",
                 rom_size, rom[0], rom[1], rom[2], rom[3]);
        alert(text);
        release_memory();
        return CM_ROM_INVALID;
    }
    if (!known_rom()) {
        char text[128];
        snprintf(text, sizeof text, "ROM decoded but nanokernel id at 0x30d064 is unknown: \"%.16s\"",
                 reinterpret_cast<const char *>(ROMBaseHost + 0x30d064));
        alert(text);
        release_memory();
        return CM_ROM_INVALID;
    }
    rom_loaded = true;
    return CM_OK;
}

void get_system_info() {
    // Emulated CPU: PowerPC 750/7400 class, like the Unix port with EMULATED_PPC.
    PVR = 0x000c0000;
    CPUClockSpeed = 100000000;
    BusClockSpeed = 100000000;
    TimebaseSpeed = 25000000;
}

int boot() {
    if (booted) return CM_OK;
    if (!rom_loaded) return CM_INIT_FAILED;
    int argc = 0;
    char **argv = nullptr;
    PrefsInit(nullptr, argc, argv);
    PrefsReplaceInt32("ramsize", RAMSize);
    PrefsReplaceBool("nosound", false);
    PrefsReplaceBool("nogui", true);
    PrefsReplaceBool("jit", false);
    PrefsReplaceBool("ignoresegv", true);
    PrefsReplaceString("screen", "win/640/480");
    PrefsReplaceBool("idlewait", false);
    add_image_preferences();
    get_system_info();

    watchdog = new Watchdog();
    if (!InitAll(nullptr)) {
        ExitAll();
        PrefsExit();
        delete watchdog;
        watchdog = nullptr;
        return CM_ROM_INVALID;
    }
    // ROM is patched now: from here on guest writes to it are ignored.
    VMRomGuardBase = ROMBase;
    VMRomGuardSize = ROM_AREA_SIZE;
    init_emul_ppc();
    booted = true;
    started = false;
    stopped_by_guest = false;
    InterruptFlags = 0;
    ticks = 0;
    return CM_OK;
}

void stop() {
    if (watchdog) {
        watchdog->disarm();
        delete watchdog;
        watchdog = nullptr;
    }
    if (booted) {
        exit_emul_ppc();
        ExitAll();
        PrefsExit();
        booted = false;
    }
    close_images();
    clear_audio();
    keys.fill(false);
    mouse_down = mouse_requested = false;
    mouse_head = mouse_count = 0;
    started = rom_loaded = false;
    release_memory();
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
    if (++ticks > 60) { // pseudo 1 Hz interrupt: update the Mac clock
        ticks = 0;
        WriteMacInt32(0x20c, TimerDateTime());
    }
    if (int32(ReadMacInt32(XLM_IRQ_NEST)) == 0) SetInterruptFlag(INTFLAG_VIA);
    schedule_audio();
    TriggerInterrupt();

    // Always let the guest run for at least 2 ms, even when the host is late.
    const int64_t floor_ns = cm_monotonic_ns() + 2000000;
    watchdog->arm(std::max(deadline, floor_ns));
    emul_ppc_clear_slice_end();
    if (!started) {
        started = true;
        emul_ppc(ROMBase + EntryOffset);
    } else {
        emul_ppc_resume();
    }
    watchdog->disarm();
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
            x = std::clamp(x, 0, PMWidth - 1);
            y = std::clamp(y, 0, PMHeight - 1);
        }
        ADBMouseMoved(x, y);
    }
    if (button >= 0 && mouse_requested != (button != 0)) {
        mouse_requested = button != 0;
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
    .speed = [](int) {},
    .sound = set_audio_enabled,
    .width = PMWidth,
    .height = PMHeight,
    .pixel_bytes = 4,
    .audio_rate = PMAudioRate,
    .frame_pending = color_frame_pending,
    .frame = copy_color_frame,
    .audio = read_audio,
    .warning = [] { return 0; },
    .read_ram = read_ram,
    .patch_ram = patch_ram,
    .save = nullptr,
    .restore = nullptr,
};
} // namespace

uint8_t *guest_ptr(uint32_t address) { return window + address; }

extern "C" __attribute__((visibility("default"))) const ClassicMacCore *ClassicMacGetCore() {
    return &core;
}

// ---- hooks required by the emulator ---------------------------------------------------
void QuitEmulator() {
    stopped_by_guest = true;
    emul_ppc_request_slice_end();
}
void ErrorAlert(const char *message) { alert(message); }
void WarningAlert(const char *message) { alert(message); }
bool ChoiceAlert(const char *message, const char *, const char *) {
    alert(message);
    return false;
}

uintptr SignalStackBase() { return sig_stack + SigStackSize; }
void MakeExecutable(int, uint32, uint32) {} // interpreter only
void Dump68kRegs(M68kRegisters *r) {
    for (int i = 0; i < 8; ++i)
        alert((std::string("d") + char('0' + i) + "=" + std::to_string(r->d[i]) +
               " a" + char('0' + i) + "=" + std::to_string(r->a[i])).c_str());
}

// Everything runs on the bridge thread: plain operations are atomic enough.
int atomic_add(int *var, int v) { int old = *var; *var += v; return old; }
int atomic_and(int *var, int v) { int old = *var; *var &= v; return old; }
int atomic_or(int *var, int v) { int old = *var; *var |= v; return old; }

void SetInterruptFlag(uint32 flag) { InterruptFlags |= flag; }
void ClearInterruptFlag(uint32 flag) { InterruptFlags &= ~flag; }
void DisableInterrupt() { WriteMacInt32(XLM_IRQ_NEST, int32(ReadMacInt32(XLM_IRQ_NEST)) + 1); }
void EnableInterrupt() { WriteMacInt32(XLM_IRQ_NEST, int32(ReadMacInt32(XLM_IRQ_NEST)) - 1); }

// Same layout as the Unix port; the whole window is already mapped, so only the bookkeeping
// remains. (Unlike upstream the zero page stays writable: nothing could skip a faulting store.)
bool SheepMem::Init() {
    page_size = getpagesize();
    proc = base;
    zero_page = proc + (size / 2);
    sig_stack = base + size;
    data = base + size;
    return map_fixed(base, size + SigStackSize);
}
void SheepMem::Exit() {}

struct B2_mutex {};
B2_mutex *B2_create_mutex() {
    static B2_mutex unused;
    return &unused;
}
void B2_lock_mutex(B2_mutex *) {}
void B2_unlock_mutex(B2_mutex *) {}
void B2_delete_mutex(B2_mutex *) {}

// ---- preferences / NVRAM: nothing is persisted by the core ----------------------------
prefs_desc platform_prefs_items[] = {{nullptr, TYPE_END, false, nullptr}};
void AddPlatformPrefsDefaults() {}
void LoadPrefs(const char *) {}
void SavePrefs() {}
void prefs_init() {}
void prefs_exit() {}
void LoadXPRAM(const char *) { memset(XPRAM, 0, XPRAM_SIZE); }
void SaveXPRAM() {}

// ---- external file system (host folder sharing) is not available ----------------------
void ExtFSInit() {}
void ExtFSExit() {}
void InstallExtFS() {}
int16 ExtFSComm(uint16, uint32, uint32) { return -50; }                // paramErr
int16 ExtFSHFS(uint32, uint16, uint32, uint32, int16) { return -50; } // paramErr
