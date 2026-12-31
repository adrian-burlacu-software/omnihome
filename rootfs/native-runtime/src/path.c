#include "native.h"

// Limited to fork relatives inside the disposable test. Shared records let
// the parent observe a child's changed root, including after its own chdir.
#define MAX_ROOTS 32
static struct record {
    int pid;
    char root[PATH];
} *roots;
static uint32_t dcache_gen_local;
static uint32_t *dcache_gen_ptr;

void setup_paths(void) {
    roots = pages(sizeof(*roots) * MAX_ROOTS, MAP_SHARED);
    if (!roots) fail("root registry", ENOMEM);
    if (!cfg.run[0]) return;
    char gen_path[PATH];
    if (join(gen_path, cfg.run, "/.omdroid-dcache-gen") < 0) return;
    int fd = call(openat, AT_FDCWD, gen_path,
                  O_RDWR | O_CREAT | O_NOFOLLOW | O_CLOEXEC, 0600, 0);
    if (fd < 0) return;
    struct stat st;
    size_t map_size = cfg.page ? (size_t)cfg.page : 4096;
    if (call(fstat, fd, &st, 0, 0, 0) == 0 && S_ISREG(st.st_mode) &&
        st.st_uid == cfg.real_uid &&
        (st.st_size >= (long)map_size || call(ftruncate, fd, map_size, 0, 0, 0) == 0)) {
        long p = raw(__NR_mmap, 0, map_size, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
        if (p >= 0) dcache_gen_ptr = (uint32_t *)p;
    }
    closefd(fd);
}
int nested_root(const char *path) {
    struct stat st;
    if (cfg.uid) return -EPERM;
    TRY(call(newfstatat, AT_FDCWD, path, &st, 0, 0));
    if (!S_ISDIR(st.st_mode)) return -ENOTDIR;
    int pid = call(getpid, 0, 0, 0, 0, 0);
    for (int i = 0; i < MAX_ROOTS; i++) {
        int none = 0;
        if (!__atomic_compare_exchange_n(&roots[i].pid, &none, -1, false, __ATOMIC_ACQ_REL,
                                         __ATOMIC_RELAXED))
            continue;
        TRY(join(roots[i].root, path, ""));
        TRY(join(cfg.root, path, ""));
        cfg.nested = true;
        dcache_invalidate();
        __atomic_store_n(&roots[i].pid, pid, __ATOMIC_RELEASE);
        return 0;
    }
    return -ENOSPC;
}

int virtual_path(char *out, const char *host) {
    const char *suffix;
    if ((suffix = under(host, cfg.root))) return join(out, *suffix ? suffix : "/", "");
    if (cfg.nested) return -EXDEV;
    if (cfg.models && (suffix = under(host, cfg.models_dir)))
        return join(out, "/home/omarchy/models", suffix);
    if (cfg.agent && (suffix = under(host, cfg.state_dir)))
        return join(out, "/home/omarchy/.local/share/tensorfold", suffix);
    if (cfg.share && under(host, "/sdcard")) return join(out, host, "");
    if (cfg.share && (suffix = under(host, cfg.storage))) return join(out, "/sdcard", suffix);
    if (cfg.game) {
        // In game role cfg.tmp lives inside cfg.run (<run>/tmp), so match the
        // deeper tmp path before cfg.run.
        if ((suffix = under(host, cfg.tmp))) return join(out, "/tmp", suffix);
        if ((suffix = under(host, cfg.run))) return join(out, "/run/user/1000", suffix);
    } else {
        if ((suffix = under(host, cfg.run))) return join(out, "/run/user/1000", suffix);
        if ((suffix = under(host, cfg.tmp))) return join(out, "/tmp", suffix);
    }
    if (under(host, "/proc") || under(host, "/sys") || under(host, "/dev"))
        return join(out, host, "");
    return -EXDEV;
}

bool is_self_exe(const char *path) {
    if (!path) return false;
    if (equal(path, "/proc/self/exe") || equal(path, "/proc/thread-self/exe")) return true;
    const char *rest = under(path, "/proc");
    if (!rest || *rest++ != '/') return false;
    unsigned n = 0;
    while (*rest >= '0' && *rest <= '9' && n < 10000000)
        n = n * 10 + *rest++ - '0';
    return n > 0 && equal(rest, "/exe") && (int)n == call(getpid, 0, 0, 0, 0, 0);
}

static int proc_path(const char *guest, bool follow, char *out) {
    if (equal(guest, "/proc/bus/pci/devices")) return join(out, "/dev/null", "");
    if (equal(guest, "/proc/cpuinfo") || equal(guest, "/proc/meminfo") ||
        equal(guest, "/proc/uptime") || equal(guest, "/proc/loadavg") ||
        equal(guest, "/proc/stat")) {
        TRY(join(out, cfg.root, "/etc/phoshdroid/fake-proc"));
        return join(out, out, guest + 5);
    }
    const char *field = under(guest, "/proc/self");
    int pid = call(getpid, 0, 0, 0, 0, 0);
    if (!field && guest[5] == '/') {
        const char *s = guest + 6;
        unsigned n = 0;
        while (*s >= '0' && *s <= '9' && n < 10000000)
            n = n * 10 + *s++ - '0';
        if (n && *s == '/') {
            field = s;
            pid = n;
        }
    }
    if (field && equal(field, "/root") && follow) {
        if (pid == call(getpid, 0, 0, 0, 0, 0)) return join(out, cfg.root, "");
        TRY(call(faccessat, AT_FDCWD, guest, 0, 0, 0));
        for (int i = MAX_ROOTS - 1; i >= 0; i--)
            if (__atomic_load_n(&roots[i].pid, __ATOMIC_ACQUIRE) == pid)
                return join(out, roots[i].root, "");
        return -ENOENT;
    }
    if (field && equal(field, "/exe") && follow && pid == call(getpid, 0, 0, 0, 0, 0))
        return join(out, cfg.exe, "");
    return join(out, guest, "");
}
static int physical(const char *guest, bool follow, char *out) {
    if (!cfg.nested) {
        const char *suffix;
        if (cfg.models && (suffix = under(guest, "/home/omarchy/models")))
            return join(out, cfg.models_dir, suffix);
        if (cfg.agent && (suffix = under(guest, "/home/omarchy/.local/share/tensorfold")))
            return join(out, cfg.state_dir, suffix);
        if (cfg.share &&
            ((suffix = under(guest, "/home/omarchy/Phone")) || (suffix = under(guest, "/sdcard"))))
            return join(out, "/sdcard", suffix);
        if (cfg.window &&
            equal(guest, "/usr/share/dbus-1/services/org.freedesktop.portal.Desktop.service"))
            return join(out, "/dev/null", "");
        // Fall back to GE-Proton's Wine locale files only when the guest has no
        // system /usr/share/wine/nls installation of its own.
        if (cfg.android && (suffix = under(guest, "/usr/share/wine/nls"))) {
            TRY(join(out, cfg.root, guest));
            struct stat st;
            if (call(newfstatat, AT_FDCWD, out, &st, 0, 0) == 0) return 0;
            TRY(join(out, cfg.root, "/home/omarchy/.local/share/Steam/compatibilitytools.d/"
                      "omdroid-ge-11-20-arm64/runtime/files/share/wine/nls"));
            return join(out, out, suffix);
        }
        if ((suffix = under(guest, "/run/user/1000"))) return join(out, cfg.run, suffix);
        if ((suffix = under(guest, "/tmp")) || (suffix = under(guest, "/dev/shm")))
            return join(out, cfg.tmp, suffix);
        if (under(guest, "/proc")) return proc_path(guest, follow, out);
        if (under(guest, "/dev") || under(guest, "/sys")) return join(out, guest, "");
    }
    return join(out, cfg.root, guest);
}

static int relative_base(struct scratch *s, int dir) {
    if (dir == AT_FDCWD) {
        TRY(call(getcwd, s->aux, PATH, 0, 0, 0));
    } else {
        char buf[24];
        TRY(join(s->link, "/proc/self/fd/", decimal(buf + sizeof(buf), dir)));
        int n = call(readlinkat, AT_FDCWD, s->link, s->aux, PATH, 0);
        if (n < 0) return -EBADF;
        if (n == PATH) return -ENAMETOOLONG;
        s->aux[n] = 0;
    }
    return virtual_path(s->guest, s->aux);
}

static void pop(char *s) {
    size_t n = len(s);
    while (n && s[n - 1] != '/')
        n--;
    if (n) n--;
    s[n] = 0;
}

static int legacy_target(struct scratch *, char *);

// Lock-free per-process directory prefix cache for verified non-symlink parent
// directories. Every slot uses a try-locked seqlock (never spins) so concurrent
// threads and nested SA_NODEFER SIGSYS traps are always wait-free and signal-safe.
#define DCACHE_SLOTS 64
#define DCACHE_MAX 512

struct dcache_entry {
    uint32_t seq;
    uint32_t gen;
    uint16_t len;
    char guest[DCACHE_MAX];
};

static struct dcache_entry dcache[DCACHE_SLOTS];

static inline uint32_t *dcache_gen_slot(void) {
    return dcache_gen_ptr ? dcache_gen_ptr : &dcache_gen_local;
}

static inline uint32_t dcache_current_gen(void) {
    uint32_t g = __atomic_load_n(dcache_gen_slot(), __ATOMIC_ACQUIRE) + 1u;
    return g ? g : 1u;
}

void dcache_invalidate(void) {
    uint32_t *slot = dcache_gen_slot();
    if (__atomic_add_fetch(slot, 1, __ATOMIC_ACQ_REL) == ~0u)
        __atomic_fetch_add(slot, 1, __ATOMIC_ACQ_REL);
}

static uint32_t dcache_hash(const char *s, size_t n) {
    uint32_t h = 2166136261u;
    for (size_t i = 0; i < n; i++) {
        h ^= (unsigned char)s[i];
        h *= 16777619u;
    }
    return h;
}

static bool dcache_split(const char *path, size_t *dir_len_out) {
    if (path[0] != '/') return false;
    size_t last_slash = 0, i = 0;
    while (path[i]) {
        if (path[i] != '/') return false;
        size_t slash = i++;
        if (!path[i] || path[i] == '/') return false;
        size_t start = i;
        while (path[i] && path[i] != '/')
            i++;
        size_t clen = i - start;
        if (clen == 1 && path[start] == '.') return false;
        if (clen == 2 && path[start] == '.' && path[start + 1] == '.') return false;
        if (clen == 4 && path[start] == '.' && path[start + 1] == 'l' &&
            path[start + 2] == '2' && path[start + 3] == 's')
            return false;
        last_slash = slash;
    }
    if (!last_slash || last_slash >= DCACHE_MAX) return false;
    *dir_len_out = last_slash;
    return true;
}

static bool dcache_eligible(const char *path) {
    if (under(path, "/tmp") || under(path, "/dev") || under(path, "/run") ||
        under(path, "/proc") || under(path, "/sys") || under(path, "/sdcard") ||
        under(path, "/.l2s"))
        return false;
    if (cfg.share && under(path, "/home/omarchy/Phone")) return false;
    if (cfg.models && under(path, "/home/omarchy/models")) return false;
    if (cfg.agent && under(path, "/home/omarchy/.local/share/tensorfold")) return false;
    if (cfg.android && under(path, "/usr/share/wine/nls")) return false;
    return true;
}

static bool dcache_hit(const char *path, size_t dir_len) {
    uint32_t idx = dcache_hash(path, dir_len) & (DCACHE_SLOTS - 1);
    uint32_t gen = dcache_current_gen();
    struct dcache_entry *e = &dcache[idx];
    uint32_t s1 = __atomic_load_n(&e->seq, __ATOMIC_ACQUIRE);
    if (s1 & 1u) return false;
    bool match = e->gen == gen && e->len == dir_len;
    if (match) {
        for (size_t i = 0; i < dir_len; i++) {
            if (e->guest[i] != path[i]) {
                match = false;
                break;
            }
        }
    }
    __atomic_thread_fence(__ATOMIC_ACQUIRE);
    uint32_t s2 = __atomic_load_n(&e->seq, __ATOMIC_RELAXED);
    return match && s1 == s2 && dcache_current_gen() == gen;
}

static void dcache_put(const char *guest, size_t dir_len, uint32_t gen_before) {
    if (cfg.nested || !dir_len || dir_len >= DCACHE_MAX) return;
    if (dcache_current_gen() != gen_before) return;
    uint32_t idx = dcache_hash(guest, dir_len) & (DCACHE_SLOTS - 1);
    struct dcache_entry *e = &dcache[idx];
    uint32_t s = __atomic_load_n(&e->seq, __ATOMIC_RELAXED);
    if (s & 1u) return;
    if (!__atomic_compare_exchange_n(&e->seq, &s, s + 1u, false, __ATOMIC_ACQ_REL, __ATOMIC_RELAXED))
        return;
    // Order publishing the odd seqlock count before mutating payload on ARM64.
    __atomic_thread_fence(__ATOMIC_RELEASE);
    e->len = (uint16_t)dir_len;
    memcpy(e->guest, guest, dir_len);
    e->gen = gen_before;
    __atomic_store_n(&e->seq, s + 2u, __ATOMIC_RELEASE);
}

// Direct-mapped lock-free cache of regular inodes verified not to be .l2s
// hard-link backing files. Mixing ctime into the tag detects rename/exchange
// into .l2s even from another process; local new_pair() also invalidates.
#define NON_L2S_BITS 10
#define NON_L2S_SIZE (1u << NON_L2S_BITS)
static uint64_t non_l2s_table[NON_L2S_SIZE];

static inline uint64_t mix64(uint64_t x) {
    x ^= x >> 30;
    x *= 0xbf58476d1ce4e5b9ULL;
    x ^= x >> 27;
    x *= 0x94d049bb133111ebULL;
    return x ^ (x >> 31);
}

static inline size_t non_l2s_slot(uint64_t ino) {
    return (size_t)((ino ^ (ino >> NON_L2S_BITS)) & (NON_L2S_SIZE - 1));
}

static inline uint64_t non_l2s_tag(uint64_t ino, int64_t ctime_sec, uint32_t ctime_nsec) {
    uint64_t h = mix64(ino ^ 0x9e3779b97f4a7c15ULL);
    h = mix64(h ^ (uint64_t)ctime_sec);
    h = mix64(h ^ (((uint64_t)ctime_nsec << 32) | (uint64_t)ctime_nsec));
    return h ? h : 1;
}

bool non_l2s_check(uint64_t ino, int64_t ctime_sec, uint32_t ctime_nsec) {
    uint64_t tag = non_l2s_tag(ino, ctime_sec, ctime_nsec);
    return __atomic_load_n(&non_l2s_table[non_l2s_slot(ino)], __ATOMIC_RELAXED) == tag;
}

void non_l2s_record(uint64_t ino, int64_t ctime_sec, uint32_t ctime_nsec) {
    uint64_t tag = non_l2s_tag(ino, ctime_sec, ctime_nsec);
    __atomic_store_n(&non_l2s_table[non_l2s_slot(ino)], tag, __ATOMIC_RELAXED);
}

void non_l2s_invalidate(uint64_t ino) {
    __atomic_store_n(&non_l2s_table[non_l2s_slot(ino)], 0, __ATOMIC_RELEASE);
}

// Walk links before "..". Absolute links restart at the guest root, and a
// relative dirfd is converted back through the bind table. No string prefix
// substitution of unchecked caller input.
int resolve(struct scratch *s, int dir, const char *path, bool follow, char *out) {
    bool allow_dcache = true;
retry_resolve:
    s->used_dcache = false;
    if (out == s->a) s->alias_a[0] = 0;
    if (out == s->b) s->alias_b[0] = 0;
    if (!path) return -EFAULT;
    if (!*path) {
        out[0] = 0;
        return 0;
    }
    char *g = s->guest;
    TRY(join(s->rest, path, ""));
    g[0] = 0;
    char *p = s->rest;
    uint32_t gen_before = 0;
    size_t cache_dir_len = 0;
    bool can_cache = false;
    bool pending_cache = false;
    if (*path != '/') {
        TRY(relative_base(s, dir));
        if (equal(g, "/")) g[0] = 0;
    } else if (allow_dcache && !cfg.nested && dcache_split(path, &cache_dir_len) &&
               dcache_eligible(path)) {
        if (dcache_hit(path, cache_dir_len)) {
            memcpy(g, path, cache_dir_len);
            g[cache_dir_len] = 0;
            p = s->rest + cache_dir_len + 1;
            s->used_dcache = true;
        } else {
            gen_before = dcache_current_gen();
            can_cache = true;
        }
    }
    int count = 0;
    while (*p) {
        if (*p == '/') {
            p++;
            continue;
        }
        char *part = p;
        while (*p && *p != '/')
            p++;
        size_t n = p - part;
        if (n == 1 && *part == '.') continue;
        if (n == 2 && part[0] == '.' && part[1] == '.') {
            pop(g);
            continue;
        }
        size_t prefix = len(g);
        if (prefix + 1 + n >= PATH) return -ENAMETOOLONG;
        g[prefix] = '/';
        memcpy(g + prefix + 1, part, n);
        g[prefix + 1 + n] = 0;
        if (cfg.android && under(g, "/.l2s")) return -EPERM;
        TRY(physical(g, *p || follow, out));
        if (!*p && !follow) {
            if (!cfg.nested && (under(out, cfg.root) || (cfg.android && under(out, cfg.tmp)))) {
                int size = call(readlinkat, AT_FDCWD, out, s->link, PATH, 0);
                if (size == -ENOTDIR && s->used_dcache && allow_dcache) {
                    allow_dcache = false;
                    dcache_invalidate();
                    goto retry_resolve;
                }
                if (pending_cache && (size >= 0 || size == -EINVAL || size == -ENOENT))
                    dcache_put(g, cache_dir_len, gen_before);
                if (size > 0 && size < PATH) {
                    s->link[size] = 0;
                    TRY(legacy_target(s, out));
                }
            }
            return 0;
        }
        if (under(g, "/proc") && !under(out, "/proc") && n == 4 && part[0] == 'r' &&
            part[1] == 'o' && part[2] == 'o' && part[3] == 't') {
            // Start subsequent components at this process's virtual root
            // or at the observed child root, including any guest binds.
            TRY(virtual_path(g, out));
            if (equal(g, "/")) g[0] = 0;
            can_cache = false;
            pending_cache = false;
            continue;
        }
        // Keep the kernel's special fd, pipe, device and proc links intact.
        if ((cfg.share && under(out, "/sdcard")) || under(out, "/proc") || under(out, "/dev") ||
            under(out, "/sys")) {
            can_cache = false;
            pending_cache = false;
            continue;
        }
        int size = call(readlinkat, AT_FDCWD, out, s->link, PATH, 0);
        if (size == -ENOTDIR && s->used_dcache && allow_dcache) {
            allow_dcache = false;
            dcache_invalidate();
            goto retry_resolve;
        }
        if (pending_cache && (size >= 0 || size == -EINVAL || size == -ENOENT)) {
            dcache_put(g, cache_dir_len, gen_before);
            pending_cache = false;
        }
        if (size == -EINVAL) {
            if (can_cache && *p && prefix + 1 + n == cache_dir_len) {
                pending_cache = true;
                can_cache = false;
            }
            continue;
        }
        if (size == -ENOENT) {
            can_cache = false;
            continue;
        }
        if (size < 0) return size;
        if (size == PATH) return -ENAMETOOLONG;
        if (++count > 40) return -ELOOP;
        can_cache = false;
        pending_cache = false;
        s->link[size] = 0;
        if (!*p && !cfg.nested) {
            int legacy = legacy_target(s, out);
            if (legacy) return legacy < 0 ? legacy : 0;
        }
        g[s->link[0] == '/' ? 0 : prefix] = 0;
        TRY(join(s->aux, s->link, p));
        TRY(join(s->rest, s->aux, ""));
        p = s->rest;
    }
    TRY(physical(*g ? g : "/", follow, out));
    if (*g && p != s->rest && p[-1] == '/') return join(out, out, "/");
    return 0;
}

// Only accept the two-level, absolute format produced by the paired
// --link2symlink build. Never reinterpret ordinary relative links, host
// symlinks in a bind, or a backing file outside this guest's .l2s.
static const char *storage_name(const char *host) {
    const char *tail = under(host, cfg.root);
    if (!tail || !(tail = under(tail, "/.l2s")) || *tail++ != '/') return NULL;
    const char *prefix = ".l2s.";
    while (*prefix)
        if (*tail++ != *prefix++) return NULL;
    for (const char *c = tail; *c; c++)
        if (*c == '/') return NULL;
    return tail;
}
static bool digits4(const char *start, const char *end) {
    if (end - start < 5) return false;
    for (int i = 1; i <= 4; i++)
        if (end[-i] < '0' || end[-i] > '9') return false;
    return true;
}
unsigned backing_count(const char *path) {
    const char *s = storage_name(path);
    if (!s) return 0;
    const char *dot = NULL;
    for (const char *p = s; *p; p++)
        if (*p == '.') dot = p;
    if (!dot || !digits4(s, dot)) return 0;
    unsigned count = 0;
    size_t size = len(dot + 1);
    if (size < 4 || size > 9) return 0;
    for (const char *p = dot + 1; *p; p++) {
        if (*p < '0' || *p > '9') return 0;
        count = count * 10 + *p - '0';
    }
    return count;
}
unsigned descriptor_count(int fd) {
    // A basename plus the fixed test prefix fits here. Bound the amount of
    // signal stack used even if an unrelated fd names a much longer path.
    char num[24], path[384], link[64] = "/proc/self/fd/";
    char *n = decimal(num + sizeof(num), fd);
    memcpy(link + len(link), n, len(n) + 1);
    long size = call(readlinkat, AT_FDCWD, link, path, sizeof(path), 0);
    if (size < 0 || size >= (long)sizeof(path)) return 0;
    path[size] = 0;
    return backing_count(path);
}
static int legacy_target(struct scratch *s, char *out) {
    const char *name = storage_name(s->link);
    if (!name || !digits4(name, name + len(name)) ||
        (!under(out, cfg.root) && !(cfg.android && under(out, cfg.tmp))))
        return 0;
    int size = call(readlinkat, AT_FDCWD, s->link, s->aux, PATH, 0);
    if (size < 0 || size >= PATH) return -EIO;
    s->aux[size] = 0;
    size_t prefix = len(s->link);
    if ((size_t)size <= prefix || s->aux[prefix] != '.' || !backing_count(s->aux)) return -EIO;
    for (size_t i = 0; i < prefix; i++)
        if (s->link[i] != s->aux[i]) return -EIO;
    struct stat st;
    TRY(call(newfstatat, AT_FDCWD, s->aux, &st, AT_SYMLINK_NOFOLLOW, 0));
    if (!S_ISREG(st.st_mode) || st.st_uid != cfg.real_uid) return -EIO;
    if (out == s->a) TRY(join(s->alias_a, out, ""));
    if (out == s->b) TRY(join(s->alias_b, out, ""));
    TRY(join(out, s->aux, ""));
    return 1;
}
