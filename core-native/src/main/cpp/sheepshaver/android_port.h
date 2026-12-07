// SPDX-License-Identifier: GPL-2.0-only
#pragma once

#include "core.h"

// Fixed 640x480 window; the guest may switch between 8, 16 and 32 bit depth.
constexpr int PMWidth = 640;
constexpr int PMHeight = 480;
// Mono 16-bit, like the other cores. Sound Manager converts for us.
constexpr int PMAudioRate = 22050;
constexpr unsigned PMAudioFrames = 1024;

// Guest frame buffer: inside the 4 GiB guest window, above everything SheepShaver uses.
constexpr uint32_t PMFrameBase = 0xa0000000u;
constexpr uint32_t PMFrameBytes = PMWidth * PMHeight * 4;

int attach_image(const char *path, int slot);
const char *attached_image(int slot);
void add_image_preferences();
void close_images();

bool color_frame_pending();
bool copy_color_frame(uint8_t *rgba, bool force);

void schedule_audio();
void set_audio_enabled(bool enabled);
void clear_audio();
size_t read_audio(int16_t *samples, size_t limit);

// session.cpp
uint8_t *guest_ptr(uint32_t address);
