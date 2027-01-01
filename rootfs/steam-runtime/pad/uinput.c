/* Steam's Linux virtual Xbox output, confined to one private game window.
 * The rumble thread can poll this descriptor, but we never synthesize FF
 * requests. The Android controller is not exposed as a second device. */
#define _GNU_SOURCE
#include "pad.h"
#include <errno.h>
#include <fcntl.h>
#include <linux/uinput.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

static pid_t steam_pid;
static _Atomic int device = -1;
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static ino_t socket_id;
static struct pad_state *output, frame;
static int minimum[ABS_CNT], maximum[ABS_CNT];

__attribute__((constructor)) static void steam_client(void) {
    const char *mode = getenv("OMDROID_STEAM_PAD");
    if (mode && !strcmp(mode, "steam") && program_invocation_short_name &&
        !strcmp(program_invocation_short_name, "steam"))
        steam_pid = getpid();
}

static int is_uinput(const char *path) {
    return steam_pid && path && (!strcmp(path, "/dev/uinput") ||
        !strcmp(path, "/dev/input/uinput")) && steam_pid == getpid();
}

static int reject(int error) {
    errno = error;
    return -1;
}

static void clear_device(void) {
    if (frame.active) {
        frame = (struct pad_state){0};
        pad_publish(output, &frame);
    }
    memset(minimum, 0, sizeof(minimum));
    memset(maximum, 0, sizeof(maximum));
}

/* A dup2 over our handle or an unobserved close must not redirect later
 * writes on an unrelated file. Only the candidate needs this check. */
static int owns_device(int fd) {
    if (fd != device)
        return 0;
    struct stat st;
    if (!fstat(fd, &st) && S_ISSOCK(st.st_mode) && st.st_ino == socket_id)
        return 1;
    clear_device();
    device = -1;
    return 0;
}

static int acquire(int fd) {
    if (fd < 0 || fd != device || steam_pid != getpid())
        return 0;
    pthread_mutex_lock(&lock);
    if (owns_device(fd))
        return 1;
    pthread_mutex_unlock(&lock);
    return 0;
}

static int open_device(void) {
    if (device >= 0 && owns_device(device))
        return reject(EBUSY);
    if (!output)
        output = pad_map("steam-pad-out", 1);
    if (!output)
        return reject(ENODEV);
    /* Unbound datagram socket: idle on POLLIN, nonblocking read gives
     * EAGAIN. No kernel input devices, paths or listening peers involved. */
    int fd = socket(AF_UNIX, SOCK_DGRAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    if (fd < 0)
        return -1;
    struct stat st;
    if (fstat(fd, &st)) {
        close(fd);
        return -1;
    }
    socket_id = st.st_ino;
    device = fd;
    return fd;
}

int access(const char *path, int mode) {
    if (is_uinput(path))
        return (mode & ~(R_OK | W_OK)) ? reject(EACCES) : 0;
    return faccessat(AT_FDCWD, path, mode, 0);
}

int open(const char *path, int flags, ...) {
    if (is_uinput(path)) {
        pthread_mutex_lock(&lock);
        int fd = open_device();
        pthread_mutex_unlock(&lock);
        return fd;
    }
    mode_t mode = 0;
    if ((flags & O_CREAT) || (flags & O_TMPFILE) == O_TMPFILE) {
        va_list args;
        va_start(args, flags);
        mode = va_arg(args, mode_t);
        va_end(args);
    }
    return openat(AT_FDCWD, path, flags, mode);
}

// The ARM64 guest and x86-64 test host use 64-bit off_t throughout.
extern __typeof__(open) open64 __attribute__((alias("open")));
extern int __close(int);
extern ssize_t __write(int, const void *, size_t);

int close(int fd) {
    if (acquire(fd)) {
        clear_device();
        device = -1;
        pthread_mutex_unlock(&lock);
    }
    return __close(fd);
}

static int configure(unsigned long request, uintptr_t arg) {
    switch (request) {
    case UI_DEV_CREATE:
        if (frame.active)
            return reject(EBUSY);
        // Steam warms layouts even when the active binding is empty. A
        // reservation alone must not silence the direct controller forever.
        frame = (struct pad_state){ .active = PAD_WAITING };
        pad_publish(output, &frame);
        return 0;
    case UI_DEV_DESTROY:
        clear_device();
        return 0;
    case UI_GET_VERSION:
        if (!arg)
            return reject(EFAULT);
        *(unsigned int *)arg = UINPUT_VERSION;
        return 0;
    case UI_ABS_SETUP: {
        const struct uinput_abs_setup *axis = (const void *)arg;
        if (!axis || axis->code >= ABS_CNT || frame.active)
            return reject(EINVAL);
        minimum[axis->code] = axis->absinfo.minimum;
        maximum[axis->code] = axis->absinfo.maximum;
        return 0;
    }
    case UI_DEV_SETUP:
    case UI_SET_EVBIT:
    case UI_SET_KEYBIT:
    case UI_SET_ABSBIT:
    case UI_SET_FFBIT:
    case UI_SET_PHYS:
    case UI_SET_PROPBIT:
        return frame.active ? reject(EBUSY) : 0;
    default:
        return reject(ENOTTY);
    }
}

// Forward the third ABI register intact, including int, pointer and no-arg calls.
int pad_ioctl(int, unsigned long, uintptr_t) __asm__("ioctl");
int pad_ioctl(int fd, unsigned long request, uintptr_t arg) {
    if (!acquire(fd))
        return syscall(SYS_ioctl, fd, request, arg);
    int result = configure(request, arg);
    pthread_mutex_unlock(&lock);
    return result;
}

static void key(unsigned mask, int down) {
    if (down)
        frame.buttons |= mask;
    else
        frame.buttons &= ~mask;
}

static void button(unsigned code, int value) {
    static const uint16_t bits[] = {
        [BTN_DPAD_UP] = 1, [BTN_DPAD_DOWN] = 2, [BTN_DPAD_LEFT] = 4, [BTN_DPAD_RIGHT] = 8,
        [BTN_START] = 0x10, [BTN_SELECT] = 0x20, [BTN_THUMBL] = 0x40, [BTN_THUMBR] = 0x80,
        [BTN_TL] = 0x100, [BTN_TR] = 0x200, [BTN_MODE] = 0x400,
        [BTN_A] = 0x1000, [BTN_B] = 0x2000, [BTN_X] = 0x4000, [BTN_Y] = 0x8000,
    };
    if (code < sizeof(bits) / sizeof(*bits))
        key(bits[code], value);
}

static int scale(unsigned code, int value, int low, int high) {
    int64_t lo = minimum[code], hi = maximum[code];
    if (lo >= hi) {
        lo = low;
        hi = high;
    }
    if (value <= lo)
        return low;
    if (value >= hi)
        return high;
    return low + ((value - lo) * (high - low) + (hi - lo) / 2) / (hi - lo);
}

static void axis(unsigned code, int value) {
    switch (code) {
    case ABS_X: frame.lx = scale(code, value, -32767, 32767); break;
    case ABS_Y: frame.ly = scale(code, value, -32767, 32767); break;
    case ABS_RX: frame.rx = scale(code, value, -32767, 32767); break;
    case ABS_RY: frame.ry = scale(code, value, -32767, 32767); break;
    case ABS_Z: frame.lt = scale(code, value, 0, 255); break;
    case ABS_RZ: frame.rt = scale(code, value, 0, 255); break;
    case ABS_HAT0X: key(4, value < 0); key(8, value > 0); break;
    case ABS_HAT0Y: key(1, value < 0); key(2, value > 0); break;
    }
}

static ssize_t submit(const void *data, size_t bytes) {
    if (!bytes)
        return 0;
    if (!data)
        return reject(EFAULT);
    if (!frame.active) {
        if (bytes != sizeof(struct uinput_user_dev))
            return reject(EINVAL);
        struct uinput_user_dev desc;
        memcpy(&desc, data, sizeof(desc));
        memcpy(minimum, desc.absmin, sizeof(minimum));
        memcpy(maximum, desc.absmax, sizeof(maximum));
        return bytes;
    }
    if (bytes % sizeof(struct input_event))
        return reject(EINVAL);
    for (size_t i = 0; i < bytes; i += sizeof(struct input_event)) {
        struct input_event event;
        memcpy(&event, (const char *)data + i, sizeof(event));
        if (event.type == EV_ABS)
            axis(event.code, event.value);
        else if (event.type == EV_KEY)
            button(event.code, event.value);
        else if (event.type == EV_SYN && event.code == SYN_REPORT) {
            // One pending sequence per device. Once mapped, keep ownership
            // through releases and deliberately neutral bindings.
            if (frame.active == PAD_WAITING && !pad_engaged(&frame)) continue;
            frame.active = PAD_MAPPED;
            pad_publish(output, &frame);
        }
    }
    return bytes;
}

ssize_t write(int fd, const void *data, size_t bytes) {
    if (!acquire(fd))
        return __write(fd, data, bytes);
    ssize_t result = submit(data, bytes);
    pthread_mutex_unlock(&lock);
    return result;
}
