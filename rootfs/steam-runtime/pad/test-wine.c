// Exercise the dynamic SDL2 registration and the same callbacks Winebus polls.
#define _GNU_SOURCE
#include <SDL2/SDL.h>
#include <assert.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>
#include "pad.h"
#ifdef HAVE_SECCOMP
#include <errno.h>
#include <linux/netlink.h>
#include <seccomp.h>
#include <sys/socket.h>

// Restrict only this test process. A joystick can work even when the haptic
// subsystem cannot start its udev monitor.
static void deny_uevent_socket(void) {
    scmp_filter_ctx filter = seccomp_init(SCMP_ACT_ALLOW);
    assert(filter);
    assert(seccomp_rule_add(filter, SCMP_ACT_ERRNO(EACCES), SCMP_SYS(socket), 2,
        SCMP_A0(SCMP_CMP_EQ, AF_NETLINK), SCMP_A2(SCMP_CMP_EQ, NETLINK_KOBJECT_UEVENT)) == 0);
    assert(seccomp_load(filter) == 0);
    seccomp_release(filter);
    assert(socket(AF_NETLINK, SOCK_RAW, NETLINK_KOBJECT_UEVENT) == -1 && errno == EACCES);
}
#endif

static struct pad_state *fixture(const char *name) {
    int fd = open(name, O_RDWR | O_CREAT | O_EXCL, 0600);
    assert(fd >= 0 && ftruncate(fd, sizeof(struct pad_state)) == 0);
    struct pad_state *state = mmap(NULL, sizeof(*state), PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    assert(state != MAP_FAILED);
    close(fd);
    pad_publish(state, &(struct pad_state){0});
    return state;
}

// Winebus resolves SDL functions on the returned handle, without linking SDL.
#define LOAD(name) typeof(name) *name = dlsym(lib, #name); assert(name)

static int virtual_pad(void *lib) {
    LOAD(SDL_NumJoysticks);
    LOAD(SDL_JoystickIsVirtual);
    int id = -1;
    for (int i = 0; i < SDL_NumJoysticks(); i++) {
        if (!SDL_JoystickIsVirtual(i)) continue;
        assert(id == -1);
        id = i;
    }
    return id;
}

int main(int argc, char **argv) {
    assert(argc == 2);
#ifdef HAVE_SECCOMP
    if (!strcmp(argv[1], "restricted")) deny_uevent_socket();
#endif
    struct pad_state *raw = fixture("steam-pad"), *out = fixture("steam-pad-out");
    if (!strcmp(argv[1], "missing-input")) assert(unlink("steam-pad") == 0);
    if (!strcmp(argv[1], "missing-output")) assert(unlink("steam-pad-out") == 0);
    const int global = !strcmp(argv[1], "global");
    const int managed = !global && strcmp(argv[1], "other") && strcmp(argv[1], "disabled");
    const char *soname = "libSDL2-2.0.so.0";
    assert(!dlopen(soname, RTLD_NOW | RTLD_NOLOAD));
    void *lib = dlopen(soname, RTLD_NOW | (global ? RTLD_GLOBAL : RTLD_LOCAL));
    assert(lib && access("steam-pad-wine", F_OK) < 0);
    LOAD(SDL_Init);
    LOAD(SDL_WasInit);
    LOAD(SDL_Quit);
    LOAD(SDL_WaitEventTimeout);
    void *original = dlopen(soname, RTLD_NOW | RTLD_NOLOAD);
    assert(original);
    assert((dlsym(original, "SDL_Init") != SDL_Init) == managed);
    assert((dlsym(original, "SDL_WaitEventTimeout") != SDL_WaitEventTimeout) == managed);
    assert(dlsym(original, "SDL_WasInit") == SDL_WasInit);
    assert(dlsym(RTLD_DEFAULT, "SDL_Init") == (global ? SDL_Init : NULL));
    assert(dlsym(RTLD_DEFAULT, "SDL_WaitEventTimeout") == (global ? SDL_WaitEventTimeout : NULL));
    assert(dlclose(original) == 0);

    const Uint32 flags = SDL_INIT_GAMECONTROLLER | (managed ? SDL_INIT_HAPTIC : 0);
    assert(SDL_Init(flags) == 0);
    assert(SDL_WasInit(SDL_INIT_GAMECONTROLLER | SDL_INIT_HAPTIC) == SDL_INIT_GAMECONTROLLER);
    if (!managed || !strncmp(argv[1], "missing-", 8)) {
        assert(virtual_pad(lib) == -1);
        assert(access("steam-pad-wine", F_OK) < 0);
        SDL_Quit();
        assert(dlclose(lib) == 0);
        return 0;
    }

    assert(access("steam-pad-wine", F_OK) == 0);
    int id = virtual_pad(lib);
    void *again = dlopen(soname, RTLD_NOW);
    assert(again && dlsym(again, "SDL_Init") == SDL_Init);
    assert(SDL_Init(flags) == 0);
    assert(!SDL_WasInit(SDL_INIT_HAPTIC) && virtual_pad(lib) == id);
    assert(dlclose(again) == 0);
    // Winebus discovers the device through its event loop.
    SDL_Event event;
    int found = 0;
    for (int i = 0; i < 256 && SDL_WaitEventTimeout(&event, 10); i++) {
        if (event.type == SDL_JOYDEVICEADDED && event.jdevice.which == id) {
            found = 1;
            break;
        }
    }
    assert(found);
    LOAD(SDL_IsGameController);
    LOAD(SDL_GameControllerOpen);
    LOAD(SDL_GameControllerGetVendor);
    LOAD(SDL_GameControllerGetProduct);
    LOAD(SDL_GameControllerGetButton);
    LOAD(SDL_GameControllerGetAxis);
    LOAD(SDL_GameControllerClose);
    LOAD(SDL_PumpEvents);
    LOAD(SDL_PushEvent);
    LOAD(SDL_Delay);
    assert(id >= 0 && SDL_IsGameController(id));
    SDL_GameController *pad = SDL_GameControllerOpen(id);
    assert(pad);
    assert(SDL_GameControllerGetVendor(pad) == 0x045e && SDL_GameControllerGetProduct(pad) == 0x028e);
    // Steam creates a controller for a warmed layout but sends no gamepad output.
    pad_publish(out, &(struct pad_state){ .active = PAD_WAITING });
    pad_publish(raw, &(struct pad_state){ .buttons = 0x1000 });
    SDL_PumpEvents();
    assert(!SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_A));
    assert(access("steam-pad-direct", F_OK) < 0);
    assert(access("steam-pad-mapped", F_OK) < 0);
    SDL_Delay(120);
    SDL_PumpEvents();
    assert(SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_A));
    assert(access("steam-pad-direct", F_OK) == 0);
    pad_publish(raw, &(struct pad_state){0});
    SDL_PumpEvents();
    assert(!SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_A));
    // A new device can map the first press before the fallback opens.
    pad_publish(out, &(struct pad_state){ .active = PAD_WAITING });
    pad_publish(raw, &(struct pad_state){ .buttons = 0x1000 });
    SDL_PumpEvents();
    assert(!SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_A));
    pad_publish(out, &(struct pad_state){ .active = PAD_MAPPED, .buttons = 0x8000 });
    SDL_PumpEvents();
    assert(access("steam-pad-mapped", F_OK) == 0);
    assert(!SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_A));
    assert(SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_Y));
    pad_publish(raw, &(struct pad_state){0});
    pad_publish(out, &(struct pad_state){0});
    SDL_PumpEvents();
    static const uint16_t bits[] = PAD_SDL_BUTTONS;
    for (int i = 0; i <= SDL_CONTROLLER_BUTTON_DPAD_RIGHT; i++) {
        pad_publish(raw, &(struct pad_state){ .buttons = bits[i] });
        SDL_PumpEvents();
        for (int j = 0; j <= SDL_CONTROLLER_BUTTON_DPAD_RIGHT; j++)
            assert(SDL_GameControllerGetButton(pad, j) == (i == j));
    }
    pad_publish(raw, &(struct pad_state){ .buttons = 0x1048, .lx = -12345, .ry = 21456, .lt = 128 });
    SDL_PumpEvents();
    assert(SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_A));
    assert(SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_LEFTSTICK));
    assert(SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_DPAD_RIGHT));
    assert(SDL_GameControllerGetAxis(pad, SDL_CONTROLLER_AXIS_LEFTX) == -12345);
    assert(SDL_GameControllerGetAxis(pad, SDL_CONTROLLER_AXIS_RIGHTY) == 21456);
    int trigger = SDL_GameControllerGetAxis(pad, SDL_CONTROLLER_AXIS_TRIGGERLEFT);
    assert(trigger >= 16447 && trigger <= 16449);

    pad_publish(out, &(struct pad_state){ .active = PAD_MAPPED, .buttons = 0x8202, .ly = 7654, .rx = -20000, .rt = 255 });
    SDL_PumpEvents();
    assert(!SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_A));
    assert(SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_Y));
    assert(SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_DPAD_DOWN));
    assert(SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_RIGHTSHOULDER));
    assert(SDL_GameControllerGetAxis(pad, SDL_CONTROLLER_AXIS_LEFTY) == 7654);
    assert(SDL_GameControllerGetAxis(pad, SDL_CONTROLLER_AXIS_RIGHTX) == -20000);
    assert(SDL_GameControllerGetAxis(pad, SDL_CONTROLLER_AXIS_TRIGGERLEFT) == 0);
    assert(SDL_GameControllerGetAxis(pad, SDL_CONTROLLER_AXIS_TRIGGERRIGHT) == 32767);

    // No second device or duplicate button when Android changes during Steam Input.
    pad_publish(raw, &(struct pad_state){ .buttons = 0x4000 });
    SDL_PumpEvents();
    assert(!SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_X));
    assert(SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_Y));
    // An intentional neutral release from an established mapping stays authoritative.
    pad_publish(out, &(struct pad_state){ .active = PAD_MAPPED });
    SDL_PumpEvents();
    assert(!SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_X));
    assert(!SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_Y));
    pad_publish(out, &(struct pad_state){ .active = PAD_MAPPED, .buttons = 0x8000 });
    SDL_PumpEvents();
    out->seq |= 1;
    out->buttons = 0;
    SDL_PumpEvents();
    assert(SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_Y));
    pad_publish(raw, &(struct pad_state){0});
    pad_publish(out, &(struct pad_state){0});
    SDL_PumpEvents();
    for (int i = 0; i <= SDL_CONTROLLER_BUTTON_DPAD_RIGHT; i++)
        assert(!SDL_GameControllerGetButton(pad, i));
    for (int i = 0; i < SDL_CONTROLLER_AXIS_MAX; i++)
        assert(!SDL_GameControllerGetAxis(pad, i));

    // Verify SDL_WaitEventTimeout drains cleanly while idle, wakes on pad input,
    // triggers the 60 ms PAD_WAITING fallback, and delivers pushed SDL_QUIT events.
    while (SDL_WaitEventTimeout(&event, 0)) {}
    assert(SDL_WaitEventTimeout(&event, 10) == 0);
    pad_publish(raw, &(struct pad_state){ .buttons = 0x1000 });
    int saw_btn_down = 0;
    for (int i = 0; i < 64 && SDL_WaitEventTimeout(&event, 20); i++) {
        if (event.type == SDL_JOYBUTTONDOWN && event.jbutton.button == SDL_CONTROLLER_BUTTON_A) {
            saw_btn_down = 1;
            break;
        }
    }
    assert(saw_btn_down);
    pad_publish(raw, &(struct pad_state){0});
    while (SDL_WaitEventTimeout(&event, 5)) {}
    pad_publish(out, &(struct pad_state){ .active = PAD_WAITING });
    pad_publish(raw, &(struct pad_state){ .buttons = 0x2000 });
    int saw_fallback = 0;
    for (int i = 0; i < 20; i++) {
        if (SDL_WaitEventTimeout(&event, 10)) {
            if (event.type == SDL_JOYBUTTONDOWN && event.jbutton.button == SDL_CONTROLLER_BUTTON_B) {
                saw_fallback = 1;
                break;
            }
        }
    }
    assert(saw_fallback);
    pad_publish(raw, &(struct pad_state){0});
    pad_publish(out, &(struct pad_state){0});
    while (SDL_WaitEventTimeout(&event, 5)) {}

    // A short first tap (< 60 ms) while Steam stays silent replays press + release cleanly.
    pad_publish(out, &(struct pad_state){ .active = PAD_WAITING });
    pad_publish(raw, &(struct pad_state){ .buttons = 0x1000 });
    SDL_PumpEvents();
    assert(!SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_A));
    SDL_Delay(20);
    pad_publish(raw, &(struct pad_state){0});
    SDL_PumpEvents();
    assert(!SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_A));
    int saw_short_down = 0, saw_short_up = 0;
    for (int i = 0; i < 30; i++) {
        if (SDL_WaitEventTimeout(&event, 10)) {
            if (event.type == SDL_JOYBUTTONDOWN && event.jbutton.button == SDL_CONTROLLER_BUTTON_A)
                saw_short_down = 1;
            if (event.type == SDL_JOYBUTTONUP && event.jbutton.button == SDL_CONTROLLER_BUTTON_A) {
                assert(saw_short_down);
                saw_short_up = 1;
                break;
            }
        }
    }
    assert(saw_short_down && saw_short_up);
    assert(!SDL_GameControllerGetButton(pad, SDL_CONTROLLER_BUTTON_A));

    // Drop a buffered short tap if Steam maps it before the 60 ms deadline (never fire both).
    pad_publish(out, &(struct pad_state){0});
    SDL_PumpEvents();
    while (SDL_WaitEventTimeout(&event, 0)) {}
    pad_publish(out, &(struct pad_state){ .active = PAD_WAITING });
    pad_publish(raw, &(struct pad_state){ .buttons = 0x1000 });
    SDL_PumpEvents();
    SDL_Delay(15);
    pad_publish(raw, &(struct pad_state){0});
    SDL_PumpEvents();
    pad_publish(out, &(struct pad_state){ .active = PAD_MAPPED, .buttons = 0x8000 });
    int saw_direct_a = 0, saw_mapped_y = 0;
    for (int i = 0; i < 12; i++) {
        while (SDL_WaitEventTimeout(&event, 10)) {
            if (event.type == SDL_JOYBUTTONDOWN && event.jbutton.button == SDL_CONTROLLER_BUTTON_A)
                saw_direct_a = 1;
            if (event.type == SDL_JOYBUTTONDOWN && event.jbutton.button == SDL_CONTROLLER_BUTTON_Y)
                saw_mapped_y = 1;
        }
    }
    assert(!saw_direct_a && saw_mapped_y);

    // Drop a buffered short tap on focus loss / controller disconnect (PAD_INPUT_RESET).
    pad_publish(out, &(struct pad_state){0});
    pad_publish(raw, &(struct pad_state){0});
    SDL_PumpEvents();
    while (SDL_WaitEventTimeout(&event, 0)) {}
    pad_publish(out, &(struct pad_state){ .active = PAD_WAITING });
    pad_publish(raw, &(struct pad_state){ .buttons = 0x1000 });
    SDL_PumpEvents();
    SDL_Delay(15);
    pad_publish(raw, &(struct pad_state){0});
    SDL_PumpEvents();
    pad_publish(raw, &(struct pad_state){ .active = PAD_INPUT_RESET });
    SDL_PumpEvents();
    int saw_ghost = 0;
    for (int i = 0; i < 10; i++) {
        while (SDL_WaitEventTimeout(&event, 10)) {
            if (event.type == SDL_JOYBUTTONDOWN) saw_ghost = 1;
        }
    }
    assert(!saw_ghost);

    // Drop a buffered short tap if Steam changes its reservation before the deadline.
    pad_publish(out, &(struct pad_state){ .active = PAD_WAITING });
    pad_publish(raw, &(struct pad_state){ .buttons = 0x2000 });
    SDL_PumpEvents();
    SDL_Delay(15);
    pad_publish(raw, &(struct pad_state){0});
    SDL_PumpEvents();
    pad_publish(out, &(struct pad_state){ .active = PAD_WAITING });
    SDL_PumpEvents();
    for (int i = 0; i < 10; i++) {
        while (SDL_WaitEventTimeout(&event, 10)) {
            if (event.type == SDL_JOYBUTTONDOWN) saw_ghost = 1;
        }
    }
    assert(!saw_ghost);

    pad_publish(raw, &(struct pad_state){0});
    pad_publish(out, &(struct pad_state){0});
    while (SDL_WaitEventTimeout(&event, 5)) {}
    SDL_Event quit = { .type = SDL_QUIT };
    assert(SDL_PushEvent(&quit) == 1);
    assert(SDL_WaitEventTimeout(&event, 10) == 1 && event.type == SDL_QUIT);

    SDL_GameControllerClose(pad);
    SDL_Quit();
    assert(dlclose(lib) == 0);
    printf("Winebus SDL2 bridge OK (%s)\n", argv[1]);
    return 0;
}
