/* Linux guest compatibility experiment. Give one Steam session private,
 * process-shared counting semaphores and memory on systems without SysV IPC.
 * Not a general ipc(7) implementation. The caller owns a fresh mode 0700
 * directory, retained until every Steam process in this session is gone. */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <linux/futex.h>
#include <pthread.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/mman.h>
#include <sys/sem.h>
#include <sys/shm.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>
#define SLOTS 1024
#define WIDTH 32
#define MAGIC 0x4f4d4932
#define MAXSIZE (256UL * 1024 * 1024)
typedef struct {
    int id;
    key_t key;
    unsigned n;
    unsigned seq;
    unsigned short v[WIDTH];
    int pid;
    unsigned waitneg[WIDTH], waitzero[WIDTH];
    struct {
        pid_t owner;
        short adjust[WIDTH];
    } undo[12];
} Sem;
typedef struct {
    int id;
    key_t key;
    size_t len;
    int removed;
    int creator;
} Mem;
typedef struct {
    int magic;
    pthread_mutex_t mutex;
    unsigned next;
    Sem sem[SLOTS];
    Mem mem[SLOTS];
} Store;
static Store *store;
static int dir = -1;
static pthread_once_t once = PTHREAD_ONCE_INIT;
static void start(void) {
    const char *d = getenv("OMDROID_STEAM_IPC");
    if (!d || *d != '/')
        return;
    dir = open(d, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_DIRECTORY);
    struct stat st;
    if (dir < 0 || fstat(dir, &st) || (st.st_mode & 077) != 0 || st.st_uid != geteuid())
        return;
    int fd = openat(dir, "state", O_CREAT | O_NOFOLLOW | O_RDWR | O_CLOEXEC, 0600);
    if (fd < 0)
        return;
    if (flock(fd, LOCK_EX) || fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_uid != geteuid() ||
        st.st_nlink != 1 || (st.st_mode & 077))
        goto done;
    if (!st.st_size && ftruncate(fd, sizeof(Store)))
        goto done;
    if (st.st_size && st.st_size != sizeof(Store))
        goto done;
    Store *s = mmap(NULL, sizeof(Store), PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (s == MAP_FAILED)
        goto done;
    if (!s->magic) {
        pthread_mutexattr_t a;
        if (pthread_mutexattr_init(&a) ||
            pthread_mutexattr_setpshared(&a, PTHREAD_PROCESS_SHARED) ||
            pthread_mutexattr_setrobust(&a, PTHREAD_MUTEX_ROBUST) ||
            pthread_mutex_init(&s->mutex, &a)) {
            munmap(s, sizeof(Store));
            goto done;
        }
        pthread_mutexattr_destroy(&a);
        s->magic = MAGIC;
    }
    if (s->magic == MAGIC)
        store = s;
    else
        munmap(s, sizeof(Store));
done:
    flock(fd, LOCK_UN);
    close(fd);
}
static int lock(void) {
    pthread_once(&once, start);
    if (!store) {
        errno = ENOSYS;
        return -1;
    }
    int e = pthread_mutex_lock(&store->mutex);
    if (e == EOWNERDEAD)
        e = pthread_mutex_consistent(&store->mutex);
    if (e) {
        errno = e;
        return -1;
    }
    return 0;
}
static int unlock(int r) {
    pthread_mutex_unlock(&store->mutex);
    return r;
}
static int fail(int e) {
    unlock(0);
    errno = e;
    return -1;
}
static void change(Sem *s) {
    s->seq++;
    syscall(SYS_futex, &s->seq, FUTEX_WAKE, INT_MAX, NULL, NULL, 0);
}
static void reap(Sem *s) {
    for (int j = 0; j < 12; j++) {
        pid_t t = s->undo[j].owner;
        if (t <= 0 || t == getpid() || kill(t, 0) == 0 || errno != ESRCH)
            continue;
        for (unsigned i = 0; i < s->n; i++) {
            int v = s->v[i] + s->undo[j].adjust[i];
            s->v[i] = v < 0 ? 0 : v > 32767 ? 32767 : v;
        }
        memset(&s->undo[j], 0, sizeof(s->undo[j]));
        change(s);
    }
}
static int makeid(int i) {
    store->next = (store->next + 1) % 1000000;
    return (int)((store->next + 1) * SLOTS + i);
}
int semget(key_t k, int n, int flags) {
    if (lock())
        return -1;
    if (n < 0 || n > WIDTH)
        return fail(EINVAL);
    int found = -1;
    for (int i = 0; i < SLOTS; i++) {
        Sem *s = store->sem + i;
        if (!s->id) {
            if (found < 0)
                found = i;
            continue;
        }
        if (k == IPC_PRIVATE || s->key != k)
            continue;
        if ((flags & IPC_CREAT) && (flags & IPC_EXCL))
            return fail(EEXIST);
        if ((unsigned)n > s->n)
            return fail(EINVAL);
        return unlock(s->id);
    }
    if (k != IPC_PRIVATE && !(flags & IPC_CREAT))
        return fail(ENOENT);
    if (!n)
        return fail(EINVAL);
    if (found < 0)
        return fail(ENOSPC);
    Sem *s = store->sem + found;
    unsigned seq = s->seq + 1;
    *s = (Sem){.key = k, .id = makeid(found), .n = n, .seq = seq};
    return unlock(s->id);
}
static Sem *findsem(int id) {
    if (id <= 0)
        return NULL;
    Sem *s = store->sem + id % SLOTS;
    if (s->id != id || s->n > WIDTH)
        return NULL;
    reap(s);
    return s;
}
int semctl(int id, int i, int cmd, ...) {
    if (lock())
        return -1;
    Sem *s = findsem(id);
    if (!s)
        return fail(EINVAL);
    if ((cmd == GETVAL || cmd == SETVAL || cmd == GETPID || cmd == GETNCNT || cmd == GETZCNT) &&
        (unsigned)i >= s->n)
        return fail(EINVAL);
    va_list ap;
    va_start(ap, cmd);
    uintptr_t arg = 0;
    if (cmd == SETVAL || cmd == GETALL || cmd == SETALL || cmd == IPC_STAT)
        arg = va_arg(ap, uintptr_t);
    va_end(ap);
    switch (cmd) {
    case GETVAL:
        return unlock(s->v[i]);
    case GETNCNT:
        return unlock(s->waitneg[i]);
    case GETZCNT:
        return unlock(s->waitzero[i]);
    case GETPID:
        return unlock(s->pid);
    case IPC_RMID:
        s->id = 0;
        break;
    case SETVAL:
        for (int j = 0; j < 12; j++)
            s->undo[j].adjust[i] = 0;
        if ((unsigned)arg > 32767u)
            return fail(ERANGE);
        s->v[i] = (unsigned short)arg;
        break;
    case SETALL:
        if (!arg)
            return fail(EFAULT);
        memset(s->undo, 0, sizeof(s->undo));
        memcpy(s->v, (void *)arg, s->n * sizeof(short));
        break;
    case GETALL:
        if (!arg)
            return fail(EFAULT);
        memcpy((void *)arg, s->v, s->n * sizeof(short));
        return unlock(0);
    case IPC_STAT: {
        if (!arg)
            return fail(EFAULT);
        struct semid_ds *ds = (void *)arg;
        *ds = (struct semid_ds){.sem_nsems = s->n};
        ds->sem_perm.mode = 0600;
        ds->sem_perm.uid = geteuid();
        ds->sem_perm.gid = getegid();
        return unlock(0);
    }
    default:
        dprintf(2, "IPC-CHECK unsupported control %d\n", cmd);
        return fail(ENOSYS);
    }
    s->pid = getpid();
    change(s);
    return unlock(0);
}
int semtimedop(int id, struct sembuf *ops, size_t count, const struct timespec *timeout) {
    if (!ops || !count || count > 500) {
        errno = EINVAL;
        return -1;
    }
    struct timespec until;
    if (timeout) {
        if (timeout->tv_sec < 0 || timeout->tv_nsec < 0 || timeout->tv_nsec >= 1000000000) {
            errno = EINVAL;
            return -1;
        }
        clock_gettime(CLOCK_MONOTONIC, &until);
        until.tv_nsec += timeout->tv_nsec;
        until.tv_sec += timeout->tv_sec + until.tv_nsec / 1000000000;
        until.tv_nsec %= 1000000000;
    }
    for (;;) {
        if (lock())
            return -1;
        Sem *s = findsem(id);
        if (!s)
            return fail(EIDRM);
        int delta[WIDTH] = {0};
        unsigned short a[WIDTH];
        memcpy(a, s->v, sizeof(a));
        size_t i;
        for (i = 0; i < count; i++) {
            unsigned idx = ops[i].sem_num;
            int val = ops[i].sem_op;
            if (idx >= s->n)
                return fail(EFBIG);
            if ((ops[i].sem_flg & SEM_UNDO) && val)
                delta[idx] -= val;
            if ((!val && a[idx]) || a[idx] + val < 0)
                break;
            if (a[idx] + val > 32767)
                return fail(ERANGE);
            a[idx] = (unsigned short)(a[idx] + val);
        }
        if (i == count) {
            int nz = 0;
            for (unsigned k = 0; k < s->n; k++)
                nz |= delta[k];
            if (nz) {
                int row = -1;
                for (int j = 0; j < 12; j++) {
                    if (s->undo[j].owner == getpid()) {
                        row = j;
                        break;
                    }
                    if (s->undo[j].owner == 0)
                        row = j;
                }
                if (row < 0)
                    return fail(ENOSPC);
                for (unsigned k = 0; k < s->n; k++)
                    if (abs(delta[k] + s->undo[row].adjust[k]) > 32767)
                        return fail(ERANGE);
                nz = 0;
                for (unsigned k = 0; k < s->n; k++) {
                    s->undo[row].adjust[k] += delta[k];
                    nz |= s->undo[row].adjust[k];
                }
                s->undo[row].owner = nz ? getpid() : 0;
            }
            memcpy(s->v, a, sizeof(a));
            s->pid = getpid();
            change(s);
            return unlock(0);
        }
        if (ops[i].sem_flg & IPC_NOWAIT)
            return fail(EAGAIN);
        unsigned seq = s->seq;
        unsigned *n = ops[i].sem_op ? &s->waitneg[ops[i].sem_num] : &s->waitzero[ops[i].sem_num];
        (*n)++;
        struct timespec next;
        clock_gettime(CLOCK_MONOTONIC, &next);
        next.tv_sec++;
        int last = timeout && (until.tv_sec < next.tv_sec ||
                               (until.tv_sec == next.tv_sec && until.tv_nsec < next.tv_nsec));
        unlock(0);
        int rc = syscall(SYS_futex, &s->seq, FUTEX_WAIT_BITSET, seq, last ? &until : &next, NULL,
                         FUTEX_BITSET_MATCH_ANY);
        int error = errno;
        if (lock())
            return -1;
        if (s->id != id)
            return fail(EIDRM);
        if (*n)
            (*n)--;
        unlock(0);
        if (rc < 0 && error != EAGAIN && !(error == ETIMEDOUT && !last)) {
            errno = error == ETIMEDOUT ? EAGAIN : error;
            return -1;
        }
    }
}
int semop(int id, struct sembuf *ops, size_t n) { return semtimedop(id, ops, n, NULL); }
static void memname(int id, char *name) { snprintf(name, 32, "mem-%d", id); }
int shmget(key_t k, size_t size, int flags) {
    if (lock())
        return -1;
    int found = -1;
    for (int i = 0; i < SLOTS; i++) {
        Mem *m = store->mem + i;
        if (!m->id) {
            if (found < 0)
                found = i;
            continue;
        }
        if (k == IPC_PRIVATE || m->key != k || m->removed)
            continue;
        if ((flags & IPC_CREAT) && (flags & IPC_EXCL))
            return fail(EEXIST);
        if (size > m->len)
            return fail(EINVAL);
        return unlock(m->id);
    }
    if (k != IPC_PRIVATE && !(flags & IPC_CREAT))
        return fail(ENOENT);
    if (!size || size > MAXSIZE)
        return fail(EINVAL);
    if (found < 0)
        return fail(ENOSPC);
    int id = makeid(found);
    char name[32];
    memname(id, name);
    int fd = openat(dir, name, O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC | O_RDWR, 0600);
    if (fd < 0)
        return fail(errno);
    if (ftruncate(fd, size)) {
        int e = errno;
        close(fd);
        unlinkat(dir, name, 0);
        return fail(e);
    }
    close(fd);
    store->mem[found] = (Mem){.id = id, .key = k, .len = size, .creator = getpid()};
    return unlock(id);
}
static Mem *findmem(int id) {
    if (id <= 0)
        return NULL;
    Mem *m = store->mem + id % SLOTS;
    return m->id == id && m->len <= MAXSIZE ? m : NULL;
}
static struct {
    void *p;
    size_t len;
} map[SLOTS];
void *shmat(int id, const void *hint, int flags) {
    if (lock())
        return (void *)-1;
    Mem *m = findmem(id);
    int err = EINVAL;
    if (!m || hint || (flags & ~SHM_RDONLY))
        goto bad;
    int idx = 0;
    while (idx < SLOTS && map[idx].p)
        idx++;
    if (idx == SLOTS) {
        err = EMFILE;
        goto bad;
    }
    char name[32];
    memname(id, name);
    int ro = flags & SHM_RDONLY;
    int fd = openat(dir, name, O_CLOEXEC | O_NOFOLLOW | (ro ? O_RDONLY : O_RDWR));
    if (fd < 0) {
        err = errno;
        goto bad;
    }
    void *addr = mmap(NULL, m->len, PROT_READ | (ro ? 0 : PROT_WRITE), MAP_SHARED, fd, 0);
    err = errno;
    close(fd);
    if (addr == MAP_FAILED)
        goto bad;
    map[idx].p = addr;
    map[idx].len = m->len;
    unlock(0);
    return addr;
bad:
    fail(err);
    return (void *)-1;
}
int shmdt(const void *addr) {
    if (lock())
        return -1;
    for (int i = 0; i < SLOTS; i++)
        if (addr && map[i].p == addr) {
            if (munmap(map[i].p, map[i].len))
                return fail(errno);
            map[i].p = NULL;
            return unlock(0);
        }
    return fail(EINVAL);
}
int shmctl(int id, int cmd, struct shmid_ds *ds) {
    if (lock())
        return -1;
    Mem *m = findmem(id);
    if (!m)
        return fail(EINVAL);
    if (cmd == IPC_RMID) {
        char name[32];
        memname(id, name);
        if (unlinkat(dir, name, 0))
            return fail(errno);
        m->id = 0;
        return unlock(0);
    }
    if (cmd != IPC_STAT)
        return fail(ENOSYS);
    if (!ds)
        return fail(EFAULT);
    *ds = (struct shmid_ds){.shm_segsz = m->len, .shm_cpid = m->creator};
    ds->shm_perm.mode = 0600;
    ds->shm_perm.uid = geteuid();
    ds->shm_perm.gid = getegid();
    return unlock(0);
}
