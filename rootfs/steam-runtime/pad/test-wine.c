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

static struct pad_state *fixture(const char *name) {
    int fd = open(name, O_RDWR | O_CREAT | O_EXCL, 0600);
    assert(fd >= 0 && ftruncate(fd, sizeof(struct pad_state)) == 0);
    struct pad_state *state = mmap(NULL, sizeof(*state), PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    assert(state != MAP_FAILED);
    close(fd);
    pad_publish(state, &(struct pad_state){0});
    return state;
}

static int virtual_pad(void) {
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
    struct pad_state *raw = fixture("steam-pad"), *out = fixture("steam-pad-out");
    if (!strcmp(argv[1], "missing")) assert(unlink("steam-pad-out") == 0);
    assert(!SDL_Init(SDL_INIT_GAMECONTROLLER));
    assert(virtual_pad() == -1);
    assert(dlopen("libSDL2-2.0.so.0", RTLD_NOW));
    assert(dlopen("libSDL2-2.0.so.0", RTLD_NOW));
    if (strcmp(argv[1], "active")) {
        assert(virtual_pad() == -1);
        assert(access("steam-pad-wine", F_OK) < 0);
        return 0;
    }

    assert(access("steam-pad-wine", F_OK) == 0);
    int id = virtual_pad();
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
    SDL_GameControllerClose(pad);
    SDL_Quit();
    puts("Winebus SDL2 bridge OK");
    return 0;
}
