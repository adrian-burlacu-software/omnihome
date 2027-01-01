// The two records are in Home's private, per-launch runtime. There is one
// writer per record. No global sockets, input device nodes or polling thread.
#define _GNU_SOURCE
#include <fcntl.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include "pad.h"

#ifndef PAD_RUNTIME
#define PAD_RUNTIME "/run/user/1000/"
#endif

// Diagnostics only. Never follow or overwrite a guest-provided target.
void pad_mark(enum pad_marker marker) {
    static const char *const paths[] = {
        [STEAM_READY] = PAD_RUNTIME "steam-pad-ready",
        [WINE_READY] = PAD_RUNTIME "steam-pad-wine",
        [STEAM_INPUT] = PAD_RUNTIME "steam-pad-input",
        [WINE_INPUT] = PAD_RUNTIME "steam-pad-direct",
        [WINE_MAPPED] = PAD_RUNTIME "steam-pad-mapped",
    };
    int fd = open(paths[marker], O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600);
    if (fd >= 0) close(fd);
}

struct pad_state *pad_map(const char *name, int writable) {
    const char *path;
    if (!strcmp(name, "steam-pad-out")) path = PAD_RUNTIME "steam-pad-out";
    else if (!writable && !strcmp(name, "steam-pad")) path = PAD_RUNTIME "steam-pad";
    else return NULL;
    int fd = open(path, (writable ? O_RDWR : O_RDONLY) | O_NOFOLLOW | O_CLOEXEC | O_NONBLOCK);
    if (fd < 0) return NULL;
    struct stat st;
    void *p = MAP_FAILED;
    if (!fstat(fd, &st) && S_ISREG(st.st_mode) && st.st_size == sizeof(struct pad_state))
        p = mmap(NULL, sizeof(struct pad_state), PROT_READ | (writable ? PROT_WRITE : 0), MAP_SHARED, fd, 0);
    close(fd);
    return p == MAP_FAILED ? NULL : p;
}

// Do not spin or deliver half a frame if the other process is descheduled.
int pad_read(const struct pad_state *mapped, struct pad_state *state) {
    if (!mapped) return 0;
    uint32_t seq = __atomic_load_n(&mapped->seq, __ATOMIC_ACQUIRE);
    if (seq & 1) return 0;
    struct pad_state copy = *mapped;
    __atomic_thread_fence(__ATOMIC_ACQUIRE);
    if (seq != __atomic_load_n(&mapped->seq, __ATOMIC_RELAXED) ||
        seq != copy.end || copy.magic != PAD_MAGIC || copy.lt > 255 || copy.rt > 255 ||
        copy.active > PAD_WAITING) return 0;
    *state = copy;
    return 1;
}

void pad_publish(struct pad_state *mapped, const struct pad_state *state) {
    uint32_t next = (__atomic_load_n(&mapped->seq, __ATOMIC_RELAXED) + 2u) & ~1u;
    __atomic_store_n(&mapped->seq, next - 1, __ATOMIC_RELAXED);
    __atomic_thread_fence(__ATOMIC_RELEASE);
    mapped->magic = PAD_MAGIC;
    mapped->buttons = state->buttons;
    mapped->lx = state->lx;
    mapped->ly = state->ly;
    mapped->rx = state->rx;
    mapped->ry = state->ry;
    mapped->lt = state->lt;
    mapped->rt = state->rt;
    mapped->active = state->active;
    mapped->end = next;
    __atomic_store_n(&mapped->seq, next, __ATOMIC_RELEASE);
}
