/* Measurement aid for agent-engine-bench.sh (third argument of `stage`), never shipped: llama.cpp maps a model with MAP_POPULATE and advises the whole file WILLNEED,
 * which makes the kernel read every byte of it at load. This removes exactly those two requests
 * (src/llama-mmap.cpp, the impl constructor) and nothing else: madvise() itself, which the lazy-table
 * prefetch and the pager's drop-behind use, is not touched.
 *
 * zig cc -target aarch64-linux-gnu.2.35 -shared -fPIC -O2 -o engine-noprefetch.so engine-noprefetch.c */
#define _GNU_SOURCE
#include <errno.h>
#include <stddef.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <unistd.h>

void *mmap(void *addr, size_t len, int prot, int flags, int fd, off_t off) {
    return (void *) syscall(SYS_mmap, addr, len, prot, flags & ~MAP_POPULATE, fd, off);
}

void *mmap64(void *addr, size_t len, int prot, int flags, int fd, off_t off) {
    return (void *) syscall(SYS_mmap, addr, len, prot, flags & ~MAP_POPULATE, fd, off);
}

int posix_madvise(void *addr, size_t len, int advice) {
    if (advice == POSIX_MADV_WILLNEED) {
        return 0;
    }
    return syscall(SYS_madvise, addr, len, advice) == 0 ? 0 : errno;
}
