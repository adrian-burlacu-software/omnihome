#include "native.h"
#include <linux/fs.h>

// Only the private Native root admits changes. Keep the two-level PRoot
// representation, since Android app storage may reject real linkat(2).
// Each operation holds an exclusive directory lock through resolution.
// Use a dirfd for all backing entries and never overwrite a preexisting one.
static const char *leaf(const char *path) {
    const char *name = path;
    while (*path)
        if (*path++ == '/') name = path;
    return name;
}
static int exchange(int fd, const char *file, const char *path) {
    return call(renameat2, fd, file, AT_FDCWD, path, RENAME_EXCHANGE);
}
static int new_pair(int fd, struct scratch *s) {
    struct stat st;
    TRY(call(newfstatat, AT_FDCWD, s->a, &st, AT_SYMLINK_NOFOLLOW, 0));
    if (!S_ISREG(st.st_mode) || st.st_uid != cfg.real_uid || st.st_nlink != 1) return -EPERM;
    char number[24];
    unsigned id;
    if (call(getrandom, &id, sizeof(id), 0, 0, 0) != sizeof(id)) return -EIO;
    TRY(join(s->link, cfg.root, "/.l2s/.l2s.native"));
    TRY(join(s->link, s->link, decimal(number + sizeof(number), id)));
    TRY(join(s->link, s->link, "0000"));
    TRY(join(s->rest, s->link, ".0002"));
    const char *middle = leaf(s->link), *data = leaf(s->rest);
    TRY(call(symlinkat, s->rest, fd, middle, 0, 0));
    int r = call(symlinkat, s->link, fd, data, 0, 0);
    if (r < 0) goto remove_middle;
    // Swap a prepared alias with the source. Even if interrupted, the
    // original data remains accessible at the original name.
    non_l2s_invalidate(st.st_ino);
    r = exchange(fd, data, s->a);
    if (!r) {
        non_l2s_invalidate(st.st_ino);
        r = call(symlinkat, s->link, AT_FDCWD, s->b, 0, 0);
        if (!r) return 0;
        TRY(exchange(fd, data, s->a));
    }
    call(unlinkat, fd, data, 0, 0, 0);
remove_middle:
    call(unlinkat, fd, middle, 0, 0, 0);
    return r;
}

static int recount(int fd, struct scratch *s, const char *old, unsigned count) {
    TRY(join(s->link, old, ""));
    size_t n = len(old);
    while (n && s->link[n - 1] != '.')
        n--;
    if (!n || count > 999999999) return -EMLINK;
    s->link[n - 1] = 0;
    const char *middle = leaf(s->link), *data = leaf(old);
    if (!count) {
        TRY(call(unlinkat, fd, middle, 0, 0, 0));
        return call(unlinkat, fd, data, 0, 0, 0);
    }
    TRY(join(s->rest, s->link, "."));
    char number[24];
    char *digits = decimal(number + sizeof(number), count);
    while (len(digits) < 4)
        *--digits = '0';
    TRY(join(s->rest, s->rest, digits));
    const char *next = leaf(s->rest);
    // Reserve the new name as a symlink to itself. Exchange atomically
    // with the old data, then publish the new target at the intermediate.
    TRY(call(symlinkat, s->rest, fd, next, 0, 0));
    int r = call(renameat2, fd, data, fd, next, RENAME_EXCHANGE);
    if (!r) {
        r = call(renameat, fd, data, fd, middle, 0);
        if (!r) return 0;
        TRY(call(renameat2, fd, data, fd, next, RENAME_EXCHANGE));
    }
    call(unlinkat, fd, next, 0, 0, 0);
    return r;
}

static long change(int fd, struct scratch *s, long nr, word *args) {
    bool unlink = nr == __NR_unlinkat;
    bool link = nr == __NR_linkat;
    bool follow = link && (args[4] & AT_SYMLINK_FOLLOW);
    TRY(resolve(s, args[0], (const char *)args[1], follow, s->a));
    unsigned src = backing_count(s->a);
    if (src && !s->alias_a[0]) return -EPERM;
    const char *from = src ? s->alias_a : s->a;
    if (unlink) {
        TRY(call(unlinkat, args[0], from, args[2], 0, 0));
        return src ? recount(fd, s, s->a, src - 1) : 0;
    }
    TRY(resolve(s, args[2], (const char *)args[3], false, s->b));
    unsigned dst = backing_count(s->b);
    if (dst && !s->alias_b[0]) return -EPERM;
    const char *to = dst ? s->alias_b : s->b;
    if (link) {
        if (args[4] & ~AT_SYMLINK_FOLLOW) return -EOPNOTSUPP;
        if (dst) return -EEXIST;
        if (!(under(from, cfg.root) && under(to, cfg.root)) &&
            !(under(from, cfg.tmp) && under(to, cfg.tmp)))
            return -EXDEV;
        if (!src) return new_pair(fd, s);
        int n = call(readlinkat, AT_FDCWD, from, s->aux, PATH, 0);
        if (n <= 0 || n >= PATH) return -EIO;
        s->aux[n] = 0;
        TRY(call(symlinkat, s->aux, AT_FDCWD, to, 0, 0));
        int r = recount(fd, s, s->a, src + 1);
        if (r < 0) call(unlinkat, AT_FDCWD, to, 0, 0, 0);
        return r;
    }
    int flags = nr == __NR_renameat2 ? args[4] : 0;
    if (src && !under(to, cfg.root) && !under(to, cfg.tmp)) return -EXDEV;
    if (src && dst && equal(s->a, s->b)) return flags & RENAME_NOREPLACE ? -EEXIST : 0;
    TRY(call(renameat2, args[0], from, args[2], to, flags));
    if (dst && !(flags & RENAME_EXCHANGE)) return recount(fd, s, s->b, dst - 1);
    return 0;
}

long change_links(struct scratch *s, long nr, word *args) {
    TRY(join(s->aux, cfg.root, "/.l2s"));
    int fd = openfile(s->aux, O_RDONLY | O_DIRECTORY | O_NOFOLLOW);
    if (fd < 0) return fd;
    // Block guest signal handlers only during this short critical section.
    // The saved signal frame restores the guest mask when the trap returns.
    word mask = ~SYS_BIT;
    int r = call(rt_sigprocmask, SIG_BLOCK, &mask, 0, sizeof(word), 0);
    if (!r) r = call(flock, fd, LOCK_EX, 0, 0, 0);
    if (!r) r = change(fd, s, nr, args);
    if (nr != __NR_linkat) dcache_invalidate();
    closefd(fd);
    return r;
}
