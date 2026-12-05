// SPDX-License-Identifier: GPL-2.0-only
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>
#include <zlib.h>

#include "core.h"
#include "PICOMMON.h"
#include "CNFUDOSG.h"
#include "COMOSGLU.h"
#include "PROGMAIN.h"
#include "SCRNEMDV.h"
#include "SONYEMDV.h"
#include "port.h"
#include "snapshot.h"

#define PbufNew UnboundedPbufNew
#include "PBUFSTDC.h"
#undef PbufNew

_Static_assert(vMacScreenWidth == CM_WIDTH && vMacScreenHeight == CM_HEIGHT &&
    vMacScreenDepth == 0 && NumDrives <= CM_MAX_DRIVES, "Unexpected Mini vMac video or drive configuration");

typedef struct {
    int fd;
    char *path;
    uint32_t size;
    bool dirty;
} Disk;

static Disk disks[NumDrives];
static bool frame_dirty;
static bool sound_enabled = true;
static int warning;
static int64_t tick_deadline;
static time_t last_wall_clock;
static uint8_t sound_block[512];
static int16_t audio_ring[4096];
static size_t audio_read;
static size_t audio_count;
static const size_t audio_capacity = sizeof(audio_ring) / sizeof(*audio_ring);

static void update_clock(void) {
    time_t now = time(NULL);
    if (now == last_wall_clock) return;
    struct tm local;
    if (!localtime_r(&now, &local)) return;
    last_wall_clock = now;
    CurMacDateInSeconds = (uint32_t)((int64_t)now + local.tm_gmtoff + 2082844800LL);
#if AutoTimeZone
    CurMacDelta = ((uint32_t)local.tm_gmtoff & 0x00ffffff) |
        (local.tm_isdst > 0 ? 0x80000000u : 0);
#endif
}

static bool validate_rom(const char *path) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    struct stat info;
    bool valid = fstat(fd, &info) == 0 && S_ISREG(info.st_mode) &&
        info.st_size == kROM_Size;
    size_t read_count = 0;
    while (valid && read_count < kROM_Size) {
        ssize_t count = read(fd, ROM + read_count, kROM_Size - read_count);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) valid = false;
        else read_count += (size_t)count;
    }
    close(fd);
    if (!valid) return false;

    uint32_t header = do_get_mem_long(ROM);
    uint32_t calculated = 0;
    for (size_t offset = 4; offset < kCheckSumRom_Size; offset += 2) {
        calculated += do_get_mem_word(ROM + offset);
    }
    return header == calculated && (header == kRomCheckSum1
#ifdef kRomCheckSum2
        || header == kRomCheckSum2
#endif
#ifdef kRomCheckSum3
        || header == kRomCheckSum3
#endif
    );
}

static void reserve_memory(void) {
    ReserveAllocOneBlock(&ROM, kROM_Size, 5, falseblnr);
    ReserveAllocOneBlock(&screencomparebuff, vMacScreenNumBytes, 5, falseblnr);
    EmulationReserveAlloc();
}

static int boot(const char *rom_path, int ram_kib) {
    (void)ram_kib;
    if (!rom_path || !*rom_path || access(rom_path, R_OK) != 0) return CM_ROM_MISSING;
    ReserveAllocOffset = 0;
    ReserveAllocBigBlock = NULL;
    reserve_memory();
    ReserveAllocBigBlock = calloc(1, ReserveAllocOffset);
    if (!ReserveAllocBigBlock) return CM_INIT_FAILED;
    ReserveAllocOffset = 0;
    reserve_memory();
    for (int i = 0; i < NumDrives; i++) disks[i].fd = -1;

    if (!validate_rom(rom_path)) return CM_ROM_INVALID;
    update_clock();
    ScreenChangedAll();
    DoneWithDrawingForTick();
    InitKeyCodes();
    return ClassicMacInit() ? CM_OK : CM_INIT_FAILED;
}

static void close_core(void) {
    for (int slot = 0; slot < NumDrives; slot++) {
        if (vSonyIsInserted(slot)) ClassicMacEject(slot);
    }
    UnInitPbufs();
    free(ReserveAllocBigBlock);
    ReserveAllocBigBlock = NULL;
}

static bool tick(int64_t deadline) {
    tick_deadline = deadline;
    update_clock();
    if (MyEvtQNeedRecover) {
        MyEvtQNeedRecover = falseblnr;
        MyEvtQTryRecoverFromFull();
    }
    ClassicMacTick();
    if (vSonyNewDiskWanted) {
        vSonyNewDiskWanted = falseblnr;
        if (vSonyNewDiskName != NotAPbuf) {
            if (CheckPbuf(vSonyNewDiskName) == mnvm_noErr) PbufDispose(vSonyNewDiskName);
            vSonyNewDiskName = NotAPbuf;
        }
    }
    return !ForceMacOff;
}

GLOBALOSGLUFUNC blnr ExtraTimeNotOver(void) {
    return cm_monotonic_ns() < tick_deadline;
}

GLOBALOSGLUPROC WaitForNextTick(void) {
    /* ProgramMain's desktop event loop is bypassed by ClassicMacTick. */
    ForceMacOff = trueblnr;
}

GLOBALOSGLUPROC DoneWithDrawingForTick(void) {
    if (ScreenChangedBottom > ScreenChangedTop) {
        frame_dirty = true;
        ScreenClearChanges();
    }
}

GLOBALOSGLUPROC MyMoveBytes(anyp source, anyp target, si5b count) {
    memmove(target, source, (size_t)count);
}

static bool frame_pending(void) {
    return frame_dirty;
}

static bool copy_frame(uint8_t *pixels, bool force) {
    if (!frame_dirty && !force) return false;
    for (size_t i = 0; i < (size_t)vMacScreenMonoNumBytes; i++) {
        const uint8_t packed = screencomparebuff[i];
        for (size_t bit = 0; bit < 8; bit++) {
            pixels[i * 8 + bit] = (packed & (0x80 >> bit)) ? 0 : 255;
        }
    }
    frame_dirty = false;
    return true;
}

GLOBALOSGLUPROC WarnMsgUnsupportedDisk(void) {
    warning = CM_DISK_INVALID;
}

static int take_warning(void) {
    int result = warning;
    warning = 0;
    return result;
}

static int insert_disk(const char *path, int slot) {
    for (int i = 0; i < NumDrives; i++) {
        if (vSonyIsInserted(i) && strcmp(disks[i].path, path) == 0) return CM_DISK_IN_USE;
    }
    tDrive free_slot;
    if (slot < 0) {
        if (!FirstFreeDisk(&free_slot)) return CM_DISK_FULL;
        slot = free_slot;
    }
    if (slot >= NumDrives || vSonyIsInserted(slot)) return CM_DISK_FULL;

    bool locked = false;
    int fd = open(path, O_RDWR | O_CLOEXEC);
    if (fd < 0) {
        locked = true;
        fd = open(path, O_RDONLY | O_CLOEXEC);
    }
    if (fd < 0) return CM_DISK_UNAVAILABLE;
    if (flock(fd, (locked ? LOCK_SH : LOCK_EX) | LOCK_NB) != 0) {
        close(fd);
        return CM_DISK_IN_USE;
    }

    struct stat info;
    if (fstat(fd, &info) != 0 || !S_ISREG(info.st_mode) ||
        info.st_size < 1536 || info.st_size > INT32_MAX) {
        close(fd);
        return CM_DISK_INVALID;
    }
    char *saved_path = strdup(path);
    if (!saved_path) {
        close(fd);
        return CM_DISK_UNAVAILABLE;
    }
    disks[slot] = (Disk){ .fd = fd, .path = saved_path, .size = (uint32_t)info.st_size };
    DiskInsertNotify(slot, locked);
    return slot;
}

GLOBALOSGLUFUNC tMacErr vSonyTransfer(blnr write, ui3p buffer, tDrive drive,
    ui5r offset, ui5r count, ui5r *actual) {
    if (actual) *actual = 0;
    if (drive >= NumDrives || !vSonyIsInserted(drive)) return mnvm_nsDrvErr;
    Disk *disk = &disks[drive];
    if (offset > disk->size || count > disk->size - offset) return mnvm_eofErr;
    if (write && !(vSonyWritableMask & (1u << drive))) return mnvm_wPrErr;

    /* Disk Copy and Finder expect a valid DC42 checksum on eject. Avoid changing its
       file timestamp if the current checksum already matches the volume. */
    if (write && offset == 72 && (count == 4 || count == 8)) {
        uint8_t previous[8];
        if (pread(disk->fd, previous, count, offset) == (ssize_t)count &&
            memcmp(buffer, previous, count) == 0) {
            if (actual) *actual = count;
            return mnvm_noErr;
        }
    }
    ui5r transferred = 0;
    while (transferred < count) {
        ssize_t result = write
            ? pwrite(disk->fd, buffer + transferred, count - transferred, (off_t)offset + transferred)
            : pread(disk->fd, buffer + transferred, count - transferred, (off_t)offset + transferred);
        if (result < 0 && errno == EINTR) continue;
        if (result <= 0) break;
        transferred += (ui5r)result;
    }
    if (write && transferred) disk->dirty = true;
    if (actual) *actual = transferred;
    return transferred == count ? mnvm_noErr : mnvm_miscErr;
}

GLOBALOSGLUFUNC tMacErr vSonyGetSize(tDrive drive, ui5r *size) {
    if (drive >= NumDrives || !vSonyIsInserted(drive)) return mnvm_nsDrvErr;
    *size = disks[drive].size;
    return mnvm_noErr;
}

GLOBALOSGLUFUNC tMacErr vSonyEject(tDrive drive) {
    if (drive >= NumDrives || !vSonyIsInserted(drive)) return mnvm_nsDrvErr;
    Disk *disk = &disks[drive];
    bool synced = !(vSonyWritableMask & (1u << drive)) || fsync(disk->fd) == 0;
    int result = close(disk->fd);
    free(disk->path);
    *disk = (Disk){ .fd = -1 };
    DiskEjectedNotify(drive);
    return synced && result == 0 ? mnvm_noErr : mnvm_miscErr;
}

GLOBALOSGLUFUNC tMacErr vSonyEjectDelete(tDrive drive) {
    (void)drive;
    return mnvm_permErr;
}

GLOBALOSGLUFUNC tMacErr vSonyGetName(tDrive drive, tPbuf *result) {
    if (drive >= NumDrives || !vSonyIsInserted(drive)) return mnvm_nsDrvErr;
    const char *name = strrchr(disks[drive].path, '/');
    name = name ? name + 1 : disks[drive].path;
    size_t length = strlen(name);
    tMacErr error = PbufNew((ui5b)length, result);
    if (error == mnvm_noErr) PbufTransfer((ui3p)name, *result, 0, (ui5r)length, trueblnr);
    return error;
}

GLOBALOSGLUFUNC tMacErr PbufNew(ui5b count, tPbuf *result) {
    if (count > 1024 * 1024) return mnvm_paramErr;
    return UnboundedPbufNew(count, result);
}

GLOBALOSGLUFUNC tMacErr HTCEexport(tPbuf source) {
    (void)source;
    return mnvm_miscErr;
}

GLOBALOSGLUFUNC tMacErr HTCEimport(tPbuf *target) {
    (void)target;
    return mnvm_miscErr;
}

static bool eject_disk(int slot) {
    if (slot < 0 || slot >= NumDrives || !vSonyIsInserted(slot)) return false;
    return ClassicMacEject(slot) == mnvm_noErr;
}

static const char *disk_path(int slot) {
    return slot >= 0 && slot < NumDrives && vSonyIsInserted(slot) ? disks[slot].path : NULL;
}

static void mouse(int x, int y, bool relative, int button) {
    if (relative) MyMousePositionSetDelta((ui4r)x, (ui4r)y);
    else MyMousePositionSet((ui4r)x, (ui4r)y);
    if (button >= 0) MyMouseButtonSet(button != 0);
}

static void key(int code, bool down) {
    if (code >= 0 && code < 128) Keyboard_UpdateKeyMap((ui3r)code, down);
}

static bool key_is_down(int code) {
    const ui3b *key_bytes = (const ui3b *)theKeys;
    return (key_bytes[code / 8] & (1 << (code & 7))) != 0;
}

static bool type_key(int code, bool shifted) {
    if (code < 0 || code >= 128 || code == MKC_Shift ||
        key_is_down(code) || MyEvtQNeedRecover) return false;

    bool add_shift = shifted && !key_is_down(MKC_Shift);
    unsigned int queued = (ui4r)(MyEvtQIn - MyEvtQOut);
    unsigned int events = add_shift ? 4 : 2;
    /* Leave room for mouse events and physical modifier releases. */
    if (queued + events > MyEvtQSz - 4) return false;

    if (add_shift) key(MKC_Shift, true);
    key(code, true);
    key(code, false);
    if (add_shift) key(MKC_Shift, false);
    return true;
}

static void release_input(void) {
    MyEvtQTryRecoverFromFull();
}

GLOBALOSGLUFUNC tpSoundSamp MySound_BeginWrite(ui4r count, ui4r *actual) {
    *actual = count < sizeof(sound_block) ? count : sizeof(sound_block);
    return sound_block;
}

GLOBALOSGLUPROC MySound_EndWrite(ui4r count) {
    if (!sound_enabled) return;
    for (size_t i = 0; i < count; i++) {
        if (audio_count == audio_capacity) {
            audio_read = (audio_read + 1) % audio_capacity;
            audio_count--;
        }
        size_t index = (audio_read + audio_count) % audio_capacity;
        audio_ring[index] = (int16_t)(((int)sound_block[i] - 128) * 256);
        audio_count++;
    }
}

static size_t read_audio(int16_t *samples, size_t limit) {
    size_t count = limit < audio_count ? limit : audio_count;
    for (size_t i = 0; i < count; i++) {
        samples[i] = audio_ring[(audio_read + i) % audio_capacity];
    }
    audio_read = (audio_read + count) % audio_capacity;
    audio_count -= count;
    return count;
}

static void clear_audio(void) {
    audio_read = audio_count = 0;
}

static void set_sound(bool enabled) {
    clear_audio();
    sound_enabled = enabled;
}

static void set_speed(int speed) {
    SpeedValue = speed == 0 ? UINT8_MAX : (speed == 2 ? 1 : 0);
    WantNotAutoSlow = trueblnr;
}

typedef struct {
    uint64_t inode;
    int64_t seconds;
    uint32_t nanoseconds;
    uint32_t bytes;
} DiskStamp;

typedef struct {
    uint32_t version;
    uint32_t model;
    uint32_t ram_bytes;
    uint32_t pointer_bytes;
    uint32_t payload_bytes;
    uint32_t crc;
    DiskStamp disks[CM_MAX_DRIVES];
} SnapshotHeader;

static bool disk_stamps(SnapshotHeader *header, bool flush) {
    for (int i = 0; i < NumDrives; i++) {
        if (!vSonyIsInserted(i)) continue;
        Disk *disk = &disks[i];
        if (flush && disk->dirty) {
            ClassicMacSyncDisk(i);
            if (fsync(disk->fd) != 0) return false;
            disk->dirty = false;
        }
        struct stat info;
        if (fstat(disk->fd, &info) != 0) return false;
        header->disks[i] = (DiskStamp){
            .inode = info.st_ino,
            .seconds = info.st_mtim.tv_sec,
            .nanoseconds = (uint32_t)info.st_mtim.tv_nsec,
            .bytes = (uint32_t)info.st_size
        };
    }
    return true;
}

static void serialize_pbufs(ClassicMacState *state) {
    for (int i = 0; i < NumPbufs && !state->failed; i++) {
        uint32_t length = PbufIsAllocated(i) ? PbufSize[i] : UINT32_MAX;
        STATE(length);
        if (state->failed) return;
        if (state->reading) {
            if (PbufIsAllocated(i)) PbufDispose(i);
            if (length != UINT32_MAX) {
                if (length > 1024 * 1024 || !(PbufDat[i] = malloc(length ? length : 1))) {
                    state->failed = true;
                    return;
                }
                PbufNewNotify(i, length);
            }
        }
        if (length != UINT32_MAX) state_bytes(state, PbufDat[i], length);
    }
}

static void serialize_machine(ClassicMacState *state) {
    state_bytes(state, RAM, kRAM_Size + RAMSafetyMarginFudge);
    STATE(OnTrueTime);
    STATE(vSonyWritableMask);
    STATE(vSonyRawMode);
    STATE(WantMacInterrupt);
    STATE(WantMacReset);
    STATE(CurMouseV);
    STATE(CurMouseH);
    STATE(MyMousePosCurV);
    STATE(MyMousePosCurH);
    STATE(MyMouseButtonState);
    STATE(theKeys);
    STATE(MyEvtQA);
    STATE(MyEvtQIn);
    STATE(MyEvtQOut);
    STATE(MyEvtQNeedRecover);
    ClassicMacMachineState(state);
    ClassicMacCpuState(state);
    ClassicMacViaState(state);
    ClassicMacSccState(state);
    ClassicMacRtcState(state);
#if CurEmMd >= kEmMd_Plus
    ClassicMacScsiState(state);
#endif
    ClassicMacSonyState(state);
#if EmClassicKbrd
    ClassicMacKeyboardState(state);
#endif
#if EmADB
    ClassicMacAdbState(state);
#endif
    ClassicMacSoundState(state);
    ClassicMacSchedulerState(state);
    serialize_pbufs(state);
}

static SnapshotHeader snapshot_header(void) {
    return (SnapshotHeader){
        .version = 1,
        .model = CurEmMd,
        .ram_bytes = kRAM_Size,
        .pointer_bytes = sizeof(void *)
    };
}

static uint8_t *save_state(size_t *length) {
    SnapshotHeader header = snapshot_header();
    if (!disk_stamps(&header, true)) return NULL;

    ClassicMacState measure = { .limit = SIZE_MAX };
    serialize_machine(&measure);
    header.payload_bytes = (uint32_t)measure.position;
    *length = sizeof(header) + header.payload_bytes;
    uint8_t *bytes = malloc(*length);
    if (!bytes) return NULL;

    ClassicMacState writer = { .bytes = bytes + sizeof(header), .limit = header.payload_bytes };
    serialize_machine(&writer);
    if (writer.failed || writer.position != header.payload_bytes) {
        free(bytes);
        return NULL;
    }
    header.crc = (uint32_t)crc32(0, writer.bytes, header.payload_bytes);
    memcpy(bytes, &header, sizeof(header));
    return bytes;
}

static bool restore_state(uint8_t *bytes, size_t length) {
    SnapshotHeader header;
    SnapshotHeader current = snapshot_header();
    if (length < sizeof(header) || !disk_stamps(&current, false)) return false;
    memcpy(&header, bytes, sizeof(header));
    if (header.version != current.version || header.model != current.model ||
        header.ram_bytes != current.ram_bytes || header.pointer_bytes != current.pointer_bytes ||
        header.payload_bytes != length - sizeof(header) ||
        memcmp(header.disks, current.disks, sizeof(header.disks)) != 0) return false;

    uint8_t *payload = bytes + sizeof(header);
    if (header.crc != crc32(0, payload, header.payload_bytes)) return false;
    ClassicMacState reader = { .bytes = payload, .limit = header.payload_bytes, .reading = true };
    serialize_machine(&reader);
    if (reader.failed || reader.position != header.payload_bytes) return false;

    release_input();
    Screen_EndTickNotify();
    ScreenChangedAll();
    DoneWithDrawingForTick();
    return true;
}

static bool valid_ram_range(size_t offset, size_t length) {
    return RAM && length > 0 && length <= CM_MAX_RAM_TRANSFER &&
        offset < kRAM_Size && length <= kRAM_Size - offset;
}

static bool read_ram(size_t offset, uint8_t *buffer, size_t length) {
    if (!valid_ram_range(offset, length)) return false;
    memcpy(buffer, RAM + offset, length);
    return true;
}

static int patch_ram(
    size_t offset, const uint8_t *expected, const uint8_t *replacement, size_t length
) {
    if (!valid_ram_range(offset, length)) return CM_RAM_OUT_OF_RANGE;

    ui3p target = RAM + offset;
    if (memcmp(target, expected, length) != 0) return CM_RAM_CHANGED;

    memcpy(target, replacement, length);
    return CM_RAM_PATCHED;
}

static const ClassicMacCore core = {
    .start = boot,
    .stop = close_core,
    .tick = tick,
    .pause = clear_audio,
    .insert = insert_disk,
    .eject = eject_disk,
    .disk_path = disk_path,
    .mouse = mouse,
    .key = key,
    .type_key = type_key,
    .release_input = release_input,
    .speed = set_speed,
    .sound = set_sound,
    .width = CM_WIDTH,
    .height = CM_HEIGHT,
    .pixel_bytes = 1,
    .audio_rate = 22255,
    .frame_pending = frame_pending,
    .frame = copy_frame,
    .audio = read_audio,
    .warning = take_warning,
    .read_ram = read_ram,
    .patch_ram = patch_ram,
    .save = save_state,
    .restore = restore_state,
};

__attribute__((visibility("default")))
const ClassicMacCore *ClassicMacGetCore(void) {
    return &core;
}
