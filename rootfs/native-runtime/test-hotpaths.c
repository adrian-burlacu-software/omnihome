// Freestanding ARM64 test for native-runtime path dcache, cross-process
// invalidation, -ENOTDIR retry, non-.l2s cache, and .l2s link mutations.
#include "src/native.h"
#include <linux/sched.h>

static void check(bool cond, const char *msg, int line) {
    if (!cond) fail(msg, line);
}
#define CHECK(cond) check((cond), #cond, __LINE__)

static void join2(char *out, const char *a, const char *b) {
    CHECK(join(out, a, b) == 0);
}

static void touch_file(const char *path, const char *content) {
    int fd = call(openat, AT_FDCWD, path, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600, 0);
    CHECK(fd >= 0);
    size_t n = len(content);
    CHECK(call(write, fd, content, n, 0, 0) == (long)n);
    closefd(fd);
}

static void run_tests(const char *tmp) {
    char root[PATH], run[PATH], tmpdir[PATH], p[PATH], q[PATH], expected[PATH];
    join2(root, tmp, "/root");
    join2(run, tmp, "/run");
    join2(tmpdir, tmp, "/tmp");
    CHECK(call(mkdirat, AT_FDCWD, root, 0700, 0, 0) == 0);
    CHECK(call(mkdirat, AT_FDCWD, run, 0700, 0, 0) == 0);
    CHECK(call(mkdirat, AT_FDCWD, tmpdir, 0700, 0, 0) == 0);

    join2(p, root, "/.l2s");
    CHECK(call(mkdirat, AT_FDCWD, p, 0700, 0, 0) == 0);
    struct stat l2s_st;
    CHECK(call(newfstatat, AT_FDCWD, p, &l2s_st, 0, 0) == 0);

    memset(&cfg, 0, sizeof(cfg));
    join2(cfg.root, root, "");
    join2(cfg.run, run, "");
    join2(cfg.tmp, tmpdir, "");
    cfg.page = 4096;
    cfg.l2s_dev = l2s_st.st_dev;
    cfg.real_uid = (unsigned)call(getuid, 0, 0, 0, 0, 0);
    cfg.real_gid = (unsigned)call(getgid, 0, 0, 0, 0, 0);
    cfg.uid = 1000;
    cfg.android = true;

    setup_paths();

    // Verify shared generation file was created in cfg.run.
    join2(p, run, "/.omdroid-dcache-gen");
    struct stat gen_st;
    CHECK(call(newfstatat, AT_FDCWD, p, &gen_st, 0, 0) == 0);
    CHECK(S_ISREG(gen_st.st_mode) && gen_st.st_size >= 4096);

    // Create /a/b/c/file.txt, /target/file.txt, /a/reg (regular file), /a/sym -> /a/b
    join2(p, root, "/a");
    CHECK(call(mkdirat, AT_FDCWD, p, 0700, 0, 0) == 0);
    join2(p, root, "/a/b");
    CHECK(call(mkdirat, AT_FDCWD, p, 0700, 0, 0) == 0);
    join2(p, root, "/a/b/c");
    CHECK(call(mkdirat, AT_FDCWD, p, 0700, 0, 0) == 0);
    join2(p, root, "/a/b/c/file.txt");
    touch_file(p, "hello");
    join2(p, root, "/target");
    CHECK(call(mkdirat, AT_FDCWD, p, 0700, 0, 0) == 0);
    join2(p, root, "/target/file.txt");
    touch_file(p, "swapped");
    join2(p, root, "/a/reg");
    touch_file(p, "not-a-dir");
    join2(p, root, "/a/sym");
    CHECK(call(symlinkat, "/a/b", AT_FDCWD, p, 0, 0) == 0);

    struct scratch *s = pages(sizeof(*s), MAP_PRIVATE);
    CHECK(s != NULL);

    // 1. First lookup populates dcache; second lookup hits dcache (including negative lookup).
    CHECK(resolve(s, AT_FDCWD, "/a/b/c/file.txt", true, s->a) == 0);
    CHECK(!s->used_dcache);
    join2(expected, root, "/a/b/c/file.txt");
    CHECK(equal(s->a, expected));

    CHECK(resolve(s, AT_FDCWD, "/a/b/c/missing.txt", true, s->a) == 0);
    CHECK(s->used_dcache);
    join2(expected, root, "/a/b/c/missing.txt");
    CHECK(equal(s->a, expected));

    // 2. Regular files must NOT enter dcache as directories.
    CHECK(resolve(s, AT_FDCWD, "/a/reg/child", true, s->a) == -ENOTDIR);
    CHECK(!s->used_dcache);
    join2(p, root, "/a/reg");
    CHECK(call(unlinkat, AT_FDCWD, p, 0, 0, 0) == 0);
    CHECK(call(symlinkat, "/target", AT_FDCWD, p, 0, 0) == 0);
    CHECK(resolve(s, AT_FDCWD, "/a/reg/file.txt", true, s->a) == 0);
    CHECK(!s->used_dcache);
    join2(expected, root, "/target/file.txt");
    CHECK(equal(s->a, expected));

    // 3. Symlink ancestors are never cached.
    CHECK(resolve(s, AT_FDCWD, "/a/sym/c/file.txt", true, s->a) == 0);
    CHECK(!s->used_dcache);
    join2(expected, root, "/a/b/c/file.txt");
    CHECK(equal(s->a, expected));
    CHECK(resolve(s, AT_FDCWD, "/a/sym/c/file.txt", true, s->a) == 0);
    CHECK(!s->used_dcache);

    // 4. Cross-process invalidation via shared /.omdroid-dcache-gen mapping.
    CHECK(resolve(s, AT_FDCWD, "/a/b/c/file.txt", true, s->a) == 0);
    CHECK(s->used_dcache);

    long pid = call(clone, SIGCHLD, 0, 0, 0, 0);
    CHECK(pid >= 0);
    if (pid == 0) {
        // Simulate an independent post-exec process mapping the same generation file.
        join2(p, root, "/a/b/c/file.txt");
        CHECK(call(unlinkat, AT_FDCWD, p, 0, 0, 0) == 0);
        join2(p, root, "/a/b/c");
        CHECK(call(unlinkat, AT_FDCWD, p, AT_REMOVEDIR, 0, 0) == 0);
        CHECK(call(symlinkat, "/target", AT_FDCWD, p, 0, 0) == 0);
        join2(q, run, "/.omdroid-dcache-gen");
        int gfd = call(openat, AT_FDCWD, q, O_RDWR | O_CLOEXEC, 0, 0);
        CHECK(gfd >= 0);
        long gp = raw(__NR_mmap, 0, 4096, PROT_READ | PROT_WRITE, MAP_SHARED, gfd, 0);
        CHECK(gp >= 0);
        __atomic_add_fetch((uint32_t *)gp, 1, __ATOMIC_ACQ_REL);
        call(munmap, gp, 4096, 0, 0, 0);
        closefd(gfd);
        call(exit_group, 0, 0, 0, 0, 0);
    }
    int status = 0;
    CHECK(call(wait4, pid, &status, 0, 0, 0) == pid && status == 0);

    // Parent must observe the cross-process invalidation and follow the new guest-absolute symlink.
    CHECK(resolve(s, AT_FDCWD, "/a/b/c/file.txt", true, s->a) == 0);
    CHECK(!s->used_dcache);
    join2(expected, root, "/target/file.txt");
    CHECK(equal(s->a, expected));

    // 5. External directory->regular-file swap without generation bump triggers -ENOTDIR retry.
    join2(p, root, "/a/d");
    CHECK(call(mkdirat, AT_FDCWD, p, 0700, 0, 0) == 0);
    join2(q, root, "/a/d/item");
    touch_file(q, "x");
    CHECK(resolve(s, AT_FDCWD, "/a/d/item", true, s->a) == 0);
    CHECK(resolve(s, AT_FDCWD, "/a/d/item", true, s->a) == 0 && s->used_dcache);
    // Swap /a/d to a regular file without bumping dcache_gen.
    CHECK(call(unlinkat, AT_FDCWD, q, 0, 0, 0) == 0);
    CHECK(call(unlinkat, AT_FDCWD, p, AT_REMOVEDIR, 0, 0) == 0);
    touch_file(p, "regular-now");
    CHECK(resolve(s, AT_FDCWD, "/a/d/item", true, s->a) == -ENOTDIR);
    CHECK(!s->used_dcache);
    // Re-warm /a/d as a directory and verify follow=false also retries on external swap.
    CHECK(call(unlinkat, AT_FDCWD, p, 0, 0, 0) == 0);
    CHECK(call(mkdirat, AT_FDCWD, p, 0700, 0, 0) == 0);
    CHECK(resolve(s, AT_FDCWD, "/a/d/item", true, s->a) == 0);
    CHECK(resolve(s, AT_FDCWD, "/a/d/item", false, s->a) == 0 && s->used_dcache);
    CHECK(call(unlinkat, AT_FDCWD, p, AT_REMOVEDIR, 0, 0) == 0);
    touch_file(p, "regular-again");
    CHECK(resolve(s, AT_FDCWD, "/a/d/item", false, s->a) == 0);
    CHECK(!s->used_dcache);

    // 6. non_l2s cache + .l2s linkat/unlinkat invalidation.
    join2(p, root, "/target/file.txt");
    struct stat st;
    CHECK(call(newfstatat, AT_FDCWD, p, &st, 0, 0) == 0);
    CHECK(!non_l2s_check(st.st_ino, st.st_ctime, (uint32_t)st.st_ctime_nsec));
    non_l2s_record(st.st_ino, st.st_ctime, (uint32_t)st.st_ctime_nsec);
    CHECK(non_l2s_check(st.st_ino, st.st_ctime, (uint32_t)st.st_ctime_nsec));
    CHECK(!non_l2s_check(st.st_ino, st.st_ctime + 1, (uint32_t)st.st_ctime_nsec));

    CHECK(resolve(s, AT_FDCWD, "/target/file.txt", true, s->a) == 0);
    CHECK(resolve(s, AT_FDCWD, "/target/file.txt", true, s->a) == 0 && s->used_dcache);

    word link_args[5] = {
        (word)AT_FDCWD, (word)"/target/file.txt",
        (word)AT_FDCWD, (word)"/target/hardlink.txt",
        0,
    };
    CHECK(change_links(s, __NR_linkat, link_args) == 0);
    CHECK(!non_l2s_check(st.st_ino, st.st_ctime, (uint32_t)st.st_ctime_nsec));
    CHECK(resolve(s, AT_FDCWD, "/target/hardlink.txt", false, s->a) == 0);
    CHECK(backing_count(s->a) == 2);
    int hfd = openfile(s->a, O_RDONLY);
    CHECK(hfd >= 0);
    CHECK(descriptor_count(hfd) == 2);
    closefd(hfd);

    word unlink_args[5] = {
        (word)AT_FDCWD, (word)"/target/hardlink.txt",
        0, 0, 0,
    };
    CHECK(change_links(s, __NR_unlinkat, unlink_args) == 0);
    CHECK(resolve(s, AT_FDCWD, "/target/file.txt", false, s->a) == 0);
    CHECK(!s->used_dcache);
    CHECK(backing_count(s->a) == 1);

    // 7. Excluded prefixes and nested roots never use dcache.
    join2(p, tmpdir, "/sub");
    CHECK(call(mkdirat, AT_FDCWD, p, 0700, 0, 0) == 0);
    CHECK(resolve(s, AT_FDCWD, "/tmp/sub/x", true, s->a) == 0);
    CHECK(resolve(s, AT_FDCWD, "/tmp/sub/x", true, s->a) == 0 && !s->used_dcache);
    cfg.nested = true;
    CHECK(resolve(s, AT_FDCWD, "/target/file.txt", true, s->a) == 0 && !s->used_dcache);

    release(s, sizeof(*s));
    const char *ok = "NATIVE_HOTPATHS_OK\n";
    call(write, 1, ok, len(ok), 0, 0);
}

_Noreturn void launch(word *initial) {
    word argc = *initial;
    char **argv = (char **)(initial + 1);
    CHECK(argc == 2 && argv[1][0] == '/');
    run_tests(argv[1]);
    call(exit_group, 0, 0, 0, 0, 0);
    __builtin_unreachable();
}
