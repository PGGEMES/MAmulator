// SPDX-License-Identifier: GPL-2.0-only
//
// Power Macintosh (Mac OS 9.1+) core backed by stock QEMU (machine mac99, G4).
//
// The emulator is not linked into the process: qemu-system-ppc is started as a child process
// from the application's native library directory. This core
//   * draws the guest screen from QEMU's VNC server (unix socket, raw encoding),
//   * sends keyboard and mouse events through the QMP monitor (input-send-event),
//   * pauses/resumes the guest with the QMP "stop"/"cont" commands.
// All sockets are non-blocking and are serviced from tick(), which the bridge calls ~60 times
// per second; the guest itself runs in the QEMU process at its own pace.
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <libgen.h>
#include <signal.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>
#ifdef __ANDROID__
#include <android/log.h>
#endif
#include "core.h"

enum {
    CanvasWidth = 800, CanvasHeight = 600, Drives = 4,
    MinRamMiB = 128, MaxRamMiB = 2048,
    OutCapacity = 64 * 1024, ConnectTimeoutMs = 90000,
};

typedef enum {
    RfbVersion, RfbSecurityCount, RfbSecurityTypes, RfbSecurityResult, RfbServerInit,
    RfbMessage, RfbUpdateHeader, RfbRectHeader, RfbRectData, RfbColourMapHeader, RfbColourMapData,
    RfbCutHeader, RfbCutData, RfbFailed,
} RfbState;

static struct {
    bool started, booted, shutdown, paused, resume_pending;
    pid_t child;
    char dir[512], binary[600], vnc_path[600], qmp_path[600], log_path[600];
    int ram_mib;
    char *disk[Drives];

    int vnc_fd, qmp_fd;
    int64_t spawned_ns;
    bool qmp_greeted, qmp_ready;
    char out[OutCapacity];
    size_t out_len;

    uint8_t *in;
    size_t in_len, in_cap;
    RfbState state;
    uint32_t rects_left;
    uint16_t rect_x, rect_y, rect_w, rect_h;
    int32_t rect_encoding;
    size_t pending_bytes;
    uint8_t *fb; // RGBA at the guest's current resolution
    int fb_w, fb_h;
    bool dirty;

    bool keys[256], button_down;
    int cursor_x, cursor_y;
    bool cursor_known;
} s = { .vnc_fd = -1, .qmp_fd = -1, .child = -1 };

static void log_line(const char *format, ...) {
    char text[512];
    va_list args;
    va_start(args, format);
    vsnprintf(text, sizeof text, format, args);
    va_end(args);
#ifdef __ANDROID__
    __android_log_print(ANDROID_LOG_INFO, "MAmulator/QEMU", "%s", text);
#else
    fprintf(stderr, "[qemu core] %s\n", text);
#endif
}

// ---- QMP key names for Mac ADB virtual key codes (US layout) ----------------------------
static const char *qcode_for(int adb) {
    switch (adb) {
        case 0x00: return "a"; case 0x01: return "s"; case 0x02: return "d"; case 0x03: return "f";
        case 0x04: return "h"; case 0x05: return "g"; case 0x06: return "z"; case 0x07: return "x";
        case 0x08: return "c"; case 0x09: return "v"; case 0x0B: return "b"; case 0x0C: return "q";
        case 0x0D: return "w"; case 0x0E: return "e"; case 0x0F: return "r"; case 0x10: return "y";
        case 0x11: return "t"; case 0x12: return "1"; case 0x13: return "2"; case 0x14: return "3";
        case 0x15: return "4"; case 0x16: return "6"; case 0x17: return "5"; case 0x18: return "equal";
        case 0x19: return "9"; case 0x1A: return "7"; case 0x1B: return "minus"; case 0x1C: return "8";
        case 0x1D: return "0"; case 0x1E: return "bracket_right"; case 0x1F: return "o";
        case 0x20: return "u"; case 0x21: return "bracket_left"; case 0x22: return "i";
        case 0x23: return "p"; case 0x24: return "ret"; case 0x25: return "l"; case 0x26: return "j";
        case 0x27: return "apostrophe"; case 0x28: return "k"; case 0x29: return "semicolon";
        case 0x2A: return "backslash"; case 0x2B: return "comma"; case 0x2C: return "slash";
        case 0x2D: return "n"; case 0x2E: return "m"; case 0x2F: return "dot"; case 0x30: return "tab";
        case 0x31: return "spc"; case 0x32: return "grave_accent"; case 0x33: return "backspace";
        case 0x35: return "esc"; case 0x37: return "meta_l"; case 0x38: return "shift";
        case 0x39: return "caps_lock"; case 0x3A: return "alt"; case 0x3B: return "ctrl";
        case 0x41: return "kp_decimal"; case 0x43: return "kp_multiply"; case 0x45: return "kp_add";
        case 0x4B: return "kp_divide"; case 0x4C: return "kp_enter"; case 0x4E: return "kp_subtract";
        case 0x51: return "kp_equals"; case 0x52: return "kp_0"; case 0x53: return "kp_1";
        case 0x54: return "kp_2"; case 0x55: return "kp_3"; case 0x56: return "kp_4";
        case 0x57: return "kp_5"; case 0x58: return "kp_6"; case 0x59: return "kp_7";
        case 0x5B: return "kp_8"; case 0x5C: return "kp_9";
        case 0x60: return "f5"; case 0x61: return "f6"; case 0x62: return "f7"; case 0x63: return "f3";
        case 0x64: return "f8"; case 0x65: return "f9"; case 0x67: return "f11"; case 0x6D: return "f10";
        case 0x6F: return "f12"; case 0x72: return "insert"; case 0x73: return "home";
        case 0x74: return "pgup"; case 0x75: return "delete"; case 0x76: return "f4";
        case 0x77: return "end"; case 0x78: return "f2"; case 0x79: return "pgdn"; case 0x7A: return "f1";
        case 0x7B: return "left"; case 0x7C: return "right"; case 0x7D: return "down"; case 0x7E: return "up";
        default: return NULL;
    }
}

// ---- sockets -----------------------------------------------------------------------------
static int connect_unix(const char *path) {
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    struct sockaddr_un address = { .sun_family = AF_UNIX };
    if (strlen(path) >= sizeof address.sun_path) {
        close(fd);
        return -1;
    }
    strcpy(address.sun_path, path);
    if (connect(fd, (struct sockaddr *)&address, sizeof address) != 0) {
        close(fd);
        return -1;
    }
    fcntl(fd, F_SETFL, fcntl(fd, F_GETFL) | O_NONBLOCK);
    return fd;
}

static bool send_all_blocking(int fd, const void *data, size_t length) {
    const uint8_t *bytes = data;
    int64_t deadline = cm_monotonic_ns() + 500000000LL;
    while (length > 0) {
        ssize_t n = send(fd, bytes, length, MSG_NOSIGNAL);
        if (n > 0) { bytes += n; length -= (size_t)n; continue; }
        if (n < 0 && (errno == EAGAIN || errno == EINTR) && cm_monotonic_ns() < deadline) {
            usleep(1000);
            continue;
        }
        return false;
    }
    return true;
}

// ---- QMP ---------------------------------------------------------------------------------
static void qmp_flush(void) {
    if (s.qmp_fd < 0 || !s.qmp_ready) return;
    while (s.out_len > 0) {
        ssize_t n = send(s.qmp_fd, s.out, s.out_len, MSG_NOSIGNAL);
        if (n > 0) {
            memmove(s.out, s.out + n, s.out_len - (size_t)n);
            s.out_len -= (size_t)n;
        } else {
            if (n < 0 && (errno == EAGAIN || errno == EINTR)) return;
            close(s.qmp_fd);
            s.qmp_fd = -1;
            return;
        }
    }
}

static void qmp_queue(const char *format, ...) {
    char text[512];
    va_list args;
    va_start(args, format);
    int n = vsnprintf(text, sizeof text - 1, format, args);
    va_end(args);
    if (n <= 0 || (size_t)n >= sizeof text - 1) return;
    text[n++] = '\n';
    if (s.out_len + (size_t)n > sizeof s.out) return; // monitor is stuck: drop input
    memcpy(s.out + s.out_len, text, (size_t)n);
    s.out_len += (size_t)n;
    qmp_flush();
}

static void qmp_key(const char *qcode, bool down) {
    qmp_queue("{\"execute\":\"input-send-event\",\"arguments\":{\"events\":[{\"type\":\"key\","
              "\"data\":{\"down\":%s,\"key\":{\"type\":\"qcode\",\"data\":\"%s\"}}}]}}",
              down ? "true" : "false", qcode);
}

static void qmp_button(bool down) {
    qmp_queue("{\"execute\":\"input-send-event\",\"arguments\":{\"events\":[{\"type\":\"btn\","
              "\"data\":{\"down\":%s,\"button\":\"left\"}}]}}", down ? "true" : "false");
}

static void qmp_move(int dx, int dy) {
    if (!dx && !dy) return;
    qmp_queue("{\"execute\":\"input-send-event\",\"arguments\":{\"events\":["
              "{\"type\":\"rel\",\"data\":{\"axis\":\"x\",\"value\":%d}},"
              "{\"type\":\"rel\",\"data\":{\"axis\":\"y\",\"value\":%d}}]}}", dx, dy);
}

static void qmp_service(void) {
    if (s.qmp_fd < 0) {
        if (s.qmp_ready || !s.child || s.child < 0) return;
        s.qmp_fd = connect_unix(s.qmp_path);
        if (s.qmp_fd < 0) return;
        s.qmp_greeted = false;
    }
    char text[2048];
    for (;;) {
        ssize_t n = recv(s.qmp_fd, text, sizeof text - 1, 0);
        if (n > 0) {
            text[n] = 0;
            if (!s.qmp_greeted && strstr(text, "\"QMP\"")) {
                s.qmp_greeted = true;
                static const char hello[] = "{\"execute\":\"qmp_capabilities\"}\n";
                if (!send_all_blocking(s.qmp_fd, hello, sizeof hello - 1)) {
                    close(s.qmp_fd);
                    s.qmp_fd = -1;
                    return;
                }
                s.qmp_ready = true;
            }
            if (strstr(text, "\"SHUTDOWN\"")) s.shutdown = true;
            continue;
        }
        if (n == 0 || (errno != EAGAIN && errno != EINTR)) {
            close(s.qmp_fd);
            s.qmp_fd = -1;
        }
        break;
    }
    qmp_flush();
}

// ---- VNC (RFB 3.8, no authentication, raw encoding) ---------------------------------------
static bool in_reserve(size_t extra) {
    if (s.in_len + extra <= s.in_cap) return true;
    size_t cap = s.in_cap ? s.in_cap : 1 << 20;
    while (cap < s.in_len + extra) cap *= 2;
    if (cap > 64u << 20) return false;
    uint8_t *bytes = realloc(s.in, cap);
    if (!bytes) return false;
    s.in = bytes;
    s.in_cap = cap;
    return true;
}

static void in_consume(size_t count) {
    memmove(s.in, s.in + count, s.in_len - count);
    s.in_len -= count;
}

static uint32_t be32(const uint8_t *p) { return (uint32_t)p[0] << 24 | p[1] << 16 | p[2] << 8 | p[3]; }
static uint16_t be16(const uint8_t *p) { return (uint16_t)(p[0] << 8 | p[1]); }

static void vnc_request(bool incremental) {
    uint8_t message[10] = { 3, incremental, 0, 0, 0, 0, (uint8_t)(s.fb_w >> 8), (uint8_t)s.fb_w,
                            (uint8_t)(s.fb_h >> 8), (uint8_t)s.fb_h };
    if (!s.fb_w) { message[6] = CanvasWidth >> 8; message[7] = CanvasWidth & 255;
                   message[8] = CanvasHeight >> 8; message[9] = CanvasHeight & 255; }
    send_all_blocking(s.vnc_fd, message, sizeof message);
}

static void vnc_fail(const char *why) {
    log_line("VNC: %s", why);
    s.state = RfbFailed;
}

static bool fb_resize(int w, int h) {
    if (w <= 0 || h <= 0 || w > 4096 || h > 4096) return false;
    uint8_t *pixels = calloc((size_t)w * h, 4);
    if (!pixels) return false;
    free(s.fb);
    s.fb = pixels;
    s.fb_w = w;
    s.fb_h = h;
    s.dirty = true;
    return true;
}

// Parses as many complete protocol elements as the buffer holds.
static void vnc_parse(void) {
    for (;;) {
        const uint8_t *p = s.in;
        size_t n = s.in_len;
        switch (s.state) {
        case RfbVersion:
            if (n < 12) return;
            if (memcmp(p, "RFB 003.", 8) != 0) return vnc_fail("bad version");
            if (!send_all_blocking(s.vnc_fd, "RFB 003.008\n", 12)) return vnc_fail("send version");
            in_consume(12);
            s.state = RfbSecurityCount;
            break;
        case RfbSecurityCount:
            if (n < 1) return;
            if (p[0] == 0) return vnc_fail("server refused connection");
            s.pending_bytes = p[0];
            in_consume(1);
            s.state = RfbSecurityTypes;
            break;
        case RfbSecurityTypes: {
            if (n < s.pending_bytes) return;
            bool none = memchr(p, 1, s.pending_bytes) != NULL;
            in_consume(s.pending_bytes);
            if (!none) return vnc_fail("authentication required");
            const uint8_t choice = 1;
            if (!send_all_blocking(s.vnc_fd, &choice, 1)) return vnc_fail("send security");
            s.state = RfbSecurityResult;
            break;
        }
        case RfbSecurityResult: {
            if (n < 4) return;
            uint32_t result = be32(p);
            in_consume(4);
            if (result != 0) return vnc_fail("security failed");
            const uint8_t share = 1;
            if (!send_all_blocking(s.vnc_fd, &share, 1)) return vnc_fail("send init");
            s.state = RfbServerInit;
            break;
        }
        case RfbServerInit: {
            if (n < 24) return;
            size_t total = 24 + be32(p + 20);
            if (be32(p + 20) > 4096) return vnc_fail("bad name length");
            if (n < total) return;
            int w = be16(p), h = be16(p + 2);
            in_consume(total);
            if (!fb_resize(w, h)) return vnc_fail("bad size");
            // Pixel format: 32 bpp, depth 24, little endian, R at byte 0, G byte 1, B byte 2.
            const uint8_t format[20] = { 0, 0, 0, 0, 32, 24, 0, 1, 0, 255, 0, 255, 0, 255, 0, 8, 16, 0, 0, 0 };
            // Encodings: Raw, DesktopSize (pseudo).
            const uint8_t encodings[12] = { 2, 0, 0, 2, 0, 0, 0, 0, 0xff, 0xff, 0xff, 0x21 };
            if (!send_all_blocking(s.vnc_fd, format, sizeof format) ||
                !send_all_blocking(s.vnc_fd, encodings, sizeof encodings)) return vnc_fail("send format");
            vnc_request(false);
            s.state = RfbMessage;
            break;
        }
        case RfbMessage:
            if (n < 1) return;
            switch (p[0]) {
            case 0: s.state = RfbUpdateHeader; break;
            case 1: s.state = RfbColourMapHeader; break;
            case 2: in_consume(1); break; // bell
            case 3: s.state = RfbCutHeader; break;
            default: return vnc_fail("unknown server message");
            }
            break;
        case RfbUpdateHeader:
            if (n < 4) return;
            s.rects_left = be16(p + 2);
            in_consume(4);
            if (s.rects_left == 0) { vnc_request(true); s.state = RfbMessage; }
            else s.state = RfbRectHeader;
            break;
        case RfbRectHeader:
            if (n < 12) return;
            s.rect_x = be16(p); s.rect_y = be16(p + 2); s.rect_w = be16(p + 4); s.rect_h = be16(p + 6);
            s.rect_encoding = (int32_t)be32(p + 8);
            in_consume(12);
            if (s.rect_encoding == -223) { // DesktopSize
                if (!fb_resize(s.rect_w, s.rect_h)) return vnc_fail("bad desktop size");
                if (--s.rects_left == 0) { vnc_request(true); s.state = RfbMessage; }
                else s.state = RfbRectHeader;
            } else if (s.rect_encoding == 0) {
                if ((int)s.rect_x + s.rect_w > s.fb_w || (int)s.rect_y + s.rect_h > s.fb_h)
                    return vnc_fail("rectangle outside framebuffer");
                s.pending_bytes = (size_t)s.rect_w * s.rect_h * 4;
                s.state = RfbRectData;
            } else {
                return vnc_fail("unexpected encoding");
            }
            break;
        case RfbRectData: {
            if (!in_reserve(s.pending_bytes)) return vnc_fail("out of memory");
            if (n < s.pending_bytes) return;
            for (int row = 0; row < s.rect_h; ++row) {
                const uint8_t *src = p + (size_t)row * s.rect_w * 4;
                uint8_t *dst = s.fb + ((size_t)(s.rect_y + row) * s.fb_w + s.rect_x) * 4;
                memcpy(dst, src, (size_t)s.rect_w * 4);
            }
            in_consume(s.pending_bytes);
            s.dirty = true;
            if (--s.rects_left == 0) { vnc_request(true); s.state = RfbMessage; }
            else s.state = RfbRectHeader;
            break;
        }
        case RfbColourMapHeader:
            if (n < 6) return;
            s.pending_bytes = (size_t)be16(p + 4) * 6;
            in_consume(6);
            s.state = RfbColourMapData;
            break;
        case RfbColourMapData:
            if (n < s.pending_bytes) return;
            in_consume(s.pending_bytes);
            s.state = RfbMessage;
            break;
        case RfbCutHeader:
            if (n < 8) return;
            s.pending_bytes = be32(p + 4);
            if (s.pending_bytes > (16u << 20)) return vnc_fail("clipboard too large");
            in_consume(8);
            s.state = RfbCutData;
            break;
        case RfbCutData:
            if (!in_reserve(s.pending_bytes)) return vnc_fail("out of memory");
            if (n < s.pending_bytes) return;
            in_consume(s.pending_bytes);
            s.state = RfbMessage;
            break;
        case RfbFailed:
            return;
        }
    }
}

static void vnc_service(void) {
    if (s.vnc_fd < 0) {
        if (s.state == RfbFailed) return;
        s.vnc_fd = connect_unix(s.vnc_path);
        if (s.vnc_fd < 0) return;
        s.state = RfbVersion;
        s.in_len = 0;
    }
    for (int rounds = 0; rounds < 64; ++rounds) {
        if (!in_reserve(256 * 1024)) { vnc_fail("out of memory"); break; }
        ssize_t n = recv(s.vnc_fd, s.in + s.in_len, s.in_cap - s.in_len, 0);
        if (n > 0) {
            s.in_len += (size_t)n;
            vnc_parse();
            if (s.state == RfbFailed) break;
            continue;
        }
        if (n == 0 || (errno != EAGAIN && errno != EINTR)) {
            close(s.vnc_fd);
            s.vnc_fd = -1;
            s.state = RfbVersion;
            s.in_len = 0;
        }
        break;
    }
    if (s.state == RfbFailed && s.vnc_fd >= 0) {
        close(s.vnc_fd);
        s.vnc_fd = -1;
    }
}

// ---- process -----------------------------------------------------------------------------
static void log_tail(void) {
    FILE *file = fopen(s.log_path, "r");
    if (!file) return;
    char line[400];
    char last[4][400] = { "", "", "", "" };
    int count = 0;
    while (fgets(line, sizeof line, file)) {
        line[strcspn(line, "\r\n")] = 0;
        memcpy(last[count++ % 4], line, sizeof line);
    }
    fclose(file);
    for (int i = count > 4 ? count - 4 : 0; i < count; ++i) log_line("qemu: %s", last[i % 4]);
}

static bool child_alive(void) {
    if (s.child <= 0) return false;
    int status;
    pid_t done = waitpid(s.child, &status, WNOHANG);
    if (done == 0) return true;
    if (done == s.child) {
        char summary[64];
        if (WIFSIGNALED(status)) snprintf(summary, sizeof summary, "qemu killed by signal %d", WTERMSIG(status));
        else snprintf(summary, sizeof summary, "qemu exited with status %d", WEXITSTATUS(status));
        log_line("%s", summary);
        FILE *file = fopen(s.log_path, "a");
        if (file) {
            fprintf(file, "%s\n", summary);
            fclose(file);
        }
        log_tail();
        s.child = -1;
    }
    return false;
}

static void close_sockets(void) {
    if (s.vnc_fd >= 0) close(s.vnc_fd);
    if (s.qmp_fd >= 0) close(s.qmp_fd);
    s.vnc_fd = s.qmp_fd = -1;
}

static int start(const char *firmware_dir, int ram_kib) {
    if (s.started) return CM_BUSY;
    struct stat info;
    if (!firmware_dir || stat(firmware_dir, &info) != 0 || !S_ISDIR(info.st_mode)) return CM_ROM_MISSING;
    if (ram_kib % 1024 != 0 || ram_kib / 1024 < MinRamMiB || ram_kib / 1024 > MaxRamMiB) return CM_UNSUPPORTED;

    Dl_info where;
    char library[600];
    if (!dladdr((void *)start, &where) || !where.dli_fname) return CM_INIT_FAILED;
    snprintf(library, sizeof library, "%s", where.dli_fname);
    snprintf(s.binary, sizeof s.binary, "%s/libqemu-system-ppc.so", dirname(library));
    if (access(s.binary, X_OK) != 0) {
        log_line("QEMU executable missing: %s", s.binary);
        return CM_INIT_FAILED;
    }
    char check[700];
    snprintf(check, sizeof check, "%s/openbios-ppc", firmware_dir);
    if (access(check, R_OK) != 0) {
        log_line("QEMU firmware missing: %s", check);
        return CM_ROM_MISSING;
    }
    snprintf(s.dir, sizeof s.dir, "%s", firmware_dir);
    snprintf(s.vnc_path, sizeof s.vnc_path, "%s/vnc.sock", firmware_dir);
    snprintf(s.qmp_path, sizeof s.qmp_path, "%s/qmp.sock", firmware_dir);
    snprintf(s.log_path, sizeof s.log_path, "%s/qemu.log", firmware_dir);
    s.ram_mib = ram_kib / 1024;
    s.started = true;
    s.booted = s.shutdown = s.paused = s.resume_pending = false;
    s.state = RfbVersion;
    return CM_OK;
}

static int boot(void) {
    if (!s.started || s.booted) return CM_INIT_FAILED;
    unlink(s.vnc_path);
    unlink(s.qmp_path);

    char ram[16], geometry[32], vnc[700], qmp[700], firmware[600];
    snprintf(ram, sizeof ram, "%d", s.ram_mib);
    snprintf(geometry, sizeof geometry, "%dx%dx32", CanvasWidth, CanvasHeight);
    snprintf(vnc, sizeof vnc, "unix:%s", s.vnc_path);
    snprintf(qmp, sizeof qmp, "unix:%s,server=on,wait=off", s.qmp_path);
    snprintf(firmware, sizeof firmware, "%s", s.dir);

    /* Optional per-profile TCG settings written by the app: "threads=single|multi", "tb=<MiB>". */
    char accel[96] = "tcg";
    {
        char path[640], line[64], threads[16] = "";
        int tb = 0;
        snprintf(path, sizeof path, "%s/options.conf", s.dir);
        FILE *file = fopen(path, "r");
        if (file) {
            while (fgets(line, sizeof line, file)) {
                if (!strncmp(line, "threads=", 8)) {
                    if (!strncmp(line + 8, "single", 6)) snprintf(threads, sizeof threads, "single");
                    else if (!strncmp(line + 8, "multi", 5)) snprintf(threads, sizeof threads, "multi");
                } else if (!strncmp(line, "tb=", 3)) {
                    tb = atoi(line + 3);
                }
            }
            fclose(file);
        }
        if (threads[0]) snprintf(accel + strlen(accel), sizeof accel - strlen(accel), ",thread=%s", threads);
        if (tb >= 64 && tb <= 4096) snprintf(accel + strlen(accel), sizeof accel - strlen(accel), ",tb-size=%d", tb);
        log_line("accel: %s", accel);
    }

    char *argv[48];
    char drive[Drives][700];
    int argc = 0;
    argv[argc++] = s.binary;
    argv[argc++] = "-L"; argv[argc++] = firmware;
    argv[argc++] = "-M"; argv[argc++] = "mac99,via=pmu";
    argv[argc++] = "-accel"; argv[argc++] = accel;
    argv[argc++] = "-cpu"; argv[argc++] = "g4";
    argv[argc++] = "-m"; argv[argc++] = ram;
    argv[argc++] = "-g"; argv[argc++] = geometry;
    argv[argc++] = "-display"; argv[argc++] = "none";
    argv[argc++] = "-vnc"; argv[argc++] = vnc;
    argv[argc++] = "-qmp"; argv[argc++] = qmp;
    argv[argc++] = "-nic"; argv[argc++] = "none";
    bool has_cd = false;
    for (int i = 0; i < Drives; ++i) {
        if (!s.disk[i]) continue;
        const char *dot = strrchr(s.disk[i], '.');
        bool cd = dot && (!strcasecmp(dot, ".iso") || !strcasecmp(dot, ".toast"));
        has_cd |= cd;
        snprintf(drive[i], sizeof drive[i], "file=%s,format=raw,if=ide,index=%d,media=%s",
                 s.disk[i], i, cd ? "cdrom" : "disk");
        argv[argc++] = "-drive"; argv[argc++] = drive[i];
    }
    argv[argc++] = "-boot"; argv[argc++] = has_cd ? "d" : "c";
    argv[argc] = NULL;

    int log = open(s.log_path, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    pid_t pid = fork();
    if (pid < 0) {
        if (log >= 0) close(log);
        return CM_INIT_FAILED;
    }
    if (pid == 0) {
        prctl(PR_SET_PDEATHSIG, SIGKILL);
        int null = open("/dev/null", O_RDONLY);
        if (null >= 0) dup2(null, 0);
        if (log >= 0) { dup2(log, 1); dup2(log, 2); }
        execv(s.binary, argv);
        dprintf(2, "exec failed: %s (%s)\n", strerror(errno), s.binary);
        _exit(127);
    }
    if (log >= 0) close(log);
    s.child = pid;
    s.booted = true;
    s.spawned_ns = cm_monotonic_ns();
    s.state = RfbVersion;
    s.in_len = 0;
    return CM_OK;
}

static void stop(void) {
    if (s.qmp_fd >= 0 && s.qmp_ready) {
        static const char quit[] = "{\"execute\":\"quit\"}\n";
        send_all_blocking(s.qmp_fd, quit, sizeof quit - 1);
    }
    close_sockets();
    if (s.child > 0) {
        for (int i = 0; i < 40 && child_alive(); ++i) usleep(50000);
        if (s.child > 0) {
            kill(s.child, SIGKILL);
            waitpid(s.child, NULL, 0);
        }
    }
    if (s.vnc_path[0]) unlink(s.vnc_path);
    if (s.qmp_path[0]) unlink(s.qmp_path);
    for (int i = 0; i < Drives; ++i) { free(s.disk[i]); s.disk[i] = NULL; }
    free(s.in);
    free(s.fb);
    s.in = s.fb = NULL;
    s.in_len = s.in_cap = 0;
    s.fb_w = s.fb_h = 0;
    s.child = -1;
    s.started = s.booted = false;
    s.qmp_ready = s.qmp_greeted = false;
    s.out_len = 0;
    s.dirty = false;
    memset(s.keys, 0, sizeof s.keys);
    s.button_down = s.cursor_known = false;
}

static bool tick(int64_t deadline) {
    (void)deadline;
    if (!s.booted) return true;
    if (!child_alive()) return false;
    if (s.shutdown) return false;
    if (s.resume_pending) {
        s.resume_pending = false;
        qmp_queue("{\"execute\":\"cont\"}");
    }
    qmp_service();
    vnc_service();
    if (s.state == RfbFailed) return false;
    if (s.vnc_fd < 0 && cm_monotonic_ns() - s.spawned_ns > (int64_t)ConnectTimeoutMs * 1000000LL) {
        log_line("QEMU did not open its VNC socket in time");
        log_tail();
        return false;
    }
    return true;
}

static void pause_guest(void) {
    if (!s.booted || s.paused) return;
    s.paused = true;
    qmp_queue("{\"execute\":\"stop\"}");
    s.resume_pending = false;
}

// The bridge has no resume hook: the first tick after a pause continues the guest.
static bool tick_wrapper(int64_t deadline) {
    if (s.paused) {
        s.paused = false;
        s.resume_pending = true;
    }
    return tick(deadline);
}

static int insert(const char *path, int slot) {
    if (s.booted) return CM_DISK_SHUTDOWN_REQUIRED;
    if (!path || access(path, R_OK) != 0) return CM_DISK_INVALID;
    for (int i = 0; i < Drives; ++i)
        if (s.disk[i] && strcmp(s.disk[i], path) == 0) return CM_DISK_IN_USE;
    if (slot < 0) {
        for (slot = 0; slot < Drives && s.disk[slot]; ++slot) {}
        if (slot >= Drives) return CM_DISK_FULL;
    } else if (slot >= Drives) {
        return CM_DISK_FULL;
    } else if (s.disk[slot]) {
        return CM_DISK_FULL;
    }
    s.disk[slot] = strdup(path);
    return s.disk[slot] ? slot : CM_DISK_INVALID;
}

static const char *disk_path(int slot) { return slot >= 0 && slot < Drives ? s.disk[slot] : NULL; }

static void mouse(int x, int y, bool relative, int button) {
    if (!s.booted) return;
    bool button_only = relative && x == 0 && y == 0;
    if (!button_only) {
        if (relative) {
            qmp_move(x, y);
        } else {
            if (s.cursor_known) qmp_move(x - s.cursor_x, y - s.cursor_y);
            s.cursor_x = x;
            s.cursor_y = y;
            s.cursor_known = true;
        }
    }
    if (button >= 0 && s.button_down != (button != 0)) {
        s.button_down = button != 0;
        qmp_button(s.button_down);
    }
}

static void key(int code, bool down) {
    if (!s.booted || code < 0 || code > 255) return;
    const char *name = qcode_for(code);
    if (!name || s.keys[code] == down) return;
    s.keys[code] = down;
    qmp_key(name, down);
}

static bool type_key(int code, bool shifted) {
    if (!s.booted || code < 0 || code > 255 || code == 0x38 || s.keys[code] || !qcode_for(code)) return false;
    if (sizeof s.out - s.out_len < 2048) return false;
    const bool shift_held = s.keys[0x38];
    key(0x38, shifted);
    key(code, true);
    key(code, false);
    key(0x38, shift_held);
    return true;
}

static void release_input(void) {
    if (!s.booted) return;
    for (int code = 0; code < 256; ++code) key(code, false);
    if (s.button_down) mouse(0, 0, true, 0);
}

static bool frame_pending(void) { return s.dirty; }

static bool frame(uint8_t *pixels, bool force) {
    if (!force && !s.dirty) return false;
    s.dirty = false;
    const size_t row = (size_t)CanvasWidth * 4;
    for (int y = 0; y < CanvasHeight; ++y) {
        uint8_t *dst = pixels + y * row;
        int copy = s.fb && y < s.fb_h ? (s.fb_w < CanvasWidth ? s.fb_w : CanvasWidth) : 0;
        if (copy) memcpy(dst, s.fb + (size_t)y * s.fb_w * 4, (size_t)copy * 4);
        if (copy < CanvasWidth) memset(dst + (size_t)copy * 4, 0, (size_t)(CanvasWidth - copy) * 4);
    }
    for (size_t i = 3; i < row * CanvasHeight; i += 4) pixels[i] = 255;
    return true;
}

static size_t audio(int16_t *samples, size_t limit) { (void)samples; (void)limit; return 0; }
static bool read_ram(size_t offset, uint8_t *buffer, size_t length) { (void)offset; (void)buffer; (void)length; return false; }
static int patch_ram(size_t o, const uint8_t *b, const uint8_t *a, size_t l) { (void)o; (void)b; (void)a; (void)l; return CM_RAM_UNAVAILABLE; }
static bool eject(int slot) { (void)slot; return false; }
static void speed(int value) { (void)value; }
static void sound(bool enabled) { (void)enabled; }
static int warning(void) { return 0; }

static const ClassicMacCore core = {
    .start = start,
    .boot = boot,
    .stop = stop,
    .tick = tick_wrapper,
    .pause = pause_guest,
    .insert = insert,
    .eject = eject,
    .disk_path = disk_path,
    .mouse = mouse,
    .key = key,
    .type_key = type_key,
    .release_input = release_input,
    .speed = speed,
    .sound = sound,
    .width = CanvasWidth,
    .height = CanvasHeight,
    .pixel_bytes = 4,
    .audio_rate = 0,
    .frame_pending = frame_pending,
    .frame = frame,
    .audio = audio,
    .warning = warning,
    .read_ram = read_ram,
    .patch_ram = patch_ram,
    .save = NULL,
    .restore = NULL,
};

__attribute__((visibility("default"))) const ClassicMacCore *ClassicMacGetCore(void) { return &core; }
