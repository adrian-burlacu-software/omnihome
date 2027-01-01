// Only the managed Winebus driver should see our SDL2 initialization.
// Loading the helper locally keeps its SDL_Init out of other processes' and
// modules' global symbol tables, including games using the SDL3 ABI.
#define _GNU_SOURCE
#include <dlfcn.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>

#ifndef PAD_WINE_SDL
#define PAD_WINE_SDL "/etc/phoshdroid/complete/steam-pad-sdl2-arm64.so"
#endif

static atomic_int winebus_sdl_active;

static int winebus(void *address) {
    const char *mode = getenv("OMDROID_STEAM_PAD");
    if (!mode || strcmp(mode, "game")) return 0;

    Dl_info caller;
    const char suffix[] = "/wine/aarch64-unix/winebus.so";
    if (!dladdr(address, &caller) || !caller.dli_fname) return 0;
    size_t n = strlen(caller.dli_fname);
    return n >= sizeof(suffix) - 1 && !strcmp(caller.dli_fname + n - (sizeof(suffix) - 1), suffix);
}

static int from_sdl3(void *address) {
    Dl_info caller;
    if (!dladdr(address, &caller) || !caller.dli_fname) return 0;
    return strstr(caller.dli_fname, "/libSDL3.so") != NULL;
}

static int is_udev_soname(const char *name) {
    return !strcmp(name, "libudev.so.1") || !strcmp(name, "libudev.so.0");
}

void *dlopen(const char *name, int flags) {
    typeof(dlopen) *next = dlsym(RTLD_NEXT, "dlopen");
    // Once Winebus loads our virtual SDL2 shim, keep SDL3's udev monitor probe
    // from repeatedly dlopen/dlclose-ing libudev.so on Android where netlink
    // uevent sockets are denied.
    if (name && atomic_load_explicit(&winebus_sdl_active, memory_order_acquire) &&
        is_udev_soname(name) && from_sdl3(__builtin_return_address(0))) {
        return NULL;
    }
    if (!name || strcmp(name, "libSDL2-2.0.so.0") || (flags & (RTLD_NOLOAD | RTLD_GLOBAL)) ||
        !winebus(__builtin_return_address(0))) {
        // The dynamic loader uses the caller's search path for other modules.
#ifdef __clang__
        __attribute__((musttail))
#endif
        return next(name, flags);
    }

    void *lib = next(PAD_WINE_SDL, flags);
    if (lib) {
        atomic_store_explicit(&winebus_sdl_active, 1, memory_order_release);
        return lib;
    }
    return next(name, flags);
}
