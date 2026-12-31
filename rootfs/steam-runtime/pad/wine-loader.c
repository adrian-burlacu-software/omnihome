// Only the managed Winebus driver should see our SDL2 initialization.
// Loading the helper locally keeps its SDL_Init out of other processes' and
// modules' global symbol tables, including games using the SDL3 ABI.
#define _GNU_SOURCE
#include <dlfcn.h>
#include <stdlib.h>
#include <string.h>

#ifndef PAD_WINE_SDL
#define PAD_WINE_SDL "/etc/phoshdroid/complete/steam-pad-sdl2-arm64.so"
#endif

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
    if (!name || strcmp(name, "libSDL2-2.0.so.0") || (flags & (RTLD_NOLOAD | RTLD_GLOBAL)) ||
        !winebus(__builtin_return_address(0))) {
        // The dynamic loader uses the caller's search path for other modules.
#ifdef __clang__
        __attribute__((musttail))
#endif
        return next(name, flags);
    }

    void *lib = next(PAD_WINE_SDL, flags);
    return lib ? lib : next(name, flags);
}
