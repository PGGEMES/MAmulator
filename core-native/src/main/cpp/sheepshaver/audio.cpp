// SPDX-License-Identifier: GPL-2.0-only
// Audio backend: the Sound Manager mixer is pulled once per block from the 60 Hz tick
// and the samples are queued for the bridge (mono, signed 16 bit, PMAudioRate).
#include "sysdeps.h"

#include <algorithm>
#include <array>

#include "audio.h"
#include "audio_defs.h"
#include "cpu_emulation.h"
#include "main.h"
#include "android_port.h"

namespace {
constexpr unsigned Capacity = 6 * PMAudioFrames;
std::array<int16_t, Capacity> queue;
size_t head, count;
unsigned frame_clock;
bool enabled = true;
bool muted;
uint32 volume = 0x01000100;
}

void AudioInit() {
    AudioStatus.sample_rate = PMAudioRate << 16;
    AudioStatus.sample_size = 16;
    AudioStatus.channels = 1;
    AudioStatus.mixer = 0;
    AudioStatus.num_sources = 0;
    audio_sample_rates.clear();
    audio_sample_sizes.clear();
    audio_channel_counts.clear();
    audio_sample_rates.push_back(PMAudioRate << 16);
    audio_sample_sizes.push_back(16);
    audio_channel_counts.push_back(1);
    audio_component_flags = cmpWantsRegisterMessage | k16BitOut;
    audio_frames_per_block = PMAudioFrames;
    audio_open = true;
}

void AudioExit() {
    audio_open = false;
    clear_audio();
}

void audio_enter_stream() { frame_clock = 0; }
void audio_exit_stream() { clear_audio(); }

// Called once per tick. 60.15 ticks/s, expressed in hundredths to stay in integers.
void schedule_audio() {
    if (AudioStatus.num_sources <= 0 || !audio_data) return;
    frame_clock += PMAudioRate * 100;
    if (frame_clock >= PMAudioFrames * 6015) {
        frame_clock -= PMAudioFrames * 6015;
        SetInterruptFlag(INTFLAG_AUDIO);
    }
}

void AudioInterrupt() {
    if (AudioStatus.mixer) {
        M68kRegisters regs;
        regs.a[0] = audio_data + adatStreamInfo;
        regs.a[1] = AudioStatus.mixer;
        Execute68k(audio_data + adatGetSourceData, &regs);
    } else {
        WriteMacInt32(audio_data + adatStreamInfo, 0);
        return;
    }
    if (!enabled || muted) return;
    const uint32 stream = ReadMacInt32(audio_data + adatStreamInfo);
    if (!stream) return;
    const unsigned frames = std::min<unsigned>(ReadMacInt32(stream + scd_sampleCount), PMAudioFrames);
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

void clear_audio() { head = count = 0; }

size_t read_audio(int16_t *samples, size_t limit) {
    const size_t frames = std::min(limit, count);
    for (size_t i = 0; i < frames; ++i) samples[i] = queue[(head + i) % Capacity];
    head = (head + frames) % Capacity;
    count -= frames;
    return frames;
}
