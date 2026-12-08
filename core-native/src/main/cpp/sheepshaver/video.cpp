// SPDX-License-Identifier: GPL-2.0-only
// Video backend for the Android port: one fixed 640x480 "window" that lives in guest memory.
// The bridge converts it to RGBA on demand (copy_color_frame).
#include "sysdeps.h"

#include <array>
#include <cstring>

#include "cpu_emulation.h"
#include "main.h"
#include "prefs.h"
#include "user_strings.h"
#include "video.h"
#include "video_defs.h"
#include "android_port.h"

namespace {
std::array<uint8_t, PMFrameBytes> last_frame;
size_t frame_bytes;
bool dirty;

int depth_bits(int apple_mode) {
    switch (apple_mode) {
        case APPLE_8_BIT: return 8;
        case APPLE_16_BIT: return 16;
        default: return 32;
    }
}

void add_mode(VideoInfo *&p, int apple_mode) {
    p->viType = DIS_WINDOW;
    p->viRowBytes = TrivialBytesPerRow(PMWidth, apple_mode);
    p->viXsize = PMWidth;
    p->viYsize = PMHeight;
    p->viAppleMode = apple_mode;
    p->viAppleID = APPLE_W_640x480;
    ++p;
}

// (Re)attach the frame buffer to the current mode.
void open_display() {
    const VideoInfo &mode = VModes[cur_mode];
    display_type = mode.viType;
    frame_bytes = size_t(mode.viRowBytes) * mode.viYsize;
    memset(guest_ptr(PMFrameBase), 0, PMFrameBytes);
    screen_base = PMFrameBase;
    dirty = true;
}
}

bool VideoInit() {
    VideoInfo *p = VModes;
    add_mode(p, APPLE_8_BIT);
    add_mode(p, APPLE_16_BIT);
    add_mode(p, APPLE_32_BIT);
    p->viType = DIS_INVALID; // end marker
    p->viRowBytes = 0;
    p->viXsize = p->viYsize = 0;
    p->viAppleMode = 0;
    p->viAppleID = 0;

    // 16-bit ("thousands") is the best trade-off between looks and interpreter load.
    cur_mode = 1;
    for (int i = 0; VModes[i].viType != DIS_INVALID; ++i) {
        if (depth_bits(VModes[i].viAppleMode) == PrefsFindInt32("mamulatordepth")) cur_mode = i;
    }
    for (int i = 0; i < 256; ++i) mac_pal[i].red = mac_pal[i].green = mac_pal[i].blue = 255 - i;
    open_display();
    video_activated = true;
    return true;
}

void VideoExit() {
    video_activated = false;
    frame_bytes = 0;
    display_type = DIS_INVALID;
    screen_base = 0;
}

void VideoQuitFullScreen() {}

void VideoVBL() {
    if (private_data != nullptr && private_data->interruptsEnabled)
        VSLDoInterruptService(private_data->vslServiceID);
}

int16 video_mode_change(VidLocals *csSave, uint32 ParamPtr) {
    if (csSave->saveData == ReadMacInt32(ParamPtr + csData) &&
        csSave->saveMode == ReadMacInt16(ParamPtr + csMode))
        return noErr;
    for (int i = 0; VModes[i].viType != DIS_INVALID; ++i) {
        if (ReadMacInt16(ParamPtr + csMode) != VModes[i].viAppleMode ||
            ReadMacInt32(ParamPtr + csData) != VModes[i].viAppleID)
            continue;
        csSave->saveMode = ReadMacInt16(ParamPtr + csMode);
        csSave->saveData = ReadMacInt32(ParamPtr + csData);
        csSave->savePage = ReadMacInt16(ParamPtr + csPage);
        cur_mode = i;
        open_display();
        WriteMacInt32(ParamPtr + csBaseAddr, screen_base);
        csSave->saveBaseAddr = screen_base;
        csSave->saveData = VModes[cur_mode].viAppleID;
        csSave->saveMode = VModes[cur_mode].viAppleMode;
        return noErr;
    }
    return paramErr;
}

void video_set_palette() { dirty = true; }
bool video_can_change_cursor() { return false; }
void video_set_cursor() {}
void video_set_dirty_area(int, int, int, int) {}

bool color_frame_pending() {
    return frame_bytes && (dirty || memcmp(guest_ptr(PMFrameBase), last_frame.data(), frame_bytes));
}

bool copy_color_frame(uint8_t *rgba, bool force) {
    if (!frame_bytes || (!force && !color_frame_pending())) return false;
    const uint8_t *guest = guest_ptr(PMFrameBase);
    memcpy(last_frame.data(), guest, frame_bytes);
    dirty = false;
    const int mode = VModes[cur_mode].viAppleMode;
    for (size_t i = 0; i < size_t(PMWidth) * PMHeight; ++i) {
        const uint8_t *src = last_frame.data();
        if (mode == APPLE_32_BIT) {
            memcpy(rgba, &src[i * 4 + 1], 3); // QuickDraw xRGB, big endian.
        } else if (mode == APPLE_16_BIT) {
            const unsigned pixel = (src[i * 2] << 8) | src[i * 2 + 1];
            rgba[0] = (pixel >> 10 & 31) * 255 / 31;
            rgba[1] = (pixel >> 5 & 31) * 255 / 31;
            rgba[2] = (pixel & 31) * 255 / 31;
        } else {
            const rgb_color &c = mac_pal[src[i]];
            rgba[0] = c.red;
            rgba[1] = c.green;
            rgba[2] = c.blue;
        }
        rgba[3] = 255;
        rgba += 4;
    }
    return true;
}
