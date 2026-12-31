// Host simulation of steamui.so, which has its own SDL3 dependency.
#include <assert.h>
#include <fcntl.h>
#include <stdio.h>
#include <sys/mman.h>
#include <unistd.h>
#include <SDL3/SDL.h>
#include "pad.h"

void check(int enabled) {
    int fd = open("steam-pad", O_CREAT | O_EXCL | O_RDWR, 0600);
    assert(fd >= 0 && ftruncate(fd, sizeof(struct pad_state)) == 0);
    struct pad_state *raw = mmap(NULL, sizeof(*raw), PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    close(fd);
    assert(raw != MAP_FAILED);
    pad_publish(raw, &(struct pad_state){0});
    assert(SDL_Init(SDL_INIT_GAMEPAD));
    int count;
    SDL_JoystickID *ids = SDL_GetJoysticks(&count);
    int added = 0;
    SDL_JoystickID virtual_id = 0;
    for (int n = 0; n < count; n++) {
        if (!SDL_IsJoystickVirtual(ids[n])) continue;
        added++;
        virtual_id = ids[n];
    }
    SDL_free(ids);
    assert(added == enabled);
    assert((access("steam-pad-ready", F_OK) == 0) == enabled);
    if (!enabled) {
        SDL_Quit();
        return;
    }
    ids = SDL_GetGamepads(&count);
    added = 0;
    for (int n = 0; n < count; n++)
        if (SDL_IsJoystickVirtual(ids[n])) {
            assert(ids[n] == virtual_id);
            added++;
        }
    SDL_free(ids);
    assert(added == 1);
    SDL_Gamepad *pad = SDL_OpenGamepad(virtual_id);
    assert(pad && SDL_GetGamepadVendor(pad) == 0x045e && SDL_GetGamepadProduct(pad) == 0x028e);
    SDL_PumpEvents();
    assert(SDL_GetGamepadAxis(pad, SDL_GAMEPAD_AXIS_LEFT_TRIGGER) == 0);
    assert(access("steam-pad-input", F_OK) < 0);
    puts(SDL_GetGamepadName(pad));
    static const uint16_t bits[] = PAD_SDL_BUTTONS;
    for (int i = 0; i < 15; i++) {
        pad_publish(raw, &(struct pad_state){
            .buttons = bits[i], .lx = 12200, .ly = -25000, .rx = -7032, .ry = 32767, .lt = 128, .rt = 255
        });
        SDL_PumpEvents();
        assert(access("steam-pad-input", F_OK) == 0);
        for (int j = 0; j < 15; j++) assert(SDL_GetGamepadButton(pad, j) == (i == j));
        assert(SDL_GetGamepadAxis(pad, 0) == 12200 && SDL_GetGamepadAxis(pad, 1) == -25000);
        assert(SDL_GetGamepadAxis(pad, 2) == -7032 && SDL_GetGamepadAxis(pad, 3) == 32767);
        assert(SDL_GetGamepadAxis(pad, 4) >= 16447 && SDL_GetGamepadAxis(pad, 4) <= 16449);
        assert(SDL_GetGamepadAxis(pad, 5) == 32767);
    }
    raw->seq |= 1;
    raw->lx = 0;
    SDL_PumpEvents();
    assert(SDL_GetGamepadAxis(pad, 0) == 12200);
    pad_publish(raw, &(struct pad_state){0});
    SDL_PumpEvents();
    for (int i = 0; i < 15; i++) assert(!SDL_GetGamepadButton(pad, i));
    for (int i = 0; i < 6; i++) assert(!SDL_GetGamepadAxis(pad, i));
    SDL_CloseGamepad(pad);
    SDL_Quit();
    puts("Steam SDL3 bridge OK");
}
