// SPDX-License-Identifier: GPL-2.0-only
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <time.h>

#include "core.h"

#define JNI_METHOD(result, method) JNIEXPORT result JNICALL Java_org_classicmac_core_MachineCore_##method
#define TICK_NS 16639259LL
#define HOST_TIME_NS 2000000LL

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t wake;
static pthread_t worker;
static void *library;
static const ClassicMacCore *core;
static bool paused;
static bool exiting;
static bool guest_on;
static jlong frame_sequence;

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)vm;
    (void)reserved;
    pthread_condattr_t attributes;
    if (pthread_condattr_init(&attributes) != 0) return JNI_ERR;
    int status = pthread_condattr_setclock(&attributes, CLOCK_MONOTONIC);
    if (!status) status = pthread_cond_init(&wake, &attributes);
    pthread_condattr_destroy(&attributes);
    return status == 0 ? JNI_VERSION_1_6 : JNI_ERR;
}

static void *run_core(void *unused) {
    (void)unused;
    int64_t next_tick = 0;
    pthread_mutex_lock(&lock);
    while (!exiting) {
        if (paused || !guest_on) {
            next_tick = 0;
            pthread_cond_wait(&wake, &lock);
            continue;
        }
        int64_t now = cm_monotonic_ns();
        if (next_tick == 0) next_tick = now;
        if (now < next_tick) {
            struct timespec deadline = { next_tick / 1000000000LL, next_tick % 1000000000LL };
            pthread_cond_timedwait(&wake, &lock, &deadline);
            continue;
        }
        next_tick += TICK_NS;
        guest_on = core->tick(next_tick - HOST_TIME_NS);
        if (!guest_on) core->pause();
        now = cm_monotonic_ns();
        if (next_tick <= now) next_tick = now + HOST_TIME_NS;
    }
    pthread_mutex_unlock(&lock);
    return NULL;
}

static const char *variant(int model, int ram) {
    switch (model) {
        case 0: return ram == 128 ? "libcm_mac128.so" : NULL;
        case 1: return ram == 512 ? "libcm_mac512.so" : NULL;
        case 2: return ram == 512 ? "libcm_mac512e.so" : NULL;
        case 3:
            switch (ram) {
                case 1024: return "libcm_plus1024.so";
                case 2048: return "libcm_plus2048.so";
                case 4096: return "libcm_plus4096.so";
            }
            break;
        case 4:
            switch (ram) {
                case 1024: return "libcm_se1024.so";
                case 2048: return "libcm_se2048.so";
                case 4096: return "libcm_se4096.so";
            }
            break;
        case 5:
            if (ram == 16384 || ram == 32768 || ram == 65536) return "libcm_quadra.so";
            break;
        case 7: /* Power Macintosh (stock QEMU mac99): Mac OS 9.1+, RAM in KiB, whole MiB steps */
            if (ram >= 131072 && ram <= 2097152 && ram % 1024 == 0) return "libcm_qemu.so";
            break;
        case 6: /* Power Macintosh (SheepShaver): Mac OS 9.x, RAM in KiB, whole MiB steps */
            if (ram >= 32768 && ram <= 786432 && ram % 1024 == 0) return "libcm_powermac.so";
            break;
    }
    return NULL;
}

static void close_library(void) {
    if (core) core->stop();
    if (library) dlclose(library);
    core = NULL;
    library = NULL;
    guest_on = false;
}

static int start_core(const char *path, const char *name, int ram, bool start_paused) {
    if (core) return CM_BUSY;
    library = dlopen(name, RTLD_NOW | RTLD_LOCAL);
    if (!library) {
        __android_log_print(ANDROID_LOG_ERROR, "MAmulator", "Loading %s: %s", name, dlerror());
        return CM_INIT_FAILED;
    }
    ClassicMacGetCoreFn api = (ClassicMacGetCoreFn)dlsym(library, "ClassicMacGetCore");
    if (api) core = api();
    int result = core ? core->start(path, ram) : CM_INIT_FAILED;
    if (result == CM_OK && !start_paused && core->boot) result = core->boot();
    if (result == CM_OK) {
        paused = start_paused;
        guest_on = true;
        exiting = false;
        if (pthread_create(&worker, NULL, run_core, NULL) != 0) result = CM_INIT_FAILED;
    }
    if (result != CM_OK) close_library();
    return result;
}

JNI_METHOD(jint, startNative)(JNIEnv *env, jobject self, jstring path, jint model, jint ram, jboolean start_paused) {
    (void)self;
    if (!path) return CM_ROM_MISSING;
    const char *name = variant(model, ram);
    if (!name) return CM_UNSUPPORTED;
    const char *bytes = (*env)->GetStringUTFChars(env, path, NULL);
    if (!bytes) return CM_INIT_FAILED;
    pthread_mutex_lock(&lock);
    int result = start_core(bytes, name, ram, start_paused);
    pthread_mutex_unlock(&lock);
    (*env)->ReleaseStringUTFChars(env, path, bytes);
    return result;
}

JNI_METHOD(jint, finishBoot)(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    pthread_mutex_lock(&lock);
    int result = CM_INIT_FAILED;
    if (core && paused && !exiting) result = core->boot ? core->boot() : CM_OK;
    pthread_mutex_unlock(&lock);
    return result;
}

JNI_METHOD(jintArray, frameFormatNative)(JNIEnv *env, jobject self) {
    (void)self;
    jint dimensions[3] = {0};
    pthread_mutex_lock(&lock);
    if (core && !exiting) {
        dimensions[0] = core->width;
        dimensions[1] = core->height;
        dimensions[2] = core->pixel_bytes;
    }
    pthread_mutex_unlock(&lock);
    jintArray result = (*env)->NewIntArray(env, 3);
    if (result) (*env)->SetIntArrayRegion(env, result, 0, 3, dimensions);
    return result;
}

JNI_METHOD(jint, audioRate)(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    pthread_mutex_lock(&lock);
    jint rate = core && !exiting ? core->audio_rate : 0;
    pthread_mutex_unlock(&lock);
    return rate;
}

JNI_METHOD(void, stop)(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    pthread_mutex_lock(&lock);
    if (!core || exiting) {
        pthread_mutex_unlock(&lock);
        return;
    }
    exiting = true;
    pthread_cond_signal(&wake);
    pthread_mutex_unlock(&lock);
    pthread_join(worker, NULL);
    pthread_mutex_lock(&lock);
    close_library();
    pthread_mutex_unlock(&lock);
}

JNI_METHOD(void, pause)(JNIEnv *env, jobject self, jboolean new_state) {
    (void)env;
    (void)self;
    pthread_mutex_lock(&lock);
    if (core && !exiting && paused != (bool)new_state) {
        paused = new_state;
        if (paused) core->pause();
        pthread_cond_signal(&wake);
    }
    pthread_mutex_unlock(&lock);
}

JNI_METHOD(jboolean, isRunning)(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    pthread_mutex_lock(&lock);
    bool running = guest_on && !exiting;
    pthread_mutex_unlock(&lock);
    return running;
}

JNI_METHOD(jint, insertDiskNative)(JNIEnv *env, jobject self, jstring path, jint slot) {
    (void)self;
    const char *bytes = (*env)->GetStringUTFChars(env, path, NULL);
    if (!bytes) return CM_DISK_UNAVAILABLE;
    pthread_mutex_lock(&lock);
    int result = core && !exiting ? core->insert(bytes, slot) : CM_DISK_UNAVAILABLE;
    pthread_mutex_unlock(&lock);
    (*env)->ReleaseStringUTFChars(env, path, bytes);
    return result;
}

JNI_METHOD(jboolean, ejectDisk)(JNIEnv *env, jobject self, jint slot) {
    (void)env;
    (void)self;
    pthread_mutex_lock(&lock);
    bool result = core && !exiting && core->eject(slot);
    pthread_mutex_unlock(&lock);
    return result;
}

JNI_METHOD(jobjectArray, mountedDisks)(JNIEnv *env, jobject self) {
    (void)self;
    jclass string_class = (*env)->FindClass(env, "java/lang/String");
    if (!string_class) return NULL;
    jobjectArray result = (*env)->NewObjectArray(env, CM_MAX_DRIVES, string_class, NULL);
    if (!result) return NULL;
    pthread_mutex_lock(&lock);
    for (int slot = 0; core && !exiting && slot < CM_MAX_DRIVES; slot++) {
        const char *path = core->disk_path(slot);
        if (path) {
            jstring entry = (*env)->NewStringUTF(env, path);
            if (!entry) break;
            (*env)->SetObjectArrayElement(env, result, slot, entry);
            (*env)->DeleteLocalRef(env, entry);
        }
    }
    pthread_mutex_unlock(&lock);
    return result;
}

JNI_METHOD(void, sendMouse)(JNIEnv *env, jobject self, jint x, jint y, jboolean relative, jint button) {
    (void)env;
    (void)self;
    pthread_mutex_lock(&lock);
    if (core && !exiting && !paused && guest_on) core->mouse(x, y, relative, button);
    pthread_mutex_unlock(&lock);
}

JNI_METHOD(void, sendKey)(JNIEnv *env, jobject self, jint code, jboolean down) {
    (void)env;
    (void)self;
    pthread_mutex_lock(&lock);
    if (core && !exiting && !paused && guest_on) core->key(code, down);
    pthread_mutex_unlock(&lock);
}

JNI_METHOD(jboolean, typeKey)(JNIEnv *env, jobject self, jint code, jboolean shifted) {
    (void)env;
    (void)self;
    pthread_mutex_lock(&lock);
    bool typed = core && !exiting && !paused && guest_on && core->type_key(code, shifted);
    pthread_mutex_unlock(&lock);
    return typed;
}

JNI_METHOD(void, releaseInput)(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    pthread_mutex_lock(&lock);
    if (core && !exiting) core->release_input();
    pthread_mutex_unlock(&lock);
}

JNI_METHOD(void, setSpeed)(JNIEnv *env, jobject self, jint speed) {
    (void)env;
    (void)self;
    pthread_mutex_lock(&lock);
    if (core && !exiting) core->speed(speed);
    pthread_mutex_unlock(&lock);
}

JNI_METHOD(void, setSound)(JNIEnv *env, jobject self, jboolean enabled) {
    (void)env;
    (void)self;
    pthread_mutex_lock(&lock);
    if (core && !exiting) core->sound(enabled);
    pthread_mutex_unlock(&lock);
}

JNI_METHOD(jboolean, hasFrameChanges)(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    pthread_mutex_lock(&lock);
    bool result = core && !exiting && core->frame_pending();
    pthread_mutex_unlock(&lock);
    return result;
}

JNI_METHOD(jlong, copyFrame)(JNIEnv *env, jobject self, jobject buffer, jlong previous) {
    (void)self;
    uint8_t *pixels = (*env)->GetDirectBufferAddress(env, buffer);
    if (!pixels) return 0;
    const jlong capacity = (*env)->GetDirectBufferCapacity(env, buffer);
    pthread_mutex_lock(&lock);
    jlong result = 0;
    if (core && !exiting && capacity >= (jlong)core->width * core->height * core->pixel_bytes) {
        if (core->frame(pixels, previous != frame_sequence || previous == 0)) frame_sequence++;
        result = frame_sequence;
    }
    pthread_mutex_unlock(&lock);
    return result;
}

JNI_METHOD(jint, readAudio)(JNIEnv *env, jobject self, jshortArray buffer) {
    (void)self;
    jshort samples[1024];
    size_t limit = (size_t)(*env)->GetArrayLength(env, buffer);
    if (limit > 1024) limit = 1024;
    pthread_mutex_lock(&lock);
    jint count = core && !paused && guest_on && !exiting ? (jint)core->audio(samples, limit) : 0;
    pthread_mutex_unlock(&lock);
    if (count) (*env)->SetShortArrayRegion(env, buffer, 0, count, samples);
    return count;
}

JNI_METHOD(jint, takeWarning)(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    pthread_mutex_lock(&lock);
    int result = core && !exiting ? core->warning() : 0;
    pthread_mutex_unlock(&lock);
    return result;
}

JNI_METHOD(jbyteArray, readRam)(JNIEnv *env, jobject self, jint offset, jint length) {
    (void)self;
    if (offset < 0 || length <= 0 || length > CM_MAX_RAM_TRANSFER) return NULL;

    uint8_t buffer[CM_MAX_RAM_TRANSFER];
    pthread_mutex_lock(&lock);
    bool read = core && guest_on && !exiting && core->read_ram((size_t)offset, buffer, (size_t)length);
    pthread_mutex_unlock(&lock);
    if (!read) return NULL;

    jbyteArray result = (*env)->NewByteArray(env, length);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, length, (const jbyte *)buffer);
    return result;
}

JNI_METHOD(jint, patchRam)(
    JNIEnv *env, jobject self, jint offset, jbyteArray original, jbyteArray replacement
) {
    (void)self;
    if (offset < 0 || !original || !replacement) return CM_RAM_OUT_OF_RANGE;

    jsize length = (*env)->GetArrayLength(env, original);
    if (length <= 0 || length > CM_MAX_RAM_TRANSFER || length != (*env)->GetArrayLength(env, replacement)) {
        return CM_RAM_OUT_OF_RANGE;
    }

    uint8_t before[CM_MAX_RAM_TRANSFER], after[CM_MAX_RAM_TRANSFER];
    (*env)->GetByteArrayRegion(env, original, 0, length, (jbyte *)before);
    if ((*env)->ExceptionCheck(env)) return CM_RAM_OUT_OF_RANGE;
    (*env)->GetByteArrayRegion(env, replacement, 0, length, (jbyte *)after);
    if ((*env)->ExceptionCheck(env)) return CM_RAM_OUT_OF_RANGE;

    /* The emulation worker holds the same lock for a complete tick. */
    pthread_mutex_lock(&lock);
    int result = core && guest_on && !exiting
        ? core->patch_ram((size_t)offset, before, after, (size_t)length)
        : CM_RAM_UNAVAILABLE;
    pthread_mutex_unlock(&lock);
    return result;
}

JNI_METHOD(jbyteArray, saveState)(JNIEnv *env, jobject self) {
    (void)self;
    size_t length = 0;
    pthread_mutex_lock(&lock);
    uint8_t *data = core && core->save && paused && guest_on && !exiting ? core->save(&length) : NULL;
    pthread_mutex_unlock(&lock);
    if (!data) return NULL;
    jbyteArray bytes = (*env)->NewByteArray(env, (jsize)length);
    if (bytes) (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)length, (const jbyte *)data);
    free(data);
    return bytes;
}

JNI_METHOD(jboolean, restoreState)(JNIEnv *env, jobject self, jbyteArray bytes) {
    (void)self;
    jsize length = (*env)->GetArrayLength(env, bytes);
    jbyte *data = (*env)->GetByteArrayElements(env, bytes, NULL);
    if (!data) return false;
    pthread_mutex_lock(&lock);
    bool result = core && core->restore && paused && guest_on && !exiting &&
        core->restore((uint8_t *)data, (size_t)length);
    pthread_mutex_unlock(&lock);
    (*env)->ReleaseByteArrayElements(env, bytes, data, JNI_ABORT);
    return result;
}
