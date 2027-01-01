#define _GNU_SOURCE
#include <stdint.h>
#include <stdio.h>
#include <errno.h>
#include <assert.h>
#include <unistd.h>
#include <pthread.h>
#include <sys/syscall.h>
#include <linux/futex.h>
#include <stdlib.h>
static pthread_barrier_t b;
static struct robust_list_head *heads[2];
static int fail;
static long raw(struct robust_list_head **p, size_t *n) {
    long ret;
    asm volatile("syscall"
                 : "=a"(ret)
                 : "a"((long)SYS_get_robust_list), "D"(0L), "S"(p), "d"(n)
                 : "rcx", "r11", "memory", "cc");
    return ret;
}
static void *check(void *id) {
    int i = (uintptr_t)id;
    struct robust_list_head *h = NULL, *other = NULL;
    size_t n = 0, m = 0;
    errno = EBUSY;
    long r = syscall(SYS_get_robust_list, 0, &h, &n);
    int er = errno;
    long z = raw(&other, &m);
    if (fail) {
        assert(r == -1 && er == fail && z == -fail && !h && !other && !n && !m);
        return NULL;
    }
    assert(!r && !z && h && h == other && n == 24 && n == m && h->futex_offset == -32);
    heads[i] = h;
    pthread_barrier_wait(&b);
    assert(heads[0] != heads[1]);
    struct robust_list *before = h->list.next;
    pthread_mutexattr_t attr;
    pthread_mutex_t held;
    assert(!pthread_mutexattr_init(&attr));
    assert(!pthread_mutexattr_setrobust(&attr, PTHREAD_MUTEX_ROBUST));
    assert(!pthread_mutex_init(&held, &attr));
    assert(!pthread_mutexattr_destroy(&attr));
    assert(!pthread_mutex_lock(&held));
    struct robust_list *during = h->list.next;
    assert(during != before);
    for (int j = 0; j != 3; ++j) {
        other = NULL;
        m = 0;
        assert(!syscall(SYS_get_robust_list, 0, &other, &m));
        assert(other == h && m == 24 && h->list.next == during && !h->list_op_pending);
    }
    assert(!pthread_mutex_unlock(&held));
    assert(!pthread_mutex_destroy(&held));
    assert(h->list.next == before);
    return NULL;
}
int main(int argc, char **argv) {
    assert(argc == 2);
    fail = atoi(argv[1]);
    pthread_t t;
    assert(!pthread_barrier_init(&b, NULL, 2));
    assert(!pthread_create(&t, NULL, check, (void *)1));
    check(NULL);
    assert(!pthread_join(t, NULL));
    printf("PASS x86-64 libc & direct syscall with two real pthreads expected-error=%d\n", fail);
    return 0;
}
