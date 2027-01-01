#ifndef OMDROID_PAD_H
#define OMDROID_PAD_H
#include <stdint.h>

// Home game-task ABI. Little endian, XInput buttons, positive Y points down.
// A controller is present from launch, even before the first physical event.
// Only the Steam output uses active (a mapped gamepad owns the game stream).
#define PAD_MAGIC UINT32_C(0x3144504f)
// SDL2 controller and SDL3 gamepad orders agree through D-pad right.
// A B X Y, Back Guide Start, stick clicks, shoulders, up down left right.
#define PAD_SDL_BUTTONS { 0x1000, 0x2000, 0x4000, 0x8000, 0x20, 0x400, 0x10, 0x40, 0x80, 0x100, 0x200, 1, 2, 4, 8 }
enum pad_output { PAD_DIRECT = 0, PAD_MAPPED = 1, PAD_WAITING = 2 };
enum pad_input_state { PAD_INPUT_ACTIVE = 0, PAD_INPUT_RESET = 1 };
enum pad_marker { STEAM_READY, WINE_READY, STEAM_INPUT, WINE_INPUT, WINE_MAPPED };
void pad_mark(enum pad_marker marker);
struct pad_state {
    uint32_t magic, seq, buttons;
    int16_t lx, ly, rx, ry;
    uint16_t lt, rt;
    uint32_t active, end;
};
_Static_assert(sizeof(struct pad_state) == 32, "Home pad ABI");
static inline int pad_engaged(const struct pad_state *s) {
    return s->buttons || s->lx || s->ly || s->rx || s->ry || s->lt || s->rt;
}
struct pad_state *pad_map(const char *name, int writable);
int pad_read(const struct pad_state *mapped, struct pad_state *state);
void pad_publish(struct pad_state *mapped, const struct pad_state *state);
#endif
