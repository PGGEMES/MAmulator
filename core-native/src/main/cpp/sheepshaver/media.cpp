// SPDX-License-Identifier: GPL-2.0-only
#include "sysdeps.h"

#include <array>
#include <cerrno>
#include <string>
#include <sys/stat.h>

#include "cdrom.h"
#include "prefs.h"
#include "sys.h"
#include "android_port.h"

namespace {
struct Image {
    std::string path;
    int fd = -1;
    loff_t offset = 0;
    loff_t length = 0;
    bool optical = false;
    bool read_only = false;
};
std::array<Image, CM_MAX_DRIVES> images;

uint32_t be32(const uint8_t *bytes) {
    return uint32_t(bytes[0]) << 24 | uint32_t(bytes[1]) << 16 |
           uint32_t(bytes[2]) << 8 | bytes[3];
}

void close_image(Image &image) {
    if (image.fd >= 0) {
        if (!image.read_only) fsync(image.fd);
        close(image.fd);
    }
    image = {};
}

size_t transfer(Image &image, void *buffer, loff_t offset, size_t length, bool write) {
    if (image.fd < 0 || offset < 0 || offset >= image.length || (write && image.read_only))
        return 0;
    if (static_cast<uint64_t>(image.length - offset) < length)
        length = static_cast<size_t>(image.length - offset);
    auto *bytes = static_cast<uint8_t *>(buffer);
    size_t done = 0;
    while (done < length) {
        const loff_t position = image.offset + offset + done;
        ssize_t count = write ? pwrite(image.fd, bytes + done, length - done, position)
                              : pread(image.fd, bytes + done, length - done, position);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) break;
        done += count;
    }
    return done;
}
}

int attach_image(const char *path, int slot) {
    int free_slot = -1;
    for (int i = 0; i < CM_MAX_DRIVES; ++i) {
        if (images[i].fd >= 0 && images[i].path == path) return CM_DISK_IN_USE;
        if (images[i].fd < 0 && free_slot < 0) free_slot = i;
    }
    if (slot == -1) slot = free_slot;
    if (slot < 0 || slot >= CM_MAX_DRIVES || images[slot].fd >= 0) return CM_DISK_FULL;

    Image image;
    image.path = path;
    image.optical = image.path.ends_with(".iso") || image.path.ends_with(".toast");
    image.read_only = image.optical;
    image.fd = open(path, O_CLOEXEC | O_NOFOLLOW | (image.read_only ? O_RDONLY : O_RDWR));
    if (image.fd < 0) return CM_DISK_UNAVAILABLE;
    struct stat info;
    if (fstat(image.fd, &info) != 0 || !S_ISREG(info.st_mode) ||
        info.st_size < 1536 || info.st_size > 8LL * 1024 * 1024 * 1024) {
        close_image(image);
        return CM_DISK_INVALID;
    }
    image.length = info.st_size;

    uint8_t dc42[84];
    if (!image.optical && pread(image.fd, dc42, sizeof(dc42), 0) == sizeof(dc42) &&
        dc42[82] == 1 && dc42[83] == 0) {
        const uint32_t data = be32(dc42 + 64);
        const uint32_t tags = be32(dc42 + 68);
        if (data >= 1536 && data % 512 == 0 && 84LL + data + tags == image.length) {
            image.offset = 84;
            image.length = data;
            image.read_only = true; // Disk Copy checksums cover the data.
        }
    }
    if (image.length % (image.optical ? 2048 : 512) != 0) {
        close_image(image);
        return CM_DISK_INVALID;
    }
    images[slot] = std::move(image);
    return slot;
}

const char *attached_image(int slot) {
    if (slot < 0 || slot >= CM_MAX_DRIVES || images[slot].fd < 0) return nullptr;
    return images[slot].path.c_str();
}

void add_image_preferences() {
    for (const auto &image : images) {
        if (image.fd >= 0)
            PrefsAddString(image.optical ? "cdrom" : "disk", image.path.c_str());
    }
    for (const auto &image : images) {
        if (image.fd < 0) continue;
        if (image.optical) PrefsReplaceInt32("bootdriver", CDROMRefNum);
        break;
    }
}

void close_images() {
    for (auto &image : images) close_image(image);
}

void SysAddFloppyPrefs() {}
void SysAddDiskPrefs() {}
void SysAddCDROMPrefs() {}
void SysAddSerialPrefs() {}

void *Sys_open(const char *name, bool) {
    for (auto &image : images) {
        if (image.fd >= 0 && image.path == name) return &image;
    }
    return nullptr;
}

void Sys_close(void *fh) { close_image(*static_cast<Image *>(fh)); }

size_t Sys_read(void *fh, void *buffer, loff_t offset, size_t length) {
    return transfer(*static_cast<Image *>(fh), buffer, offset, length, false);
}
size_t Sys_write(void *fh, void *buffer, loff_t offset, size_t length) {
    return transfer(*static_cast<Image *>(fh), buffer, offset, length, true);
}
loff_t SysGetFileSize(void *fh) { return static_cast<Image *>(fh)->length; }
bool SysIsReadOnly(void *fh) { return static_cast<Image *>(fh)->read_only; }
bool SysIsDiskInserted(void *fh) { return static_cast<Image *>(fh)->fd >= 0; }
bool SysIsFixedDisk(void *fh) { return !static_cast<Image *>(fh)->optical; }
bool SysFormat(void *fh) { return SysIsDiskInserted(fh) && !SysIsReadOnly(fh); }

void SysEject(void *fh) {
    auto &image = *static_cast<Image *>(fh);
    if (image.optical) close_image(image);
}

void SysPreventRemoval(void *) {}
void SysAllowRemoval(void *) {}

bool SysCDReadTOC(void *fh, uint8 *toc) {
    const auto &image = *static_cast<Image *>(fh);
    if (image.fd < 0 || !image.optical) return false;
    // One data track starting at 00:02:00, followed by the lead-out.
    const auto frames = image.length / 2048 + 150;
    const uint8 table[] = {
        0, 20, 1, 1,
        0, 0x14, 1, 0, 0, 0, 2, 0,
        0, 0x14, 0xaa, 0, 0, uint8(frames / 4500), uint8(frames / 75 % 60), uint8(frames % 75),
    };
    memcpy(toc, table, sizeof(table));
    return true;
}

bool SysCDGetPosition(void *, uint8 *) { return false; }
bool SysCDPlay(void *, uint8, uint8, uint8, uint8, uint8, uint8) { return false; }
bool SysCDPause(void *) { return false; }
bool SysCDResume(void *) { return false; }
bool SysCDStop(void *, uint8, uint8, uint8) { return false; }
bool SysCDScan(void *, uint8, uint8, uint8, bool) { return false; }
void SysCDSetVolume(void *, uint8, uint8) {}
void SysCDGetVolume(void *, uint8 &left, uint8 &right) { left = right = 0; }
