/*
 * Winebus loads SDL2 dynamically and queries its symbols via the returned
 * handle. Register a virtual joystick on that same SDL instance. Wine keeps
 * translating its reports to normal HID / XInput devices for the game.
 */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <SDL2/SDL.h>

#include "pad.h"

static const struct pad_state *raw, *output;
static SDL_Joystick *stick;
static typeof(SDL_JoystickSetVirtualAxis) *set_axis;
static typeof(SDL_JoystickSetVirtualButton) *set_button;

// Give Steam's first mapped frame a few polls to arrive before passing
// through the physical action. Never block the SDL thread, time out an
// established layout, or synthesize a press after focus was lost.
static int awaiting_mapping(uint32_t reservation, const struct pad_state *physical) {
    static uint32_t pending;
    static uint64_t deadline;
    if (pending != reservation) {
        pending = reservation;
        deadline = 0;
    }
    if (!pad_engaged(physical)) return 0;
    struct timespec now;
    if (clock_gettime(CLOCK_MONOTONIC, &now)) return 0;
    uint64_t ms = (uint64_t)now.tv_sec * 1000 + now.tv_nsec / 1000000;
    if (!deadline) deadline = ms + 60;
    return ms < deadline;
}

static void update(void *unused) {
    (void)unused;
    if (!stick) return;
    struct pad_state state;
    if (!pad_read(output, &state)) return;
    // Never combine the raw pad and Steam's remapped controller.
    static const struct pad_state *last;
    static uint32_t last_seq;
    const struct pad_state *source = state.active == PAD_MAPPED ? output : raw;
    if (source == raw) {
        struct pad_state physical;
        if (!pad_read(raw, &physical)) return;
        if (state.active == PAD_WAITING && awaiting_mapping(state.seq, &physical)) {
            // Release any previous mapping while waiting for this one.
            source = output;
        } else {
            state = physical;
        }
    }
    if (last == source && last_seq == state.seq) return;
    last = source;
    last_seq = state.seq;

    static const uint16_t masks[] = PAD_SDL_BUTTONS;
    for (unsigned i = 0; i < SDL_arraysize(masks); i++)
        set_button(stick, i, !!(state.buttons & masks[i]));
    set_axis(stick, SDL_CONTROLLER_AXIS_LEFTX, state.lx);
    set_axis(stick, SDL_CONTROLLER_AXIS_LEFTY, state.ly);
    set_axis(stick, SDL_CONTROLLER_AXIS_RIGHTX, state.rx);
    set_axis(stick, SDL_CONTROLLER_AXIS_RIGHTY, state.ry);
    set_axis(stick, SDL_CONTROLLER_AXIS_TRIGGERLEFT, state.lt * 257 - 32768);
    set_axis(stick, SDL_CONTROLLER_AXIS_TRIGGERRIGHT, state.rt * 257 - 32768);
    static int seen_raw, seen_mapped;
    int *seen = source == raw ? &seen_raw : &seen_mapped;
    if (!*seen && pad_engaged(&state)) {
        *seen = 1;
        pad_mark(source == raw ? WINE_INPUT : WINE_MAPPED);
    }
}

static void attach(void *lib) {
    typeof(SDL_InitSubSystem) *init = dlsym(lib, "SDL_InitSubSystem");
    typeof(SDL_JoystickAttachVirtualEx) *add = dlsym(lib, "SDL_JoystickAttachVirtualEx");
    typeof(SDL_JoystickOpen) *open_stick = dlsym(lib, "SDL_JoystickOpen");
    typeof(SDL_JoystickDetachVirtual) *remove_pad = dlsym(lib, "SDL_JoystickDetachVirtual");
    set_axis = dlsym(lib, "SDL_JoystickSetVirtualAxis");
    set_button = dlsym(lib, "SDL_JoystickSetVirtualButton");
    if (!init || !add || !open_stick || !remove_pad || !set_axis || !set_button) return;

    raw = pad_map("steam-pad", 0);
    output = pad_map("steam-pad-out", 0);
    if (!raw || !output || init(SDL_INIT_GAMECONTROLLER) < 0) return;

    const SDL_VirtualJoystickDesc desc = {
        .version = SDL_VIRTUAL_JOYSTICK_DESC_VERSION,
        .type = SDL_JOYSTICK_TYPE_GAMECONTROLLER,
        .vendor_id = 0x045e,
        .product_id = 0x028e,
        .name = "Omdroid Xbox 360 Controller",
        .naxes = SDL_CONTROLLER_AXIS_MAX,
        .nbuttons = SDL_CONTROLLER_BUTTON_DPAD_RIGHT + 1,
        .Update = update,
    };
    int device = add(&desc);
    if (device >= 0) {
        stick = open_stick(device);
        if (!stick) remove_pad(device);
        else {
            update(NULL);
            pad_mark(WINE_READY);
        }
    }
}

static int winebus(void *address) {
    const char *mode = getenv("OMDROID_STEAM_PAD");
    if (!mode || strcmp(mode, "game")) return 0;

    Dl_info caller;
    const char suffix[] = "/wine/aarch64-unix/winebus.so";
    if (!dladdr(address, &caller) || !caller.dli_fname) return 0;
    size_t n = strlen(caller.dli_fname);
    return n >= sizeof(suffix) - 1 && !strcmp(caller.dli_fname + n - (sizeof(suffix) - 1), suffix);
}

void *dlopen(const char *name, int flags) {
    typeof(dlopen) *next = dlsym(RTLD_NEXT, "dlopen");
    if (!name || strcmp(name, "libSDL2-2.0.so.0") || (flags & RTLD_NOLOAD) ||
        !winebus(__builtin_return_address(0))) {
        // The dynamic loader uses the caller's search path for other modules.
#ifdef __clang__
        __attribute__((musttail))
#endif
        return next(name, flags);
    }

    static atomic_flag attached = ATOMIC_FLAG_INIT;
    void *lib = next(name, flags);
    if (lib && !atomic_flag_test_and_set(&attached)) attach(lib);
    return lib;
}
