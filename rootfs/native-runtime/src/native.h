#pragma once
#include <asm/unistd.h>
#include <asm/stat.h>
#include <asm/signal.h>
#include <asm/sigcontext.h>
#include <asm/ucontext.h>
#include <linux/errno.h>
#include <linux/fcntl.h>
#include <linux/mman.h>
#include <linux/stat.h>
#include <stddef.h>
#include <stdbool.h>
#include <stdint.h>

typedef unsigned long word;
#define PATH 4096
#define MAX_ARGS 1024
#define SYS_BIT (1UL << (SIGSYS - 1))
// All syscalls translated here use at most five arguments. This marker in
// unused x5 prevents recursive translation, including across self-exec.
// It carries no authority. The runtime is a compatibility layer only.
#define INTERNAL 0x4f4d4431
static inline long raw(long n, long a, long b, long c, long d, long e, long f) {
    register long r0 asm("x0") = a, r1 asm("x1") = b, r2 asm("x2") = c;
    register long r3 asm("x3") = d, r4 asm("x4") = e, r5 asm("x5") = f, nr asm("x8") = n;
    asm volatile("svc 0"
                 : "+r"(r0)
                 : "r"(r1), "r"(r2), "r"(r3), "r"(r4), "r"(r5), "r"(nr)
                 : "memory", "cc");
    return r0;
}
#define call(n, a, b, c, d, e)                                                                     \
    raw(__NR_##n, (long)(a), (long)(b), (long)(c), (long)(d), (long)(e), INTERNAL)
#define TRY(op)                                                                                    \
    do {                                                                                           \
        long err_ = (op);                                                                          \
        if (err_ < 0) return err_;                                                                 \
    } while (0)
static inline void *pages(size_t bytes, int flags) {
    long p = raw(__NR_mmap, 0, bytes, PROT_READ | PROT_WRITE, flags | MAP_ANONYMOUS, -1, 0);
    return p < 0 ? NULL : (void *)p;
}
static inline void release(void *p, size_t size) { call(munmap, p, size, 0, 0, 0); }
static inline void closefd(int fd) { call(close, fd, 0, 0, 0, 0); }
static inline int openfile(const char *p, int mode) {
    return call(openat, AT_FDCWD, p, mode | O_CLOEXEC, 0, 0);
}
void *memcpy(void *, const void *, size_t);
void *memset(void *, int, size_t);
size_t len(const char *);
bool equal(const char *, const char *);
const char *under(const char *s, const char *prefix);
int join(char *out, const char *a, const char *b);
char *decimal(char *end, unsigned n);
_Noreturn void fail(const char *message, long error);

struct config {
    char base[PATH], root[PATH], tmp[PATH], run[PATH], exe[PATH];
    word page;
    unsigned long l2s_dev;
    unsigned real_uid, real_gid, uid;
    bool nested, android, agent, models, share, window, game;
    char storage[PATH], role[PATH], runtime[PATH], state_dir[PATH], models_dir[PATH];
};
extern struct config cfg __attribute__((visibility("hidden")));

// Large scratch space is private to a trap, including when interrupted by
// another thread or a handler. Never allocate PATH sized buffers on a guest
// thread's signal stack.
struct scratch {
    char alias_a[PATH], alias_b[PATH];
    char guest[PATH], rest[PATH], link[PATH], a[PATH], b[PATH], aux[PATH];
    bool used_dcache;
};
int resolve(struct scratch *, int dir, const char *path, bool follow, char *out);
void dcache_invalidate(void);
bool non_l2s_check(uint64_t ino, int64_t ctime_sec, uint32_t ctime_nsec);
void non_l2s_record(uint64_t ino, int64_t ctime_sec, uint32_t ctime_nsec);
void non_l2s_invalidate(uint64_t ino);
int virtual_path(char *out, const char *host);
bool is_self_exe(const char *path);
int nested_root(const char *path);
void setup_paths(void);
void android_config(char **);
void supervise(void);
_Noreturn void probe(bool, char **);
void install_filter(bool inherited);
long reexec(const char *, char **, char **);

long change_links(struct scratch *, long, word *);
unsigned backing_count(const char *path);
unsigned descriptor_count(int fd);
