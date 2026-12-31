#include "native.h"

// Android's uid selects the data user. Do not take a raw guest path or a
// caller-supplied mount table. Only the signed Omdroid Home packages are accepted.
static const char ANDROID_PACKAGES[][24] = {
    "com.phoshdroid.app",
    "com.phoshdroid.home",
};

static void directory(const char *path) {
    struct stat st;
    if (call(newfstatat, AT_FDCWD, path, &st, AT_SYMLINK_NOFOLLOW, 0) < 0 || !S_ISDIR(st.st_mode) ||
        st.st_uid != cfg.real_uid)
        fail(path, EPERM);
}

// Android can return /data/user/0 from getFilesDir() but /data/data in
// getcwd() and /proc/self/fd. Accept the other spelling only for an opened,
// owned files directory with the same inode. No guest path is taken here.
static const char *canonical_files(const char *files, const char *alias) {
    int fd = openfile(files, O_PATH | O_DIRECTORY | O_NOFOLLOW);
    if (fd < 0) fail("files directory", fd);
    char proc[64], num[24], target[PATH];
    join(proc, "/proc/self/fd/", decimal(num + sizeof(num), fd));
    long n = call(readlinkat, AT_FDCWD, proc, target, sizeof(target), 0);
    struct stat st, other;
    bool match = n > 0 && n < PATH && call(fstat, fd, &st, 0, 0, 0) == 0 &&
                 st.st_uid == cfg.real_uid && S_ISDIR(st.st_mode);
    closefd(fd);
    if (!match) return files;
    target[n] = 0;
    if (!equal(target, alias) ||
        call(newfstatat, AT_FDCWD, alias, &other, AT_SYMLINK_NOFOLLOW, 0) < 0 ||
        other.st_dev != st.st_dev || other.st_ino != st.st_ino || !S_ISDIR(other.st_mode) ||
        other.st_uid != cfg.real_uid)
        return files;
    return alias;
}

static bool window_name(const char *name) {
    if (len(name) != 21) return false;
    const char *prefix = "home-";
    while (*prefix)
        if (*name++ != *prefix++) return false;
    for (; *name; name++)
        if ((*name < '0' || *name > '9') && (*name < 'a' || *name > 'f')) return false;
    return true;
}

void android_config(char **args) {
    const char *files = args[2], *runtime = args[3], *role = args[4];
    unsigned user = cfg.real_uid / 100000, app = cfg.real_uid % 100000;
    char path[PATH], legacy[PATH], id[24];
    if (app < 10000 || app > 19999 || cfg.real_gid != cfg.real_uid) fail("app identity", EPERM);
    bool matched = false;
    for (size_t i = 0; i < sizeof(ANDROID_PACKAGES) / sizeof(ANDROID_PACKAGES[0]); i++) {
        join(path, "/data/user/", decimal(id + sizeof(id), user));
        join(path, path, "/");
        join(path, path, ANDROID_PACKAGES[i]);
        join(path, path, "/files");
        join(legacy, "/data/data/", ANDROID_PACKAGES[i]);
        join(legacy, legacy, "/files");
        if (equal(files, path) || (!user && equal(files, legacy))) {
            matched = true;
            break;
        }
    }
    if (!matched) fail("app identity", EPERM);

    if (!user) {
        directory(files);
        files = canonical_files(files, equal(files, path) ? legacy : path);
    }
    join(cfg.base, files, "");
    files = cfg.base;
    join(cfg.storage, "/storage/emulated/", decimal(id + sizeof(id), user));
    cfg.android = true;
    cfg.agent = equal(role, "agent") || equal(role, "models");
    cfg.models = equal(role, "models");
    cfg.game = equal(role, "game");
    cfg.window = equal(role, "window") || cfg.game;
    cfg.uid = equal(role, "broker") ? 0 : 1000;
    cfg.share = equal(args[5], "share");
    if ((!cfg.share && !equal(args[5], "private")) ||
        !(cfg.window  ? window_name(runtime)
          : cfg.agent ? equal(runtime, "omdroid-agent")
          : !cfg.uid  ? equal(runtime, "omdroid-work")
                      : equal(role, "user") && (equal(runtime, "omarchy-runtime") ||
                                                equal(runtime, "omdroid-terminal"))))
        fail("session profile", EINVAL);
    join(cfg.runtime, runtime, "");
    join(cfg.role, role, "");
    directory(files);
    join(path, files, "/usr");
    directory(path);
    join(cfg.tmp, path, "/tmp");
    directory(cfg.tmp);
    join(cfg.run, cfg.tmp, "/");
    join(cfg.run, cfg.run, runtime);
    directory(cfg.run);
    if (cfg.game) {
        // Private game windows isolate /tmp and /dev/shm under <runtime>/tmp
        // so Xwayland display sockets never collide with Desktop's /tmp/.X0-lock.
        join(cfg.tmp, cfg.run, "/tmp");
        directory(cfg.tmp);
    }
    join(path, path, "/var");
    directory(path);
    join(path, path, "/lib");
    directory(path);
    join(path, path, "/proot-distro");
    directory(path);
    join(path, path, "/installed-rootfs");
    directory(path);
    join(cfg.root, path, "/omarchy");
    directory(cfg.root);
    if (cfg.agent) {
        join(cfg.state_dir, files, "/agent-state");
        directory(cfg.state_dir);
    }
    if (cfg.models) {
        join(path, files, "/models");
        directory(path);
        join(cfg.models_dir, path, "/agent");
        directory(cfg.models_dir);
    }
}

// The chooser can test the APK executable, child supervision and inherited
// filter without provisioning any guest or ever running a user command.
_Noreturn void probe(bool child, char **env) {
    cfg.uid = 1000;
    if (!child) supervise();
    install_filter(child);
    if (raw(__NR_getuid, 0, 0, 0, 0, 0, 0) != cfg.uid || call(getuid, 0, 0, 0, 0, 0) == cfg.uid)
        fail("identity probe", EPERM);
    if (!child) {
        char *v[3];
        v[0] = "/proc/self/exe";
        v[1] = "--probe-resume";
        v[2] = NULL;
        fail("probe exec", call(execve, v[0], v, env, 0, 0));
    }
    // Verify BPF signal fast-paths (NULL query, SIG_UNBLOCK) and SIGSYS
    // protection under SIG_BLOCK before declaring the device compatible.
    word all = ~0UL, cur = 0, usr1 = 1UL << (SIGUSR1 - 1);
    if (raw(__NR_rt_sigprocmask, SIG_BLOCK, (long)&all, (long)&cur, sizeof(word), 0, 0) != 0 ||
        raw(__NR_getuid, 0, 0, 0, 0, 0, 0) != cfg.uid ||
        raw(__NR_rt_sigprocmask, SIG_UNBLOCK, (long)&usr1, 0, sizeof(word), 0, 0) != 0 ||
        raw(__NR_rt_sigprocmask, SIG_SETMASK, 0, (long)&cur, sizeof(word), 0, 0) != 0 ||
        (cur & SYS_BIT) || (cur & usr1) ||
        raw(__NR_rt_sigprocmask, SIG_SETMASK, (long)&usr1, 0, sizeof(word), 0, 0) != 0)
        fail("signal probe", EPERM);
    struct __kernel_sigaction oldact;
    if (raw(__NR_rt_sigaction, SIGUSR1, 0, (long)&oldact, sizeof(word), 0, 0) != 0)
        fail("sigaction probe", EPERM);
    const char *ok = "OMDROID_NATIVE_OK\n";
    call(write, 1, ok, len(ok), 0, 0);
    call(exit_group, 0, 0, 0, 0, 0);
    __builtin_unreachable();
}
