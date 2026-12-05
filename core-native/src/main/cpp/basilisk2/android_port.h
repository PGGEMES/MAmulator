// SPDX-License-Identifier: GPL-2.0-only
#pragma once

#include "core.h"

constexpr int B2Width = 640;
constexpr int B2Height = 480;
constexpr int B2AudioRate = 22050;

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
