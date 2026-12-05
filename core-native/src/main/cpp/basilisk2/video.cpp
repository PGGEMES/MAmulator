// SPDX-License-Identifier: GPL-2.0-only
#include "sysdeps.h"

#include <array>
#include <memory>

#include "cpu_emulation.h"
#include "video.h"
#include "android_port.h"

uint32 MacScreenWidth, MacScreenHeight;

namespace {
// UAE maps frame memory in 64 KiB banks, including one bank past the last full bank.
constexpr size_t GuestBytes = B2Width * B2Height * 4;
constexpr size_t MappedBytes = (GuestBytes / 65536 + 1) * 65536;
std::array<uint8_t, MappedBytes> guest;
std::array<uint8_t, GuestBytes> last_frame;
std::array<uint8_t, 256 * 3> colors_rgb;
size_t frame_bytes;
video_depth depth;
bool dirty;

class AndroidMonitor : public monitor_desc {
public:
    AndroidMonitor() : monitor_desc(
        {{B2Width, B2Height, 0x80, VDEPTH_1BIT, B2Width / 8, 0},
         {B2Width, B2Height, 0x80, VDEPTH_8BIT, B2Width, 0},
         {B2Width, B2Height, 0x80, VDEPTH_16BIT, B2Width * 2, 0},
         {B2Width, B2Height, 0x80, VDEPTH_32BIT, B2Width * 4, 0}},
        VDEPTH_8BIT, 0x80) {}

    void switch_to_current_mode() override {
        const auto &mode = get_current_mode();
        depth = mode.depth;
        frame_bytes = mode.bytes_per_row * mode.y;
        guest.fill(0);
        dirty = true;
        MacScreenWidth = mode.x;
        MacScreenHeight = mode.y;
        MacFrameBaseHost = guest.data();
        MacFrameSize = frame_bytes;
        MacFrameLayout = FLAYOUT_DIRECT;
        set_mac_frame_base(MacFrameBaseMac);
        InitFrameBufferMapping();
    }

    void set_palette(uint8 *colors, int count) override {
        if (count > 0 && count <= 256) {
            memcpy(colors_rgb.data(), colors, count * 3);
            dirty = true;
        }
    }
};

std::unique_ptr<AndroidMonitor> monitor;
}

bool VideoInit(bool classic) {
    if (classic) return false;
    for (size_t i = 0; i < colors_rgb.size(); ++i) colors_rgb[i] = 255 - i / 3;
    monitor = std::make_unique<AndroidMonitor>();
    VideoMonitors.push_back(monitor.get());
    monitor->switch_to_current_mode();
    return true;
}

void VideoExit() {
    VideoMonitors.clear();
    monitor.reset();
    frame_bytes = 0;
    MacFrameBaseHost = nullptr;
}

void VideoInterrupt() {}
void VideoRefresh() {}
void VideoQuitFullScreen() {}

bool color_frame_pending() {
    return frame_bytes && (dirty || memcmp(guest.data(), last_frame.data(), frame_bytes));
}

bool copy_color_frame(uint8_t *rgba, bool force) {
    if (!frame_bytes || (!force && !color_frame_pending())) return false;
    memcpy(last_frame.data(), guest.data(), frame_bytes);
    dirty = false;
    for (size_t i = 0; i < B2Width * B2Height; ++i) {
        if (depth == VDEPTH_32BIT) {
            memcpy(rgba, &guest[i * 4 + 1], 3); // QuickDraw xRGB, big endian.
        } else if (depth == VDEPTH_16BIT) {
            const unsigned pixel = (guest[i * 2] << 8) | guest[i * 2 + 1];
            rgba[0] = (pixel >> 10 & 31) * 255 / 31;
            rgba[1] = (pixel >> 5 & 31) * 255 / 31;
            rgba[2] = (pixel & 31) * 255 / 31;
        } else if (depth == VDEPTH_8BIT) {
            memcpy(rgba, &colors_rgb[guest[i] * 3], 3);
        } else {
            const uint8_t gray = (guest[i / 8] & (0x80 >> (i % 8))) ? 0 : 255;
            rgba[0] = rgba[1] = rgba[2] = gray;
        }
        rgba[3] = 255;
        rgba += 4;
    }
    return true;
}
