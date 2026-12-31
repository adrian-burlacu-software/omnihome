/*
 * Winebus loads SDL2 dynamically and queries its symbols via the returned
 * handle. Register a virtual joystick on that same SDL instance. Wine keeps
 * translating its reports to normal HID / XInput devices for the game.
 */
#define _GNU_SOURCE
#include <stdatomic.h>
#include <time.h>
#include <SDL2/SDL.h>

#include "pad.h"

static const struct pad_state *raw, *output;
static SDL_Joystick *stick;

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
        SDL_JoystickSetVirtualButton(stick, i, !!(state.buttons & masks[i]));
    SDL_JoystickSetVirtualAxis(stick, SDL_CONTROLLER_AXIS_LEFTX, state.lx);
    SDL_JoystickSetVirtualAxis(stick, SDL_CONTROLLER_AXIS_LEFTY, state.ly);
    SDL_JoystickSetVirtualAxis(stick, SDL_CONTROLLER_AXIS_RIGHTX, state.rx);
    SDL_JoystickSetVirtualAxis(stick, SDL_CONTROLLER_AXIS_RIGHTY, state.ry);
    SDL_JoystickSetVirtualAxis(stick, SDL_CONTROLLER_AXIS_TRIGGERLEFT, state.lt * 257 - 32768);
    SDL_JoystickSetVirtualAxis(stick, SDL_CONTROLLER_AXIS_TRIGGERRIGHT, state.rt * 257 - 32768);
    static int seen_raw, seen_mapped;
    int *seen = source == raw ? &seen_raw : &seen_mapped;
    if (!*seen && pad_engaged(&state)) {
        *seen = 1;
        pad_mark(source == raw ? WINE_INPUT : WINE_MAPPED);
    }
}

static void attach(void) {
    raw = pad_map("steam-pad", 0);
    output = pad_map("steam-pad-out", 0);
    if (!raw || !output) return;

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
    int device = SDL_JoystickAttachVirtualEx(&desc);
    if (device >= 0) {
        stick = SDL_JoystickOpen(device);
        if (!stick) SDL_JoystickDetachVirtual(device);
        else {
            update(NULL);
            pad_mark(WINE_READY);
        }
    }
}

// Winebus asks for GAMECONTROLLER and HAPTIC together. SDL2-compat's
// Linux haptics backend requires a udev monitor even with joystick udev
// disabled. When Android denies the monitor, Winebus drops the whole pad.
// The virtual controller has no vibration backend, so omit just that flag.
int SDLCALL SDL_Init(Uint32 flags) {
    int result = SDL_InitSubSystem(flags & ~SDL_INIT_HAPTIC);
    static atomic_flag attached = ATOMIC_FLAG_INIT;
    if (result == 0 && (flags & SDL_INIT_GAMECONTROLLER) &&
        !atomic_flag_test_and_set(&attached)) {
        attach();
    }
    return result;
}
