/* The ARM64 Steam client expects glibc's per-thread robust futex list.
 * Some Android guests have working robust pthread mutexes but no
 * get_robust_list(0). Use the calling thread's own glibc list only. */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <linux/futex.h>
#include <pthread.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <unistd.h>

#if !defined(__aarch64__) || !defined(__GLIBC__)
#error Requires the ARM64 glibc guest ABI
#endif

_Static_assert(offsetof(pthread_mutex_t, __data.__list.__next) == 32, "unexpected mutex layout");
_Static_assert(sizeof(struct robust_list_head) == 24, "unexpected robust list ABI");

static struct robust_list_head *self_head(void) {
    pthread_mutexattr_t attr;
    pthread_mutex_t probe;
    if (pthread_mutexattr_init(&attr))
        return NULL;
    int err = pthread_mutexattr_setrobust(&attr, PTHREAD_MUTEX_ROBUST);
    if (!err)
        err = pthread_mutex_init(&probe, &attr);
    pthread_mutexattr_destroy(&attr);
    if (err)
        return NULL;
    struct robust_list_head *head = NULL;
    if (!pthread_mutex_lock(&probe)) {
        /* glibc inserts the newly locked mutex at the front, so its
         * predecessor is the list head even when other mutexes are held. */
        struct robust_list_head *h = (void *)probe.__data.__list.__prev;
        if (h && h->list.next == (void *)&probe.__data.__list.__next && h->futex_offset == -32)
            head = h;
        pthread_mutex_unlock(&probe);
    }
    pthread_mutex_destroy(&probe);
    return head;
}

typedef long (*syscall_fn)(long, ...);
static syscall_fn next;
static void resolve(void) {
    next = (syscall_fn)dlsym(RTLD_NEXT, "syscall");
}
static pthread_once_t once = PTHREAD_ONCE_INIT;

/* Forward the six Linux argument registers on AArch64. No other pids,
 * permission errors or valid kernel results are handled here. */
long steam_syscall(long, long, long, long, long, long, long) __asm__("syscall");
long steam_syscall(long nr, long a, long b, long c, long d, long e, long f) {
    int saved = errno;
    pthread_once(&once, resolve);
    if (!next) {
        errno = ENOSYS;
        return -1;
    }
    long result = next(nr, a, b, c, d, e, f);
    if (nr != SYS_get_robust_list || a != 0 || result != -1 || errno != ENOSYS || !b || !c)
        return result;
    const char *name = program_invocation_short_name;
    if (!name || (strcmp(name, "steam") && strcmp(name, "steamwebhelper"))) {
        /* Proton loads Valve's native library in a Wine process. Match the
         * calling library so other code in that process remains unchanged. */
        Dl_info caller;
        if (!dladdr(__builtin_return_address(0), &caller) || !caller.dli_fname ||
            strcmp(basename(caller.dli_fname), "steamclient.so")) {
            errno = ENOSYS;
            return result;
        }
    }
    struct robust_list_head *head = self_head();
    if (!head) {
        errno = ENOSYS;
        return -1;
    }
    *(struct robust_list_head **)b = head;
    *(size_t *)c = sizeof(*head);
    errno = saved;
    return 0;
}
