/*
 * Winebus loads SDL2 dynamically and queries its symbols via the returned
 * handle. Register a virtual joystick on that same SDL instance. Wine keeps
 * translating its reports to normal HID / XInput devices for the game.
 */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <stdatomic.h>
#include <time.h>
#include <SDL2/SDL.h>

#include "pad.h"

static const struct pad_state *raw, *output;
static SDL_Joystick *stick;
static _Atomic uint32_t polled_raw_seq;
static _Atomic uint32_t polled_out_seq;
static _Atomic int polled_mapped;
static _Atomic uint64_t waiting_until;
static _Atomic int polled_ready;

static uint64_t now_ms(void) {
    struct timespec now;
    if (clock_gettime(CLOCK_MONOTONIC, &now)) return 0;
    return (uint64_t)now.tv_sec * 1000 + (uint64_t)now.tv_nsec / 1000000;
}

// Give Steam's first mapped frame 60 ms to arrive before passing through the
// physical action. Preserve a short first tap that finishes before the wait
// expires if Steam stays silent, but drop any buffered tap on remap,
// reservation change, focus loss or controller disconnect.
struct wait_state {
    int active;
    uint32_t reservation;
    uint64_t deadline;
    int has_tap;
    struct pad_state tap;
    uint64_t replay_until;
};

static struct wait_state wait_ctx;

static void clear_wait_state(void) {
    wait_ctx.deadline = 0;
    wait_ctx.has_tap = 0;
    wait_ctx.replay_until = 0;
}

static void update(void *unused) {
    (void)unused;
    if (!stick) return;
    struct pad_state out_state;
    if (!pad_read(output, &out_state)) return;
    struct pad_state state = out_state;
    // Never combine the raw pad and Steam's remapped controller.
    static const struct pad_state *last;
    static uint32_t last_seq;
    const struct pad_state *source = out_state.active == PAD_MAPPED ? output : raw;
    uint64_t next_wake = 0;
    uint32_t raw_seq = 0;
    if (out_state.active != PAD_WAITING) {
        wait_ctx.active = 0;
        clear_wait_state();
    }
    if (source == raw) {
        struct pad_state physical;
        if (!pad_read(raw, &physical)) return;
        raw_seq = physical.seq;
        if (out_state.active == PAD_WAITING) {
            if (!wait_ctx.active || wait_ctx.reservation != out_state.seq) {
                wait_ctx.active = 1;
                wait_ctx.reservation = out_state.seq;
                clear_wait_state();
            }
            uint64_t ms = now_ms();
            if (physical.active == PAD_INPUT_RESET) {
                wait_ctx.has_tap = 0;
                wait_ctx.replay_until = 0;
                if (wait_ctx.deadline && ms && ms < wait_ctx.deadline) {
                    wait_ctx.deadline = 0;
                }
                state = physical;
            } else if (!ms) {
                clear_wait_state();
                state = physical;
            } else if (wait_ctx.replay_until) {
                if (pad_engaged(&physical) || ms >= wait_ctx.replay_until) {
                    wait_ctx.replay_until = 0;
                    state = physical;
                } else {
                    state = wait_ctx.tap;
                    next_wake = wait_ctx.replay_until;
                }
            } else if (!wait_ctx.deadline) {
                if (pad_engaged(&physical)) {
                    wait_ctx.deadline = ms + 60;
                    wait_ctx.has_tap = 1;
                    wait_ctx.tap = physical;
                    next_wake = wait_ctx.deadline;
                    source = output;
                } else {
                    state = physical;
                }
            } else if (ms < wait_ctx.deadline) {
                if (pad_engaged(&physical)) {
                    wait_ctx.has_tap = 1;
                    wait_ctx.tap = physical;
                }
                next_wake = wait_ctx.deadline;
                source = output;
            } else if (pad_engaged(&physical)) {
                wait_ctx.has_tap = 0;
                state = physical;
            } else if (wait_ctx.has_tap) {
                wait_ctx.has_tap = 0;
                wait_ctx.replay_until = ms + 20;
                next_wake = wait_ctx.replay_until;
                state = wait_ctx.tap;
            } else {
                state = physical;
            }
        } else {
            state = physical;
        }
    }
    atomic_store_explicit(&polled_out_seq, out_state.seq, memory_order_release);
    if (out_state.active == PAD_MAPPED) {
        atomic_store_explicit(&polled_mapped, 1, memory_order_release);
        atomic_store_explicit(&waiting_until, 0, memory_order_release);
    } else {
        atomic_store_explicit(&polled_raw_seq, raw_seq, memory_order_release);
        atomic_store_explicit(&polled_mapped, 0, memory_order_release);
        atomic_store_explicit(&waiting_until, next_wake, memory_order_release);
    }
    atomic_store_explicit(&polled_ready, 1, memory_order_release);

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

static int peek_or_get(SDL_Event *event) {
    SDL_Event scratch;
    SDL_Event *dst = event ? event : &scratch;
    SDL_eventaction act = event ? SDL_GETEVENT : SDL_PEEKEVENT;
    return SDL_PeepEvents(dst, 1, act, SDL_FIRSTEVENT, SDL_LASTEVENT) > 0;
}

static int pad_needs_update(void) {
    if (!atomic_load_explicit(&polled_ready, memory_order_acquire)) return 1;
    uint32_t oseq = __atomic_load_n(&output->seq, __ATOMIC_ACQUIRE);
    if (oseq != atomic_load_explicit(&polled_out_seq, memory_order_relaxed)) return 1;
    if (!atomic_load_explicit(&polled_mapped, memory_order_acquire)) {
        uint32_t rseq = __atomic_load_n(&raw->seq, __ATOMIC_ACQUIRE);
        if (rseq != atomic_load_explicit(&polled_raw_seq, memory_order_relaxed)) return 1;
        uint64_t until = atomic_load_explicit(&waiting_until, memory_order_relaxed);
        if (until && now_ms() >= until) return 1;
    }
    return 0;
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

// SDL3's SDL_WaitEventTimeout polls SDL_PumpEvents at 1 kHz, driving udev and
// joystick rescans in winedevice.exe even while the shared pad is idle. Sleep
// cleanly between sequence changes and only pump SDL when pad state or the
// 60 ms Steam Input fallback deadline changes.
int SDLCALL SDL_WaitEventTimeout(SDL_Event *event, int timeout) {
    if (!stick || !raw || !output || !SDL_WasInit(SDL_INIT_GAMECONTROLLER)) {
        typeof(SDL_WaitEventTimeout) *next = dlsym(RTLD_NEXT, "SDL_WaitEventTimeout");
        return next ? next(event, timeout) : 0;
    }
    if (peek_or_get(event)) return 1;
    if (pad_needs_update()) {
        SDL_JoystickUpdate();
        if (peek_or_get(event)) return 1;
    }
    if (timeout == 0) return 0;

    uint64_t end = 0;
    if (timeout > 0) {
        uint64_t start = now_ms();
        if (!start) return 0;
        end = start + (uint64_t)timeout;
    }
    for (;;) {
        uint64_t step_ms = 2;
        if (timeout > 0) {
            uint64_t now = now_ms();
            if (now >= end) return 0;
            uint64_t rem = end - now;
            if (rem < step_ms) step_ms = rem;
        }
        struct timespec ts = {
            .tv_sec = (time_t)(step_ms / 1000),
            .tv_nsec = (long)((step_ms % 1000) * 1000000L),
        };
        clock_nanosleep(CLOCK_MONOTONIC, 0, &ts, NULL);
        if (peek_or_get(event)) return 1;
        if (pad_needs_update()) {
            SDL_JoystickUpdate();
            if (peek_or_get(event)) return 1;
        }
    }
}
