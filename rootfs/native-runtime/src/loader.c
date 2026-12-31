#include "native.h"
#include <linux/auxvec.h>
#include <linux/elf.h>
#include <linux/prctl.h>

#define MAX_PHDR 96
struct image {
    word base, phdr, phnum, entry;
    char interp[PATH];
};

static void read_exact(int fd, void *out, size_t n, word offset) {
    while (n) {
        long r = call(pread64, fd, out, n, offset, 0);
        if (r == -EINTR) continue;
        if (r <= 0) fail("truncated image", ENOEXEC);
        n -= r;
        out = (char *)out + r;
        offset += r;
    }
}
static word floor_page(word x) {
    return x & -cfg.page;
}
static word ceil_page(word x) {
    return floor_page(x + cfg.page - 1);
}

static void load_image(const char *name, struct image *im) {
    int fd = openfile(name, O_RDONLY);
    if (fd < 0) fail(name, fd);
    Elf64_Ehdr h;
    Elf64_Phdr ph[MAX_PHDR];
    struct stat st;
    if (call(fstat, fd, &st, 0, 0, 0) < 0 || !S_ISREG(st.st_mode) || !(st.st_mode & 0111))
        fail("non executable", EACCES);
    read_exact(fd, &h, sizeof(h), 0);
    size_t phsize = h.e_phnum * sizeof(*ph);
    if (h.e_ident[0] != 127 || h.e_ident[1] != 'E' || h.e_ident[2] != 'L' || h.e_ident[3] != 'F' ||
        h.e_ident[EI_CLASS] != ELFCLASS64 || h.e_ident[EI_DATA] != ELFDATA2LSB ||
        h.e_machine != EM_AARCH64 || (h.e_type != ET_EXEC && h.e_type != ET_DYN) ||
        h.e_version != EV_CURRENT || h.e_ehsize != sizeof(h) || !h.e_phnum ||
        h.e_phnum > MAX_PHDR || h.e_phentsize != sizeof(*ph) || h.e_phoff > (word)st.st_size ||
        phsize > (word)st.st_size - h.e_phoff)
        fail("invalid ELF", ENOEXEC);
    read_exact(fd, ph, phsize, h.e_phoff);
    word lo = ~0UL, hi = 0, phaddr = 0;
    bool entry = false;
    for (int i = 0; i < h.e_phnum; i++) {
        Elf64_Phdr p = ph[i];
        if (p.p_type != PT_LOAD && p.p_type != PT_INTERP) continue;
        if (p.p_offset > (word)st.st_size || p.p_filesz > (word)st.st_size - p.p_offset)
            fail("invalid offset", ENOEXEC);
        if (p.p_type == PT_INTERP) {
            if (p.p_filesz < 2 || p.p_filesz >= PATH || im->interp[0])
                fail("bad interpreter", ENOEXEC);
            read_exact(fd, im->interp, p.p_filesz, p.p_offset);
            if (im->interp[0] != '/' || im->interp[p.p_filesz - 1])
                fail("bad interpreter name", ENOEXEC);
            continue;
        }
        if (p.p_filesz > p.p_memsz || p.p_memsz > (1UL << 32) || p.p_vaddr > (1UL << 48) ||
            (p.p_flags & (PF_W | PF_X)) == (PF_W | PF_X) ||
            ((p.p_vaddr - p.p_offset) & (cfg.page - 1)))
            fail("invalid load segment", ENOEXEC);
        if (!p.p_memsz) continue;
        if (floor_page(p.p_vaddr) < hi) fail("overlapping segments", ENOEXEC);
        if (lo == ~0UL) lo = floor_page(p.p_vaddr);
        hi = ceil_page(p.p_vaddr + p.p_memsz);
        if ((p.p_flags & PF_X) && h.e_entry >= p.p_vaddr && h.e_entry - p.p_vaddr < p.p_filesz)
            entry = true;
        if ((p.p_flags & PF_R) && p.p_offset <= h.e_phoff &&
            h.e_phoff + phsize <= p.p_offset + p.p_filesz)
            phaddr = p.p_vaddr + (h.e_phoff - p.p_offset);
    }
    if (!entry || !phaddr || hi <= lo || hi - lo > (1UL << 32)) fail("invalid ELF layout", ENOEXEC);
    // Reserve the entire span before populating any segment. Never replace
    // a mapping belonging to the kernel, another image or the runtime.
    bool fixed = h.e_type == ET_EXEC;
    long start = raw(__NR_mmap, fixed ? lo : 0, hi - lo, PROT_NONE,
                     MAP_PRIVATE | MAP_ANONYMOUS | (fixed ? MAP_FIXED_NOREPLACE : 0), -1, 0);
    if (start < 0 || (fixed && (word)start != lo))
        fail("image reservation", start < 0 ? start : -EEXIST);
    im->base = start - lo;
    im->entry = im->base + h.e_entry;
    im->phdr = im->base + phaddr;
    im->phnum = h.e_phnum;
    for (int i = 0; i < h.e_phnum; i++) {
        Elf64_Phdr p = ph[i];
        if (p.p_type != PT_LOAD || !p.p_memsz) continue;
        word addr = im->base + p.p_vaddr;
        word page = floor_page(addr), size = ceil_page(addr + p.p_memsz) - page;
        int prot = (p.p_flags & PF_R ? PROT_READ : 0) | (p.p_flags & PF_W ? PROT_WRITE : 0) |
                   (p.p_flags & PF_X ? PROT_EXEC : 0);
        // Map immutable text directly, sharing clean pages between processes.
        // MAP_FIXED only replaces our own PROT_NONE reservation above.
        if (!(prot & PROT_WRITE) && p.p_memsz == p.p_filesz) {
            long mapped = raw(__NR_mmap, page, size, prot, MAP_PRIVATE | MAP_FIXED, fd,
                              floor_page(p.p_offset));
            if (mapped < 0) fail("file mapping", mapped);
            continue;
        }
        // Anonymous zeroed memory supplies BSS. Never map a writable executable page.
        if (call(mprotect, page, size, PROT_READ | PROT_WRITE, 0, 0) < 0) fail("loading", EACCES);
        read_exact(fd, (void *)addr, p.p_filesz, p.p_offset);
        if (call(mprotect, page, size, prot, 0, 0) < 0) fail("image protection", EACCES);
    }
    closefd(fd);
}

// A real kernel exec resets TLS, signal dispositions, threads and CLOEXEC
// descriptors. Re-enter this static PIE with the original target argv and
// replacement environment. The original filter survives the exec.
static int prepare(struct scratch *s, const char *path, char **argv, char **v, char *script) {
    if (cfg.nested) return -EOPNOTSUPP;
    size_t n = 0;
    v[n++] = "/proc/self/exe";
    v[n++] = cfg.android ? "--android-resume" : "--resume";
    v[n++] = cfg.base;
    if (cfg.android) {
        v[n++] = cfg.runtime;
        v[n++] = cfg.role;
        v[n++] = cfg.share ? "share" : "private";
    } else {
        v[n++] = cfg.uid ? "1000" : "0";
    }
    size_t target = n;
    v[n++] = (char *)path;
    char second[257];
    for (int depth = 0; depth < 2; depth++) {
        TRY(resolve(s, AT_FDCWD, path, true, s->a));
        struct stat st;
        TRY(call(newfstatat, AT_FDCWD, s->a, &st, 0, 0));
        if (!S_ISREG(st.st_mode) || !(st.st_mode & 0111)) return -EACCES;
        int fd = openfile(s->a, O_RDONLY);
        if (fd < 0) return fd;
        char *line = depth ? second : script;
        long r = call(read, fd, line, 256, 0, 0);
        closefd(fd);
        if (r < 0) return r;
        line[r] = 0;
        if (r >= 4 && line[0] == 127 && line[1] == 'E' && line[2] == 'L' && line[3] == 'F') break;
        if (depth || line[0] != '#' || line[1] != '!') return -ENOEXEC;
        char *prog = line + 2;
        while (*prog == ' ' || *prog == '\t')
            prog++;
        char *end = prog;
        while (*end && *end != '\n')
            end++;
        if (end == line + 256) return -ENOEXEC;
        while (end > prog && (end[-1] == ' ' || end[-1] == '\t'))
            end--;
        *end = 0;
        char *opt = prog;
        while (*opt && *opt != ' ' && *opt != '\t')
            opt++;
        if (*opt) *opt++ = 0;
        while (*opt == ' ' || *opt == '\t')
            opt++;
        if (*prog != '/') return -ENOEXEC;
        v[target] = v[n++] = prog;
        if (*opt) v[n++] = opt;
        v[n++] = (char *)path;
        path = prog;
        if (argv && *argv) argv++;
    }
    while (argv && *argv) {
        if (n >= MAX_ARGS) return -E2BIG;
        v[n++] = *argv++;
    }
    if (n == target + 1) v[n++] = "";
    v[n] = NULL;
    return 0;
}

long reexec(const char *path, char **argv, char **env) {
    // Chromium starts its helpers through /proc/self/exe. After the kernel
    // restarts the loader, the old guest image is no longer available. Keep
    // the path of a rootfs executable alive across that exec and resolve it
    // through the normal guest checks in both processes. Preserve argv[0].
    if (path && is_self_exe(path)) {
        const char *guest = under(cfg.exe, cfg.root);
        if (guest && *guest == '/') path = guest;
    }
    // vfork shares memory with the waiting parent. Release temporary maps
    // before exec so a successful spawn leaves no mapping in that parent.
    size_t argc = 0;
    while (argv && argv[argc])
        if (++argc > MAX_ARGS) return -E2BIG;
    char *v[argc + 12], script[257];
    struct scratch *s = pages(sizeof(*s), MAP_PRIVATE);
    if (!s) return -ENOMEM;
    int result = prepare(s, path, argv, v, script);
    release(s, sizeof(*s));
    if (result < 0) return result;
    return call(execve, v[0], v, env, 0, 0);
}

_Noreturn void enter(word *sp, word entry);
_Noreturn void launch(word *initial) {
    word argc = *initial;
    char **argv = (char **)(initial + 1);
    if (argc == 2 && (equal(argv[1], "--probe") || equal(argv[1], "--probe-resume")))
        probe(equal(argv[1], "--probe-resume"), argv + argc + 1);
    if (argc < 5 || argc > MAX_ARGS)
        fail("expected --lab BASE 1000|0 /absolute/program [args]", EINVAL);
    bool android = equal(argv[1], "--android") || equal(argv[1], "--android-resume");
    bool child = equal(argv[1], "--resume") || equal(argv[1], "--android-resume");
    word target = android ? 6 : 4;
    if ((!android && !child && !equal(argv[1], "--lab")) || argc <= target + child ||
        (!child && argv[target][0] != '/'))
        fail("launch arguments", EINVAL);
    cfg.real_uid = call(getuid, 0, 0, 0, 0, 0);
    cfg.real_gid = call(getgid, 0, 0, 0, 0, 0);
    if (android) {
        android_config(argv);
    } else {
        if (cfg.real_uid != 10555 ||
            !equal(argv[2], "/data/user/0/com.phoshdroid.home/files/native-lab") ||
            (!equal(argv[3], "1000") && !equal(argv[3], "0")))
            fail("lab identity or path", EPERM);
        cfg.uid = argv[3][0] == '0' ? 0 : 1000;
        join(cfg.base, argv[2], "");
        join(cfg.root, cfg.base, "/root");
        join(cfg.tmp, cfg.base, "/tmp");
        join(cfg.run, cfg.tmp, "/omarchy-runtime");
    }
    struct stat st;
    if (call(newfstatat, AT_FDCWD, cfg.root, &st, AT_SYMLINK_NOFOLLOW, 0) < 0 ||
        !S_ISDIR(st.st_mode) || st.st_uid != cfg.real_uid)
        fail("lab root", EPERM);
    char storage[PATH];
    join(storage, cfg.root, "/.l2s");
    if (call(newfstatat, AT_FDCWD, storage, &st, AT_SYMLINK_NOFOLLOW, 0) < 0 ||
        !S_ISDIR(st.st_mode) || st.st_uid != cfg.real_uid)
        fail("link storage", EPERM);
    cfg.l2s_dev = st.st_dev;
    char **env = argv + argc + 1;
    char **end = env;
    while (*end)
        end++;
    word *aux = (word *)(end + 1);
    for (word *a = aux; *a; a += 2)
        if (a[0] == AT_PAGESZ) cfg.page = a[1];
    if (cfg.page != 4096 && cfg.page != 16384) fail("unsupported page size", cfg.page);
    if (android && !child) supervise();
    setup_paths();
    struct scratch *s = pages(sizeof(*s), MAP_PRIVATE);
    if (!s) fail("loader scratch", ENOMEM);
    if (!child) {
        join(s->a, cfg.root, cfg.uid ? "/home/omarchy" : "/root");
        if (call(chdir, s->a, 0, 0, 0, 0) < 0) fail("initial directory", ENOENT);
    }
    long result = resolve(s, AT_FDCWD, argv[target], true, cfg.exe);
    if (result < 0) fail(argv[target], result);
    struct image app = {0}, ld = {0};
    load_image(cfg.exe, &app);
    if (app.interp[0]) {
        if (resolve(s, AT_FDCWD, app.interp, true, s->a) < 0) fail("interpreter", ENOENT);
        load_image(s->a, &ld);
        if (ld.interp[0] || !ld.base) fail("nested interpreter", ENOEXEC);
    }
    release(s, sizeof(*s));
    const char *name = cfg.exe;
    for (const char *p = name; *p; p++)
        if (*p == '/') name = p + 1;
    call(prctl, PR_SET_NAME, name, 0, 0, 0);

    // Reuse the kernel's grow-down stack and its random bytes, HWCAPs and
    // vDSO. The new initial stack skips the runtime-only arguments.
    const char *execfn = argv[target];
    word skip = target + child;
    word *stack = initial + skip;
    if (skip & 1) stack--;
    word *dst = stack;
    *dst++ = argc - skip;
    for (word i = skip; i < argc; i++)
        *dst++ = (word)argv[i];
    *dst++ = 0;
    for (; *env; env++)
        *dst++ = (word)*env;
    *dst++ = 0;
    for (word *a = aux; *a; a += 2) {
        word value = a[1];
        switch (*a) {
        case AT_PHDR:
            value = app.phdr;
            break;
        case AT_PHNUM:
            value = app.phnum;
            break;
        case AT_PHENT:
            value = sizeof(Elf64_Phdr);
            break;
        case AT_ENTRY:
            value = app.entry;
            break;
        case AT_BASE:
            value = ld.base;
            break;
        case AT_EXECFN:
            value = (word)execfn;
            break;
        case AT_UID:
        case AT_EUID:
        case AT_GID:
        case AT_EGID:
            value = cfg.uid;
            break;
        }
        *dst++ = *a;
        *dst++ = value;
    }
    *dst++ = 0;
    *dst = 0;
    install_filter(child);
    enter(stack, ld.entry ? ld.entry : app.entry);
}
