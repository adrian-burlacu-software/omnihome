#include "native.h"
#include <linux/prctl.h>

// Android owns this process. Keep forked helpers (even setsid daemons)
// attached until the session ends. Never signal by name or external group.

struct linux_dirent64 {
    uint64_t inode, offset;
    unsigned short size;
    unsigned char type;
    char name[];
};

static int number(const char *s) {
    int value = 0;
    while (*s >= '0' && *s <= '9' && value < 10000000)
        value = value * 10 + *s++ - '0';
    return value;
}

static void end_children(int signal) {
    int parent = call(getpid, 0, 0, 0, 0, 0);
    int proc = openfile("/proc", O_RDONLY | O_DIRECTORY);
    if (proc < 0) fail("process list", proc);
    char buf[4096] __attribute__((aligned(8)));
    long size;
    while ((size = call(getdents64, proc, buf, sizeof(buf), 0, 0)) > 0) {
        for (long i = 0; i < size;) {
            struct linux_dirent64 *entry = (void *)(buf + i);
            i += entry->size;
            int pid = number(entry->name);
            if (pid < 2 || pid == parent) continue;
            char name[PATH], data[256];
            if (join(name, entry->name, "/stat") < 0) continue;
            int fd = call(openat, proc, name, O_RDONLY | O_CLOEXEC, 0, 0);
            if (fd < 0) continue;
            int n = call(read, fd, data, sizeof(data) - 1, 0, 0);
            closefd(fd);
            if (n <= 0) continue;
            data[n] = 0;
            while (n && data[n] != ')')
                n--;
            // A direct child cannot have its PID reused until we reap it.
            if (n && data[n + 1] == ' ' && data[n + 2] && data[n + 3] == ' ' &&
                number(data + n + 4) == parent)
                call(kill, pid, signal, 0, 0, 0);
        }
    }
    closefd(proc);
}

void supervise(void) {
    word mask = (1UL << (SIGCHLD - 1)) | (1UL << (SIGTERM - 1)) | (1UL << (SIGHUP - 1));
    word old;
    if (call(rt_sigprocmask, SIG_BLOCK, &mask, &old, sizeof(word), 0) < 0 ||
        call(prctl, PR_SET_CHILD_SUBREAPER, 1, 0, 0, 0) < 0)
        fail("session supervision", EPERM);
    int parent = call(getppid, 0, 0, 0, 0, 0);
    if (parent <= 1) fail("session parent", ESRCH);
    int child = call(clone, SIGCHLD, 0, 0, 0, 0);
    if (child < 0) fail("session fork", child);
    if (!child) {
        call(rt_sigprocmask, SIG_SETMASK, &old, 0, sizeof(word), 0);
        return;
    }
    // PR_SET_PDEATHSIG follows the creating *thread*. A short-lived
    // Android worker can exit while its service still owns the session.
    // Observe the parent process instead. Blocking signals around wait4
    // also removes the lost-stop race between checking and sleeping.
    int status = 0, stopping = 0;
    for (;;) {
        int r = call(wait4, -1, &status, 1, 0, 0);
        if (r == child) break;
        if (r > 0 || r == -EINTR) continue;
        if (r < 0) fail("session wait", r);
        long timeout[] = {2, 0};
        int sig = call(rt_sigtimedwait, &mask, 0, timeout, sizeof(word), 0);
        if (sig == SIGTERM || sig == SIGHUP || call(getppid, 0, 0, 0, 0, 0) != parent) {
            stopping = sig == SIGHUP ? SIGHUP : SIGTERM;
            break;
        }
        if (sig < 0 && sig != -EAGAIN && sig != -EINTR) {
            stopping = SIGTERM;
            break;
        }
    }
    int exit = stopping ? 128 + stopping : (status & 127) ? 128 + (status & 127) : status >> 8;
    for (int i = 0; i < 120; i++) {
        int r;
        do {
            r = call(wait4, -1, &status, 1, 0, 0);
        } while (r > 0 || r == -EINTR);
        if (r == -ECHILD) call(exit_group, exit, 0, 0, 0, 0);
        if (!i || i >= 20) end_children(i >= 20 ? SIGKILL : SIGTERM);
        long delay[] = {0, 20000000};
        call(nanosleep, delay, 0, 0, 0, 0);
    }
    fail("session cleanup incomplete", EBUSY);
}
