#include "native.h"
#include <linux/audit.h>
#include <linux/filter.h>
#include <linux/prctl.h>
#include <linux/seccomp.h>
#include <linux/un.h>
#include <asm/socket.h>

#define TAG 0x4f4d
#define OFFSET(f) offsetof(struct seccomp_data, f)
#define MAX_BPF 192
#define MAX_FIXUPS 128

enum {
    L_ALLOW = 0,
    L_TRAP,
    L_ENOSYS,
    L_LOW_TINY,
    L_LOW_HI,
    L_MID,
    L_HIGH,
    L_HIGH_2,
    L_PPOLL,
    L_UTIMENS,
    L_SIGACTION,
    L_SIGPROCMASK,
    L_SIGPROCMASK_HOW,
    L_GETSOCKOPT,
    L_COUNT,
};

struct bpf_builder {
    struct sock_filter insns[MAX_BPF];
    uint16_t len;
    int16_t labels[L_COUNT];
    struct {
        uint16_t idx;
        uint8_t target;
        uint8_t mode; // 0 = jf, 1 = jt, 2 = JA
    } fixups[MAX_FIXUPS];
    uint16_t nfix;
};

static void bpf_emit(struct bpf_builder *b, struct sock_filter insn) {
    if (b->len >= MAX_BPF) fail("bpf size", EINVAL);
    b->insns[b->len++] = insn;
}

static void bpf_mark(struct bpf_builder *b, uint8_t label) {
    b->labels[label] = (int16_t)b->len;
}

static void bpf_fix(struct bpf_builder *b, uint16_t op, uint32_t k, uint8_t target, uint8_t mode) {
    if (b->nfix >= MAX_FIXUPS) fail("bpf fixups", EINVAL);
    b->fixups[b->nfix].idx = b->len;
    b->fixups[b->nfix].target = target;
    b->fixups[b->nfix].mode = mode;
    b->nfix++;
    bpf_emit(b, (struct sock_filter)BPF_JUMP(op, k, 0, 0));
}

static void bpf_jeq(struct bpf_builder *b, uint32_t k, uint8_t label) {
    bpf_fix(b, BPF_JMP | BPF_JEQ | BPF_K, k, label, 1);
}
static void bpf_jne(struct bpf_builder *b, uint32_t k, uint8_t label) {
    bpf_fix(b, BPF_JMP | BPF_JEQ | BPF_K, k, label, 0);
}
static void bpf_jge(struct bpf_builder *b, uint32_t k, uint8_t label) {
    bpf_fix(b, BPF_JMP | BPF_JGE | BPF_K, k, label, 1);
}
static void bpf_jlt(struct bpf_builder *b, uint32_t k, uint8_t label) {
    bpf_fix(b, BPF_JMP | BPF_JGE | BPF_K, k, label, 0);
}
static void bpf_jle(struct bpf_builder *b, uint32_t k, uint8_t label) {
    bpf_fix(b, BPF_JMP | BPF_JGT | BPF_K, k, label, 0);
}
static void bpf_ja(struct bpf_builder *b, uint8_t label) {
    bpf_fix(b, BPF_JMP | BPF_JA, 0, label, 2);
}

static void build_filter(struct bpf_builder *b) {
    b->len = 0;
    b->nfix = 0;
    for (int i = 0; i < L_COUNT; i++)
        b->labels[i] = -1;

    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, OFFSET(arch)));
    bpf_emit(b, (struct sock_filter)BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, AUDIT_ARCH_AARCH64, 1, 0));
    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_KILL_PROCESS));

    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, OFFSET(args[5])));
    bpf_jeq(b, INTERNAL, L_ALLOW);

    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, OFFSET(nr)));

    // Bucket split keeps hot game/Wine/Turnip syscalls (futex, ioctl, read,
    // write, clock_gettime, rt_sigreturn, mmap, mprotect, ppoll(NULL)) to a
    // handful of comparisons instead of scanning every trapped syscall.
    bpf_jge(b, 133, L_MID);
    bpf_jge(b, 89, L_ALLOW); // 89..132: futex, nanosleep, clock_gettime, sched_yield, tgkill

    // Low bucket: 0..88
    bpf_jge(b, 73, L_LOW_HI);
    bpf_jge(b, 57, L_ALLOW); // 57..72: close, lseek, read, write, pread64, pwrite64
    bpf_jeq(b, __NR_ioctl, L_ALLOW);
    bpf_jeq(b, __NR_fcntl, L_ALLOW);
    bpf_jeq(b, __NR_epoll_pwait, L_ALLOW);
    bpf_jeq(b, __NR_openat, L_TRAP);
    bpf_jeq(b, __NR_faccessat, L_TRAP);
    bpf_jeq(b, __NR_chdir, L_TRAP);
    bpf_jeq(b, __NR_chroot, L_TRAP);
    bpf_jeq(b, __NR_fchmodat, L_TRAP);
    bpf_jeq(b, __NR_fchownat, L_TRAP);
    bpf_jeq(b, __NR_statfs, L_TRAP);
    bpf_jeq(b, __NR_truncate, L_TRAP);
    bpf_jlt(b, 33, L_LOW_TINY);
    bpf_jle(b, 38, L_TRAP); // 33..38: mknodat, mkdirat, unlinkat, symlinkat, linkat, renameat
    bpf_ja(b, L_ALLOW);

    bpf_mark(b, L_LOW_TINY); // 0..32
    bpf_jeq(b, __NR_getcwd, L_TRAP);
    bpf_jeq(b, __NR_inotify_add_watch, L_TRAP);
    bpf_jeq(b, __NR_setxattr, L_TRAP);
    bpf_jeq(b, __NR_lsetxattr, L_TRAP);
    bpf_jeq(b, __NR_getxattr, L_TRAP);
    bpf_jeq(b, __NR_lgetxattr, L_TRAP);
    bpf_jeq(b, __NR_listxattr, L_TRAP);
    bpf_jeq(b, __NR_llistxattr, L_TRAP);
    bpf_jeq(b, __NR_removexattr, L_TRAP);
    bpf_jeq(b, __NR_lremovexattr, L_TRAP);
    bpf_ja(b, L_ALLOW);

    bpf_mark(b, L_LOW_HI); // 73..88
    bpf_jeq(b, __NR_ppoll, L_PPOLL);
    bpf_jeq(b, __NR_utimensat, L_UTIMENS);
    bpf_jlt(b, 78, L_ALLOW);
    bpf_jle(b, 80, L_TRAP); // 78..80: readlinkat, newfstatat, fstat
    bpf_ja(b, L_ALLOW);

    bpf_mark(b, L_MID); // 133..199
    bpf_jge(b, 200, L_HIGH);
    bpf_jeq(b, __NR_rt_sigprocmask, L_SIGPROCMASK);
    bpf_jeq(b, __NR_rt_sigaction, L_SIGACTION);
    bpf_jeq(b, __NR_rt_sigsuspend, L_TRAP);
    bpf_jlt(b, 143, L_ALLOW); // 136..142: rt_sigreturn
    bpf_jle(b, 150, L_TRAP); // 143..150: set/get *uid/*gid family
    bpf_jeq(b, __NR_getgroups, L_TRAP);
    bpf_jlt(b, 174, L_ALLOW); // 151..173: getpid
    bpf_jle(b, 177, L_TRAP); // 174..177: getuid, geteuid, getgid, getegid
    bpf_ja(b, L_ALLOW);

    bpf_mark(b, L_HIGH); // 200+
    bpf_jge(b, 222, L_HIGH_2);
    bpf_jeq(b, __NR_getsockopt, L_GETSOCKOPT);
    bpf_jeq(b, __NR_bind, L_TRAP);
    bpf_jeq(b, __NR_connect, L_TRAP);
    bpf_jeq(b, __NR_execve, L_TRAP);
    bpf_ja(b, L_ALLOW); // sendmsg, recvmsg, munmap

    bpf_mark(b, L_HIGH_2); // 222+
    bpf_jlt(b, 276, L_ALLOW); // 222..275: mmap, mprotect, madvise, accept4
    bpf_jeq(b, __NR_renameat2, L_TRAP);
    bpf_jeq(b, __NR_execveat, L_ENOSYS);
    bpf_jeq(b, __NR_statx, L_TRAP);
    // CLONE_CLEAR_SIGHAND would discard the handler before posix_spawn
    // reaches exec. Ask libc to use its ordinary clone fallback.
    bpf_jeq(b, __NR_clone3, L_ENOSYS);
    bpf_jeq(b, __NR_openat2, L_ENOSYS);
    bpf_jeq(b, __NR_faccessat2, L_TRAP);
    bpf_ja(b, L_ALLOW);

    // Only trap ppoll when a non-NULL sigmask is supplied (must not block SIGSYS).
    bpf_mark(b, L_PPOLL);
    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, OFFSET(args[3])));
    bpf_jne(b, 0, L_TRAP);
    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, OFFSET(args[3]) + 4));
    bpf_jne(b, 0, L_TRAP);
    bpf_ja(b, L_ALLOW);

    // Allow futimens (utimensat with NULL pathname) directly.
    bpf_mark(b, L_UTIMENS);
    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, OFFSET(args[1])));
    bpf_jne(b, 0, L_TRAP);
    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, OFFSET(args[1]) + 4));
    bpf_jne(b, 0, L_TRAP);
    bpf_ja(b, L_ALLOW);

    // Allow querying non-SIGSYS dispositions without trapping.
    bpf_mark(b, L_SIGACTION);
    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, OFFSET(args[0])));
    bpf_jeq(b, SIGSYS, L_TRAP);
    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, OFFSET(args[1])));
    bpf_jne(b, 0, L_TRAP);
    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, OFFSET(args[1]) + 4));
    bpf_jne(b, 0, L_TRAP);
    bpf_ja(b, L_ALLOW);

    // Allow mask queries (set == NULL) and SIG_UNBLOCK directly; neither can block SIGSYS.
    bpf_mark(b, L_SIGPROCMASK);
    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, OFFSET(args[1])));
    bpf_jne(b, 0, L_SIGPROCMASK_HOW);
    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, OFFSET(args[1]) + 4));
    bpf_jeq(b, 0, L_ALLOW);
    bpf_mark(b, L_SIGPROCMASK_HOW);
    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, OFFSET(args[0])));
    bpf_jne(b, SIG_UNBLOCK, L_TRAP);
    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, OFFSET(args[0]) + 4));
    bpf_jeq(b, 0, L_ALLOW);
    bpf_ja(b, L_TRAP);

    // Only trap getsockopt for SOL_SOCKET / SO_PEERCRED.
    bpf_mark(b, L_GETSOCKOPT);
    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, OFFSET(args[1])));
    bpf_jne(b, SOL_SOCKET, L_ALLOW);
    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, OFFSET(args[2])));
    bpf_jeq(b, SO_PEERCRED, L_TRAP);
    bpf_ja(b, L_ALLOW);

    bpf_mark(b, L_ALLOW);
    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW));
    bpf_mark(b, L_TRAP);
    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRAP | TAG));
    bpf_mark(b, L_ENOSYS);
    bpf_emit(b, (struct sock_filter)BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | ENOSYS));

    for (uint16_t i = 0; i < b->nfix; i++) {
        int16_t target = b->labels[b->fixups[i].target];
        uint16_t idx = b->fixups[i].idx;
        if (target <= (int16_t)idx) fail("bpf target", EINVAL);
        uint32_t delta = (uint32_t)(target - idx - 1);
        if (b->fixups[i].mode == 2) {
            b->insns[idx].k = delta;
        } else {
            if (delta > 255) fail("bpf range", EINVAL);
            if (b->fixups[i].mode == 1)
                b->insns[idx].jt = (uint8_t)delta;
            else
                b->insns[idx].jf = (uint8_t)delta;
        }
    }
}

static long invoke(long nr, word *a) {
    return raw(nr, a[0], a[1], a[2], a[3], a[4], INTERNAL);
}

static long local_socket(struct scratch *s, long nr, word *a) {
    struct sockaddr_un *address = (void *)a[1];
    size_t n = (unsigned)a[2], offset = offsetof(struct sockaddr_un, sun_path);
    if (!address || n <= offset || address->sun_family != 1 || !address->sun_path[0])
        return invoke(nr, a);
    if (n > sizeof(*address)) return -EINVAL;
    memcpy(s->b, address->sun_path, n - offset);
    s->b[n - offset] = 0;
    TRY(resolve(s, AT_FDCWD, s->b, nr == __NR_connect, s->a));
    struct sockaddr_un mapped = {.sun_family = 1};
    const char *path = s->a;
    int fd = -1;
    if (len(path) >= sizeof(mapped.sun_path)) {
        // The expanded Android path may be longer than sun_path. Pin its
        // parent only for the duration of bind/connect.
        char *leaf = s->a + len(s->a);
        while (leaf > s->a && leaf[-1] != '/')
            leaf--;
        if (leaf <= s->a || !*leaf) return -ENAMETOOLONG;
        leaf[-1] = 0;
        fd = openfile(s->a, O_PATH | O_DIRECTORY);
        if (fd < 0) return fd;
        char number[24];
        join(s->b, "/proc/self/fd/", decimal(number + sizeof(number), fd));
        join(s->b, s->b, "/");
        if (join(s->b, s->b, leaf) < 0 || len(s->b) >= sizeof(mapped.sun_path)) {
            closefd(fd);
            return -ENAMETOOLONG;
        }
        path = s->b;
    }
    size_t size = len(path) + 1;
    memcpy(mapped.sun_path, path, size);
    long result = raw(nr, a[0], (word)&mapped, offset + size, 0, 0, INTERNAL);
    if (fd >= 0) closefd(fd);
    return result;
}

static long get_link(struct scratch *s, word *a) {
    TRY(resolve(s, a[0], (void *)a[1], false, s->a));
    if (!a[3]) return -EINVAL;
    long n = call(readlinkat, a[0], s->a, s->b, PATH, 0);
    if (n < 0) return n;
    if (n >= PATH) return -ENAMETOOLONG;
    s->b[n] = 0;
    const char *result = s->b;
    if (is_self_exe(s->a)) {
        TRY(virtual_path(s->aux, cfg.exe));
        result = s->aux;
    } else if (under(s->a, "/proc") && virtual_path(s->aux, s->b) == 0)
        result = s->aux;
    size_t size = len(result);
    if (size > a[3]) size = a[3];
    memcpy((void *)a[2], result, size);
    return size;
}

static void owner(unsigned *uid, unsigned *gid) {
    if (*uid == cfg.real_uid) *uid = cfg.uid;
    if (*gid == cfg.real_gid) *gid = cfg.uid;
}

static inline unsigned long encode_dev(uint32_t major, uint32_t minor) {
    return ((unsigned long)(minor & 0xffu)) |
           (((unsigned long)(major & 0xfffu)) << 8) |
           (((unsigned long)(minor & ~0xffu)) << 12) |
           (((unsigned long)(major & ~0xfffu)) << 32);
}

static unsigned cached_descriptor_count(int fd, uint64_t ino, int64_t ctime_sec,
                                        uint32_t ctime_nsec) {
    if (non_l2s_check(ino, ctime_sec, ctime_nsec)) return 0;
    unsigned links = descriptor_count(fd);
    if (!links) non_l2s_record(ino, ctime_sec, ctime_nsec);
    return links;
}

static long translate(long nr, word *a, struct scratch *s) {
    if (cfg.android && !cfg.nested &&
        (nr == __NR_linkat || nr == __NR_unlinkat || nr == __NR_renameat || nr == __NR_renameat2))
        return change_links(s, nr, a);
    bool follow = true;
    int pos = 1;
    int dir = a[0];
    switch (nr) {
    case __NR_bind:
    case __NR_connect:
        return local_socket(s, nr, a);
    case __NR_readlinkat:
        return get_link(s, a);
    case __NR_getcwd: {
        TRY(call(getcwd, s->a, PATH, 0, 0, 0));
        TRY(virtual_path(s->b, s->a));
        size_t size = len(s->b) + 1;
        if (size > a[1]) return -ERANGE;
        memcpy((void *)a[0], s->b, size);
        return size;
    }
    case __NR_chroot:
        TRY(resolve(s, AT_FDCWD, (void *)a[0], true, s->a));
        return nested_root(s->a);
    case __NR_chdir:
    case __NR_truncate:
    case __NR_statfs:
    case __NR_getxattr:
    case __NR_listxattr:
    case __NR_setxattr:
    case __NR_removexattr:
    case __NR_lgetxattr:
    case __NR_llistxattr:
    case __NR_lsetxattr:
    case __NR_lremovexattr:
        pos = 0;
        dir = AT_FDCWD;
        follow = nr != __NR_lgetxattr && nr != __NR_llistxattr && nr != __NR_lsetxattr &&
                 nr != __NR_lremovexattr;
        break;
    case __NR_inotify_add_watch:
        dir = AT_FDCWD;
        follow = !(a[2] & 0x02000000);
        break;
    case __NR_unlinkat:
    case __NR_mkdirat:
    case __NR_mknodat:
        follow = false;
        break;
    case __NR_openat:
        follow = !(a[2] & O_NOFOLLOW) && (a[2] & (O_CREAT | O_EXCL)) != (O_CREAT | O_EXCL);
        break;
    case __NR_newfstatat:
    case __NR_faccessat2:
        follow = !(a[3] & AT_SYMLINK_NOFOLLOW);
        break;
    case __NR_statx:
        follow = !(a[2] & AT_SYMLINK_NOFOLLOW);
        break;
    case __NR_fchownat:
        follow = !(a[4] & AT_SYMLINK_NOFOLLOW);
        break;
    case __NR_utimensat:
        if (!a[1]) return invoke(nr, a);
        follow = !(a[3] & AT_SYMLINK_NOFOLLOW);
        break;
    case __NR_symlinkat:
        pos = 2;
        dir = a[1];
        follow = false;
        break;
    case __NR_linkat:
    case __NR_renameat:
    case __NR_renameat2:
        TRY(resolve(s, a[2], (void *)a[3], false, s->b));
        if (backing_count(s->b)) return -EROFS;
        a[3] = (word)s->b;
        follow = nr == __NR_linkat && (a[4] & AT_SYMLINK_FOLLOW);
        break;
    case __NR_faccessat:
    case __NR_fchmodat:
        break;
    default:
        return -ENOSYS;
    }
    word orig_path = a[pos];
    bool retried = false;
    bool two_path = nr == __NR_linkat || nr == __NR_renameat || nr == __NR_renameat2;
retry_path:
    TRY(resolve(s, dir, (void *)orig_path, follow, s->a));
    unsigned links = backing_count(s->a);
    if (links && !cfg.android) {
        switch (nr) {
        case __NR_statx:
        case __NR_newfstatat:
        case __NR_faccessat:
        case __NR_faccessat2:
            break;
        case __NR_openat:
            if (a[2] & (O_WRONLY | O_RDWR | O_TRUNC | O_CREAT)) return -EROFS;
            break;
        default:
            return -EROFS;
        }
    }
    a[pos] = (word)s->a;
    long r = invoke(nr, a);
    if (r == -ENOTDIR && s->used_dcache && !retried && !two_path) {
        retried = true;
        dcache_invalidate();
        goto retry_path;
    }
    if (nr == __NR_unlinkat || nr == __NR_symlinkat || nr == __NR_renameat || nr == __NR_renameat2)
        dcache_invalidate();
    if (r == 0 && nr == __NR_newfstatat) {
        struct stat *st = (void *)a[2];
        owner(&st->st_uid, &st->st_gid);
        if (!s->a[0]) {
            if (S_ISREG(st->st_mode) && st->st_nlink == 1 && st->st_dev == cfg.l2s_dev)
                links = cached_descriptor_count(dir, st->st_ino, st->st_ctime,
                                                (uint32_t)st->st_ctime_nsec);
        } else if (!links && S_ISREG(st->st_mode) && st->st_nlink == 1 &&
                   st->st_dev == cfg.l2s_dev) {
            non_l2s_record(st->st_ino, st->st_ctime, (uint32_t)st->st_ctime_nsec);
        }
        if (links) st->st_nlink = links;
    }
    if (r == 0 && nr == __NR_statx) {
        struct statx *st = (void *)a[4];
        owner(&st->stx_uid, &st->stx_gid);
        bool reg_l2s_dev = (st->stx_mask & (STATX_TYPE | STATX_NLINK | STATX_INO | STATX_CTIME)) ==
                               (STATX_TYPE | STATX_NLINK | STATX_INO | STATX_CTIME) &&
                           S_ISREG(st->stx_mode) && st->stx_nlink == 1 &&
                           encode_dev(st->stx_dev_major, st->stx_dev_minor) == cfg.l2s_dev;
        if (!s->a[0]) {
            if (reg_l2s_dev) {
                links = cached_descriptor_count(dir, st->stx_ino, st->stx_ctime.tv_sec,
                                                st->stx_ctime.tv_nsec);
            } else if ((st->stx_mask & STATX_NLINK) && st->stx_nlink == 1 &&
                       encode_dev(st->stx_dev_major, st->stx_dev_minor) == cfg.l2s_dev &&
                       (!(st->stx_mask & STATX_TYPE) || S_ISREG(st->stx_mode))) {
                links = descriptor_count(dir);
            }
        } else if (!links && reg_l2s_dev) {
            non_l2s_record(st->stx_ino, st->stx_ctime.tv_sec, st->stx_ctime.tv_nsec);
        }
        if (links) st->stx_nlink = links;
    }
    return r;
}

// Keep the translation signal available even in glibc's posix_spawn child.
// A mask change has to survive sigreturn, so update the saved context.
static long signals(long nr, word *a, struct ucontext *u) {
    if (a[3] != sizeof(word)) return -EINVAL;
    if (nr == __NR_rt_sigprocmask) {
        word old = u->uc_sigmask.sig[0];
        if (a[1]) {
            word set = *(word *)a[1], next;
            switch (a[0]) {
            case SIG_BLOCK:
                next = old | set;
                break;
            case SIG_UNBLOCK:
                next = old & ~set;
                break;
            case SIG_SETMASK:
                next = set;
                break;
            default:
                return -EINVAL;
            }
            const word unkillable = SYS_BIT | (1UL << (SIGKILL - 1)) | (1UL << (SIGSTOP - 1));
            u->uc_sigmask.sig[0] = next & ~unkillable;
        }
        if (a[2]) *(word *)a[2] = old;
        return 0;
    }
    if (a[0] == SIGSYS) {
        if (a[2]) memset((void *)a[2], 0, sizeof(struct __kernel_sigaction));
        return 0;
    }
    struct __kernel_sigaction copy;
    if (a[1]) {
        copy = *(struct __kernel_sigaction *)a[1];
        copy.sa_mask.sig[0] &= ~SYS_BIT;
        a[1] = (word)&copy;
    }
    return invoke(nr, a);
}

// Reuse a bounded set of private buffers. Concurrent and reentrant
// calls spill to anonymous memory. Never retain a slot across vfork/exec.
// 32 slots cover multithreaded Wine/FEX games without taking mmap_lock.
#define POOL_SLOTS 32
static uint32_t pool_mask;
static struct scratch pool[POOL_SLOTS];

static int acquire_slot(void) {
    uint32_t m = __atomic_load_n(&pool_mask, __ATOMIC_RELAXED);
    while (m != ~0u) {
        unsigned i = (unsigned)__builtin_ctz(~m);
        if (__atomic_compare_exchange_n(&pool_mask, &m, m | (1u << i), true, __ATOMIC_ACQUIRE,
                                        __ATOMIC_RELAXED))
            return (int)i;
    }
    return -1;
}

static void release_slot(int i) {
    __atomic_fetch_and(&pool_mask, ~(1u << (unsigned)i), __ATOMIC_RELEASE);
}

static long translate_call(long nr, word *a) {
    if (nr == __NR_execve) return reexec((void *)a[0], (void *)a[1], (void *)a[2]);
    int slot = acquire_slot();
    if (slot >= 0) {
        long result = translate(nr, a, &pool[slot]);
        release_slot(slot);
        return result;
    }
    struct scratch *s = pages(sizeof(*s), MAP_PRIVATE);
    if (!s) return -ENOMEM;
    long result = translate(nr, a, s);
    release(s, sizeof(*s));
    return result;
}

static void handle_android_denial(struct ucontext *u) {
    long syscall_nr = u->uc_mcontext.regs[8];
    // Android 17's outer seccomp denies legacy accept(2) while allowing accept4(2).
    if (syscall_nr == __NR_accept) {
        u->uc_mcontext.regs[0] = raw(__NR_accept4, u->uc_mcontext.regs[0], u->uc_mcontext.regs[1],
                                     u->uc_mcontext.regs[2], 0, 0, INTERNAL);
        return;
    }
    if (// This GE build uses 374 for its optional write-watch probe.
        // ARM64 Linux has no such entry. Tell Wine it is unavailable.
        (syscall_nr == 374 && u->uc_mcontext.regs[0] == 0x80801) ||
        syscall_nr == __NR_futex_waitv || syscall_nr == __NR_set_robust_list ||
        syscall_nr == __NR_rseq ||
        // Android has no SysV IPC. Xwayland and Steam must see ENOSYS cleanly.
        syscall_nr == __NR_semget || syscall_nr == __NR_semop ||
        syscall_nr == __NR_semctl || syscall_nr == __NR_semtimedop ||
        syscall_nr == __NR_shmget || syscall_nr == __NR_shmat ||
        syscall_nr == __NR_shmctl || syscall_nr == __NR_shmdt ||
        syscall_nr == __NR_msgget || syscall_nr == __NR_msgsnd ||
        syscall_nr == __NR_msgrcv || syscall_nr == __NR_msgctl ||
        (syscall_nr == __NR_get_robust_list && !u->uc_mcontext.regs[0])) {
        u->uc_mcontext.regs[0] = -ENOSYS;
        return;
    }
    // Retain Android's denial, log the first few unseen numbers, and let the caller fall back.
    static unsigned notes;
    if (__atomic_fetch_add(&notes, 1, __ATOMIC_RELAXED) < 8) {
        char buf[24];
        char *n = decimal(buf + sizeof(buf), syscall_nr);
        const char *msg = "omdroid-native: unavailable ";
        call(write, 2, msg, len(msg), 0, 0);
        call(write, 2, n, len(n), 0, 0);
        call(write, 2, "\n", 1, 0, 0);
    }
    u->uc_mcontext.regs[0] = -ENOSYS;
}

static void trap(int signo, int *info, struct ucontext *u) {
    if (__builtin_expect(signo != SIGSYS || info[1] != TAG || info[2] != 1, 0)) {
        if (cfg.android && signo == SIGSYS && info[1] == 0 && info[2] == 1) {
            handle_android_denial(u);
            return;
        }
        fail("foreign SIGSYS at system call", u->uc_mcontext.regs[8]);
    }
    word a[5];
    a[0] = u->uc_mcontext.regs[0];
    a[1] = u->uc_mcontext.regs[1];
    a[2] = u->uc_mcontext.regs[2];
    a[3] = u->uc_mcontext.regs[3];
    a[4] = u->uc_mcontext.regs[4];
    long nr = u->uc_mcontext.regs[8], r;
    switch (nr) {
    case __NR_rt_sigprocmask:
    case __NR_rt_sigaction:
        r = signals(nr, a, u);
        break;
    case __NR_rt_sigsuspend:
        if (!a[0]) {
            r = -EFAULT;
        } else if (a[1] != sizeof(word)) {
            r = -EINVAL;
        } else {
            // Keep SIGSYS unblocked while suspended so signal handlers (e.g.
            // Mono/Boehm GC or Box64) can execute translated syscalls safely.
            word mask = *(word *)a[0] & ~SYS_BIT;
            r = raw(__NR_rt_sigsuspend, (word)&mask, sizeof(word), 0, 0, 0, INTERNAL);
        }
        break;
    case __NR_ppoll:
        if (a[3]) {
            if (a[4] != sizeof(word)) {
                r = -EINVAL;
            } else {
                word mask = *(word *)a[3] & ~SYS_BIT;
                r = raw(__NR_ppoll, a[0], a[1], a[2], (word)&mask, sizeof(word), INTERNAL);
            }
        } else {
            r = invoke(nr, a);
        }
        break;
    case __NR_fstat: {
        r = invoke(nr, a);
        struct stat *st = (void *)a[1];
        if (!r) {
            owner(&st->st_uid, &st->st_gid);
            if (S_ISREG(st->st_mode) && st->st_nlink == 1 && st->st_dev == cfg.l2s_dev) {
                unsigned links = cached_descriptor_count(a[0], st->st_ino, st->st_ctime,
                                                         (uint32_t)st->st_ctime_nsec);
                if (links) st->st_nlink = links;
            }
        }
        break;
    }
    case __NR_getuid:
    case __NR_geteuid:
    case __NR_getgid:
    case __NR_getegid:
        r = cfg.uid;
        break;
    // Xwayland drops privileges before starting xkbcomp. A guest can
    // reaffirm its current identity, never change the Android credentials.
    case __NR_setuid:
    case __NR_setgid:
        r = (unsigned)a[0] == cfg.uid ? 0 : -EPERM;
        break;
    case __NR_setreuid:
    case __NR_setregid:
    case __NR_setresuid:
    case __NR_setresgid:
        r = 0;
        for (int i = 0; i < (nr == __NR_setresuid || nr == __NR_setresgid ? 3 : 2); i++)
            if ((unsigned)a[i] != cfg.uid && (int)a[i] != -1) r = -EPERM;
        break;
    case __NR_getresuid:
    case __NR_getresgid:
        r = invoke(nr, a);
        if (!r)
            for (int i = 0; i < 3; i++)
                *(unsigned *)a[i] = cfg.uid;
        break;
    case __NR_getgroups:
        r = invoke(nr, a);
        if (a[0] && r > 0)
            for (long i = 0; i < r; i++) {
                unsigned *gid = (unsigned *)a[1] + i;
                if (*gid == cfg.real_gid) *gid = cfg.uid;
            }
        break;
    case __NR_getsockopt: {
        // D-Bus compares its user with the Unix peer. The root broker
        // always sees kernel credentials, including the app's real UID.
        unsigned room = a[4] && a[1] == SOL_SOCKET && a[2] == SO_PEERCRED ? *(unsigned *)a[4] : 0;
        r = invoke(nr, a);
        if (!r && cfg.uid && room >= 12 && *(unsigned *)a[4] >= 12) {
            unsigned *cred = (unsigned *)a[3];
            owner(&cred[1], &cred[2]);
        }
        break;
    }
    default:
        r = translate_call(nr, a);
        break;
    }
    u->uc_mcontext.regs[0] = r;
}

void install_filter(bool inherited) {
    struct __kernel_sigaction action = {0};
    action.sa_handler = (__sighandler_t)trap;
    action.sa_flags = SA_SIGINFO | SA_RESTART | SA_NODEFER;
    word mask = SYS_BIT;
    if (call(rt_sigaction, SIGSYS, &action, 0, sizeof(word), 0) < 0 ||
        call(rt_sigprocmask, SIG_UNBLOCK, &mask, 0, sizeof(word), 0) < 0)
        fail("SIGSYS setup", EPERM);
    if (inherited) {
        if (raw(__NR_getuid, 0, 0, 0, 0, 0, 0) != cfg.uid) fail("missing inherited filter", EPERM);
        return;
    }
    struct bpf_builder b;
    build_filter(&b);
    struct sock_fprog program;
    program.len = b.len;
    program.filter = b.insns;
    if (call(prctl, PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) < 0 ||
        call(prctl, PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &program, 0, 0) < 0)
        fail("filter unavailable", EPERM);
}
