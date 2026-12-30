/* Exercise the packaged ARM64 helper in a disposable glibc Linux guest.
 * The test restricts only the calling thread and its future children. */
#define _GNU_SOURCE
#include <assert.h>
#include <errno.h>
#include <dlfcn.h>
#include <linux/filter.h>
#include <linux/futex.h>
#include <linux/seccomp.h>
#include <pthread.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifdef TEST_SHARED_CALLER
long query_list(struct robust_list_head **out, size_t *size) {
    return syscall(SYS_get_robust_list, 0, out, size);
}
#else
static long (*query)(struct robust_list_head **out, size_t *size);
static pthread_barrier_t barrier;
static struct robust_list_head *heads[2];
static int mode;

static void restrict_query(int error) {
    struct sock_filter rules[] = {
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_get_robust_list, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | error),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
    };
    struct sock_fprog filter = {.len = 4, .filter = rules};
    assert(prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) == 0);
    assert(prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &filter) == 0);
}

static void *exercise(void *arg) {
    struct robust_list_head **head = arg;
    size_t n = 0;
    assert(syscall(SYS_get_robust_list, 0, head, &n) == 0);
    assert(*head && n == 24 && (*head)->futex_offset == -32);
    pthread_barrier_wait(&barrier);
    assert(heads[0] != heads[1]);
    int error = mode == EPERM ? EPERM : ENOSYS;
    restrict_query(error);
    pthread_mutexattr_t attr;
    pthread_mutex_t held;
    assert(!pthread_mutexattr_init(&attr));
    assert(!pthread_mutexattr_setrobust(&attr, PTHREAD_MUTEX_ROBUST));
    assert(!pthread_mutex_init(&held, &attr));
    assert(!pthread_mutexattr_destroy(&attr));
    for (int i = 0; i < 3; i++) {
        if (i == 1)
            assert(!pthread_mutex_lock(&held));
        struct robust_list *before = (*head)->list.next;
        struct robust_list_head *out = NULL;
        size_t size = 0;
        errno = EBUSY;
        long result = query ? query(&out, &size) : syscall(SYS_get_robust_list, 0, &out, &size);
        if (!mode) {
            assert(result == 0 && out == *head && size == n && errno == EBUSY);
        } else {
            assert(result == -1 && errno == error && !out && !size);
        }
        assert((*head)->list.next == before && !(*head)->list_op_pending);
        if (i == 1)
            assert(!pthread_mutex_unlock(&held));
        assert(syscall(SYS_getpid) == getpid());
        assert(syscall(SYS_get_robust_list, gettid(), &out, &size) == -1 && errno == error);
    }
    assert(!pthread_mutex_destroy(&held));
    return NULL;
}

int main(int argc, char **argv) {
    assert(argc == 2 || argc == 3);
    if (argc == 3) {
        void *handle = dlopen(argv[2], RTLD_NOW);
        assert(handle);
        query = dlsym(handle, "query_list");
        assert(query);
    }
    mode = atoi(argv[1]);
    pthread_t t;
    assert(!pthread_barrier_init(&barrier, NULL, 2));
    assert(!pthread_create(&t, NULL, exercise, &heads[1]));
    exercise(&heads[0]);
    assert(!pthread_join(t, NULL));
    assert(!pthread_barrier_destroy(&barrier));
    printf("PASS %s robust-list mode=%d in two threads\n", argc == 3 ? argv[2] : argv[0], mode);
}
#endif
