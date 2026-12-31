#define _GNU_SOURCE
#include "pad.h"
#include <assert.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/uinput.h>
#include <poll.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

static const struct pad_state *out;

static int is_socket(int fd) {
    struct stat st;
    return fstat(fd, &st) == 0 && S_ISSOCK(st.st_mode);
}

static void passthrough(void) {
    int fds[2], count = 0;
    char buf[8] = {0};
    assert(pipe(fds) == 0);
    assert(write(fds[1], "test", 4) == 4);
    assert(ioctl(fds[0], FIONREAD, &count) == 0 && count == 4);
    assert(read(fds[0], buf, sizeof(buf)) == 4 && !strcmp(buf, "test"));
    assert(close(fds[0]) == 0 && close(fds[1]) == 0);
    assert(access("steam-pad-out", R_OK) == 0);
    assert(open("missing", O_RDONLY) < 0 && errno == ENOENT);
}

static void submit(int fd, int type, int code, int value) {
    struct input_event e = {.type = type, .code = code, .value = value};
    assert(write(fd, &e, sizeof(e)) == sizeof(e));
}

static void check_idle(void) {
    assert(out->magic == PAD_MAGIC && out->seq == out->end && !(out->seq & 1));
    assert(!out->buttons && !out->active && !out->lx && !out->ly &&
           !out->rx && !out->ry && !out->lt && !out->rt);
}

static void check_legacy(void) {
    // O_PATH is harmless even if the host happens to have a real /dev/uinput.
    // Do not issue a single ioctl or write until the virtual socket is confirmed.
    int fd = open64("/dev/uinput", O_PATH | O_NOFOLLOW);
    assert(fd >= 0 && is_socket(fd));
    struct pollfd pfd = {.fd = fd, .events = POLLIN};
    assert(poll(&pfd, 1, 0) == 0);
    struct input_event rumble;
    assert(read(fd, &rumble, sizeof(rumble)) < 0 && errno == EAGAIN);
    assert(open("/dev/input/uinput", O_PATH) < 0 && errno == EBUSY);
    assert(ioctl(fd, UI_SET_EVBIT, EV_ABS) == 0);
    assert(ioctl(fd, UI_SET_ABSBIT, ABS_X) == 0);
    assert(ioctl(fd, UI_SET_KEYBIT, BTN_A) == 0);
    assert(ioctl(fd, UI_SET_FFBIT, FF_RUMBLE) == 0);
    assert(ioctl(fd, FIONREAD, &fd) < 0 && errno == ENOTTY);
    struct uinput_user_dev pad = {.name = "Microsoft X-Box 360 pad 0"};
    pad.absmin[ABS_X] = -32768;
    pad.absmax[ABS_X] = 32767;
    pad.absmax[ABS_Z] = 1023;
    assert(write(fd, &pad, sizeof(pad)) == sizeof(pad));
    assert(ioctl(fd, UI_DEV_CREATE) == 0 && out->active == PAD_WAITING);
    assert(ioctl(fd, UI_DEV_CREATE) < 0 && errno == EBUSY);
    // The client can prepare an XInput slot while the active layout is empty.
    submit(fd, EV_ABS, ABS_X, 0);
    submit(fd, EV_KEY, BTN_A, 0);
    submit(fd, EV_SYN, SYN_REPORT, 0);
    assert(out->active == PAD_WAITING && !out->buttons);
    uint32_t first = out->seq;
    passthrough();
    submit(fd, EV_ABS, ABS_X, -32768);
    submit(fd, EV_ABS, ABS_Y, 15555);
    submit(fd, EV_ABS, ABS_RX, -300);
    submit(fd, EV_ABS, ABS_RY, 40000);
    submit(fd, EV_ABS, ABS_Z, 512);
    submit(fd, EV_ABS, ABS_RZ, 42);
    submit(fd, EV_ABS, ABS_HAT0X, -1);
    submit(fd, EV_ABS, ABS_HAT0Y, 1);
    submit(fd, EV_KEY, BTN_MODE, 1);
    submit(fd, EV_KEY, BTN_X, 1);
    submit(fd, EV_KEY, BTN_TL, 1);
    assert(out->seq == first && out->lx == 0 && out->buttons == 0);
    submit(fd, EV_SYN, SYN_REPORT, 0);
    assert(out->seq == first + 2 && out->seq == out->end && out->active == PAD_MAPPED);
    assert(out->lx == -32767 && out->ly == 15555 && out->rx == -300 && out->ry == 32767);
    assert(out->lt == 128 && out->rt == 42 && out->buttons == 0x4506);

    const struct input_event packet[] = {
        {.type = EV_ABS, .code = ABS_HAT0X, .value = 1},
        {.type = EV_ABS, .code = ABS_HAT0Y, .value = 0},
        {.type = EV_KEY, .code = BTN_X, .value = 0},
        {.type = EV_KEY, .code = BTN_Y, .value = 1},
        {.type = EV_KEY, .code = BTN_A, .value = 1},
        {.type = EV_SYN, .code = SYN_REPORT},
    };
    assert(write(fd, packet, sizeof(packet) - 1) < 0 && errno == EINVAL);
    assert(out->seq == first + 2);
    assert(write(fd, packet, sizeof(packet)) == sizeof(packet));
    assert(out->seq == first + 4 && out->buttons == 0x9508);
    assert(ioctl(fd, UI_DEV_DESTROY) == 0);
    check_idle();
    assert(close(fd) == 0);
}

static void check_modern(void) {
    int fd = open("/dev/input/uinput", O_PATH);
    assert(fd >= 0 && is_socket(fd));
    unsigned int version;
    assert(ioctl(fd, UI_GET_VERSION, &version) == 0 && version == UINPUT_VERSION);
    struct uinput_setup setup = {.name = "Test Xbox pad"};
    struct uinput_abs_setup axis = {.code = ABS_RZ, .absinfo = {.minimum = -10, .maximum = 90}};
    assert(ioctl(fd, UI_DEV_SETUP, &setup) == 0);
    assert(ioctl(fd, UI_ABS_SETUP, &axis) == 0);
    assert(ioctl(fd, UI_DEV_CREATE) == 0);
    submit(fd, EV_ABS, ABS_RZ, 40);
    submit(fd, EV_KEY, BTN_START, 1);
    submit(fd, EV_SYN, SYN_REPORT, 0);
    assert(out->active == PAD_MAPPED && out->rt == 128 && out->buttons == 0x10);
    submit(fd, EV_ABS, ABS_RZ, -10);
    submit(fd, EV_KEY, BTN_START, 0);
    submit(fd, EV_SYN, SYN_REPORT, 0);
    assert(out->active == PAD_MAPPED && !out->rt && !out->buttons);
    assert(close(fd) == 0);
    check_idle();

    fd = open("/dev/uinput", O_PATH);
    assert(fd >= 0 && is_socket(fd) && ioctl(fd, UI_DEV_CREATE) == 0);
    int fds[2];
    assert(pipe(fds) == 0 && dup2(fds[1], fd) == fd);
    assert(write(fd, "x", 1) == 1);
    char x;
    assert(read(fds[0], &x, 1) == 1 && x == 'x');
    assert(close(fds[0]) == 0 && close(fds[1]) == 0 && close(fd) == 0);
    check_idle();
}

int main(int argc, char **argv) {
    if (argc == 2 && !strcmp(argv[1], "passive")) {
        int fd = open("/dev/uinput", O_PATH | O_NOFOLLOW);
        assert(fd < 0 || (!is_socket(fd) && close(fd) == 0));
        puts("PASS inactive uinput passthrough");
        return 0;
    }
    assert(access("/dev/input/uinput", R_OK | W_OK) == 0);
    assert(open("/dev/uinput", O_PATH) < 0 && errno == ENODEV);
    umask(0);
    int file = open("steam-pad-out", O_RDWR | O_CREAT | O_EXCL, 0600);
    struct stat st;
    assert(file >= 0 && !fstat(file, &st) && (st.st_mode & 0777) == 0600);
    assert(open("/dev/uinput", O_PATH) < 0 && errno == ENODEV);
    assert(ftruncate(file, sizeof(*out)) == 0);
    out = mmap(NULL, sizeof(*out), PROT_READ, MAP_SHARED, file, 0);
    assert(out != MAP_FAILED && close(file) == 0);
    check_legacy();
    check_modern();
    assert(munmap((void *)out, sizeof(*out)) == 0);
    puts("PASS Steam uinput setup, mapped frames, axis ranges, release and descriptor reuse");
}
