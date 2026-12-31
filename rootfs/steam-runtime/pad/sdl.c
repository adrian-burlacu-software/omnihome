// Steam's ARM64 client loads its own SDL3 via steamui.so (RTLD_LOCAL).
// Register one standard pad on the same SDL instance as Steam Input. Do
// not load a second SDL, start a thread, or inject keyboard/mouse events.
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <stdlib.h>
#include <string.h>
#include <SDL3/SDL_gamepad.h>
#include <SDL3/SDL_init.h>
#include "pad.h"

static struct pad_state *input;
static SDL_Joystick *joystick;
static typeof(SDL_SetJoystickVirtualAxis) *set_axis;
static typeof(SDL_SetJoystickVirtualButton) *set_button;
static uint32_t last_seq;
static int have_state;

static void update(void *context) {
    (void)context;
    struct pad_state s;
    if (!joystick || !pad_read(input, &s) || (have_state && s.seq == last_seq)) return;
    last_seq = s.seq;
    have_state = 1;
    static const uint16_t mask[] = PAD_SDL_BUTTONS;
    for (int n = 0; n < 15; n++) set_button(joystick, n, (s.buttons & mask[n]) != 0);
    set_axis(joystick, 0, s.lx);
    set_axis(joystick, 1, s.ly);
    set_axis(joystick, 2, s.rx);
    set_axis(joystick, 3, s.ry);
    set_axis(joystick, 4, s.lt * 257 - 32768);
    set_axis(joystick, 5, s.rt * 257 - 32768);
    static int seen;
    if (!seen && pad_engaged(&s)) {
        seen = 1;
        pad_mark(STEAM_INPUT);
    }
}

static void cleanup(void *context) {
    (void)context;
    joystick = NULL;
    have_state = 0;
}

static void attach(void *sdl) {
    const char *role = getenv("OMDROID_STEAM_PAD");
    if (!role || strcmp(role, "steam") || strcmp(program_invocation_short_name, "steam")) return;
    typeof(SDL_WasInit) *initialized = dlsym(sdl, "SDL_WasInit");
    if (!initialized || !initialized(SDL_INIT_JOYSTICK)) return;
    typeof(SDL_LockJoysticks) *lock = dlsym(sdl, "SDL_LockJoysticks");
    typeof(SDL_UnlockJoysticks) *unlock = dlsym(sdl, "SDL_UnlockJoysticks");
    if (!lock || !unlock) return;
    lock();
    // Opening a joystick can itself cause enumeration on this thread.
    static int opening;
    if (joystick || opening) goto done;
    opening = 1;
    typeof(SDL_AttachVirtualJoystick) *add = dlsym(sdl, "SDL_AttachVirtualJoystick");
    typeof(SDL_DetachVirtualJoystick) *remove_pad = dlsym(sdl, "SDL_DetachVirtualJoystick");
    typeof(SDL_OpenJoystick) *open_pad = dlsym(sdl, "SDL_OpenJoystick");
    set_button = dlsym(sdl, "SDL_SetJoystickVirtualButton");
    set_axis = dlsym(sdl, "SDL_SetJoystickVirtualAxis");
    if (!input) input = pad_map("steam-pad", 0);
    if (input && add && remove_pad && open_pad && set_button && set_axis) {
        SDL_VirtualJoystickDesc desc = {
            .version = sizeof(desc), .type = SDL_JOYSTICK_TYPE_GAMEPAD,
            .vendor_id = 0x045e, .product_id = 0x028e,
            .naxes = 6, .nbuttons = 15, .axis_mask = 63, .button_mask = 32767,
            .name = "Omdroid Xbox 360 Controller", .Update = update, .Cleanup = cleanup
        };
        SDL_JoystickID id = add(&desc);
        if (id) {
            joystick = open_pad(id);
            if (!joystick) remove_pad(id);
            else {
                update(NULL);
                pad_mark(STEAM_READY);
            }
        }
    }
    opening = 0;
done:
    unlock();
}

// Both functions are unique to SDL3. Avoid interposing SDL_Init, which
// has a different ABI in games using SDL2. Use the client's loaded SDL.
static SDL_JoystickID *enumerate(const char *name, int *count) {
    void *sdl = dlopen("libSDL3.so.0", RTLD_LAZY | RTLD_NOLOAD);
    typeof(SDL_GetJoysticks) *real = dlsym(sdl ? sdl : RTLD_NEXT, name);
    if (sdl) attach(sdl);
    SDL_JoystickID *ids = real ? real(count) : NULL;
    if (!real && count) *count = 0;
    if (sdl) dlclose(sdl);
    return ids;
}

SDL_JoystickID *SDL_GetJoysticks(int *count) {
    return enumerate("SDL_GetJoysticks", count);
}

SDL_JoystickID *SDL_GetGamepads(int *count) {
    return enumerate("SDL_GetGamepads", count);
}
