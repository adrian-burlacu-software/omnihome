/* Wine normally maps private image sections directly from the PE file.
 * Ask it to use its portable reader on Android storage. Wine still sets
 * section permissions. No mprotect or shared mapping changes. */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <unistd.h>

#if !defined(__aarch64__) || !defined(__GLIBC__)
#error Requires the ARM64 glibc guest ABI
#endif

static _Thread_local int in_lookup;

static int wine_section(void *caller, int fd) {
    const char *enabled = getenv("OMDROID_WINE_PORTABLE");
    char magic[2];
    if (!enabled || strcmp(enabled, "1") || pread(fd, magic, 2, 0) != 2 || memcmp(magic, "MZ", 2))
        return 0;
    Dl_info info;
    if (!dladdr(caller, &info) || !info.dli_fname)
        return 0;
    const char suffix[] = "/wine/aarch64-unix/ntdll.so";
    size_t n = strlen(info.dli_fname), s = sizeof(suffix) - 1;
    return n >= s && !strcmp(info.dli_fname + n - s, suffix);
}

void *mmap(void *addr, size_t n, int prot, int flags, int fd, off_t off) {
    if (!in_lookup && fd >= 0 && addr && prot == (PROT_READ | PROT_WRITE) &&
        flags == (MAP_PRIVATE | MAP_FIXED)) {
        int saved = errno;
        in_lookup = 1;
        int portable = wine_section(__builtin_return_address(0), fd);
        in_lookup = 0;
        errno = saved;
        if (portable) {
            errno = ENODEV;
            return MAP_FAILED;
        }
    }
    return (void *)syscall(SYS_mmap, addr, n, prot, flags, fd, off);
}
