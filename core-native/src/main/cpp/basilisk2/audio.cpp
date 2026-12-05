// SPDX-License-Identifier: GPL-2.0-only
#include "sysdeps.h"

#include <algorithm>
#include <array>

#include "audio.h"
#include "audio_defs.h"
#include "cpu_emulation.h"
#include "main.h"
#include "android_port.h"

namespace {
constexpr unsigned Frames = 368;
constexpr unsigned Capacity = 8 * Frames;
std::array<int16_t, Capacity> queue;
size_t head, count;
unsigned frame_clock;
bool enabled = true;
bool muted;
uint32 volume = 0x01000100;
}

void AudioInit() {
    AudioStatus = {B2AudioRate << 16, 16, 1, 0, 0};
    audio_sample_rates = {B2AudioRate << 16};
    audio_sample_sizes = {16};
    audio_channel_counts = {1};
    audio_component_flags = cmpWantsRegisterMessage | k16BitOut;
    audio_frames_per_block = Frames;
    audio_open = true;
}

void AudioExit() {
    audio_open = false;
    clear_audio();
}

void audio_enter_stream() { frame_clock = 0; }
void audio_exit_stream() { clear_audio(); }

void schedule_audio() {
    if (AudioStatus.num_sources <= 0 || !audio_data) return;
    // 60.1 VBL/s, expressed in tenths to avoid floating point in the scheduler.
    frame_clock += B2AudioRate * 10;
    if (frame_clock >= Frames * 601) {
        frame_clock -= Frames * 601;
        SetInterruptFlag(INTFLAG_AUDIO);
    }
}

void AudioInterrupt() {
    if (!AudioStatus.mixer || !audio_data) return;
    M68kRegisters regs{};
    regs.a[0] = audio_data + adatStreamInfo;
    regs.a[1] = AudioStatus.mixer;
    WriteMacInt32(regs.a[0], 0);
    Execute68k(audio_data + adatGetSourceData, &regs);
    if (!enabled || muted) return;
    const uint32 stream = ReadMacInt32(audio_data + adatStreamInfo);
    if (!stream) return;
    const unsigned frames = std::min(ReadMacInt32(stream + scd_sampleCount), Frames);
    const uint32 data = ReadMacInt32(stream + scd_buffer);
    if (!data) return;
    const int gain = ((volume >> 16) + (volume & 0xffff)) / 2;
    if (count + frames > Capacity) {
        head = (head + count + frames - Capacity) % Capacity;
        count = Capacity - frames;
    }
    for (unsigned i = 0; i < frames; ++i) {
        const auto sample = static_cast<int16_t>(ReadMacInt16(data + 2 * i));
        queue[(head + count++) % Capacity] = static_cast<int16_t>(sample * gain / 256);
    }
}

bool audio_set_sample_rate(int index) { return index == 0; }
bool audio_set_sample_size(int index) { return index == 0; }
bool audio_set_channels(int index) { return index == 0; }
bool audio_get_main_mute() { return muted; }
bool audio_get_speaker_mute() { return muted; }
uint32 audio_get_main_volume() { return volume; }
uint32 audio_get_speaker_volume() { return volume; }
void audio_set_main_mute(bool mute) { muted = mute; if (mute) clear_audio(); }
void audio_set_speaker_mute(bool mute) { audio_set_main_mute(mute); }
void audio_set_main_volume(uint32 value) {
    volume = std::min(value >> 16, 256u) << 16 | std::min(value & 0xffff, 256u);
}
void audio_set_speaker_volume(uint32 value) { audio_set_main_volume(value); }

void set_audio_enabled(bool audible) {
    enabled = audible;
    if (!enabled) clear_audio();
}

void clear_audio() {
    head = count = 0;
}

size_t read_audio(int16_t *samples, size_t limit) {
    const size_t frames = std::min(limit, count);
    for (size_t i = 0; i < frames; ++i) samples[i] = queue[(head + i) % Capacity];
    head = (head + frames) % Capacity;
    count -= frames;
    return frames;
}
