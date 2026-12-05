// SPDX-License-Identifier: GPL-2.0-only
#ifndef CLASSICMAC_SNAPSHOT_H
#define CLASSICMAC_SNAPSHOT_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>

typedef struct {
    uint8_t *bytes;
    size_t limit;
    size_t position;
    bool reading;
    bool failed;
} ClassicMacState;

static inline void state_bytes(ClassicMacState *state, void *value, size_t length) {
    if (state->failed || length > state->limit - state->position) {
        state->failed = true;
        return;
    }
    if (state->bytes && length) {
        if (state->reading) memcpy(value, state->bytes + state->position, length);
        else memcpy(state->bytes + state->position, value, length);
    }
    state->position += length;
}

#define STATE(field) state_bytes(state, &(field), sizeof(field))

void ClassicMacCpuState(ClassicMacState *state);
void ClassicMacMachineState(ClassicMacState *state);
void ClassicMacViaState(ClassicMacState *state);
void ClassicMacSccState(ClassicMacState *state);
void ClassicMacRtcState(ClassicMacState *state);
void ClassicMacScsiState(ClassicMacState *state);
void ClassicMacSonyState(ClassicMacState *state);
void ClassicMacKeyboardState(ClassicMacState *state);
void ClassicMacAdbState(ClassicMacState *state);
void ClassicMacSoundState(ClassicMacState *state);
void ClassicMacSchedulerState(ClassicMacState *state);

#endif
