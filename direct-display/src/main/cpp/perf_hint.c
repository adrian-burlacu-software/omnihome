// Omnihome direct display: Android's performance hints for the desktop's frame threads (MIT).
//
// A frame of the desktop passes through several processes in turn: the shell draws it, proot
// carries the shell's and Hyprland's system calls, Hyprland composites it and the app shows it.
// Each does a little and waits for the next, so no core and not the GPU is ever busy enough for
// Android's governors to raise their clocks: frames came every 45 ms with the GPU at its lowest
// clock and most of the CPU idle. A performance hint session (Android 13+; GPU time, Android 15+)
// is how an app tells Android which threads make its frames and how long a frame took against
// the vsync period; Android raises the clocks for those threads while frames are late, and lets
// them fall when the desktop is idle (no frames, no reports). Battery saver is left alone.
//
// The session holds this looper thread and the desktop's frame threads: Hyprland's main thread,
// the shell's main and render threads, and proot's tracers. They run under the app's uid, which
// is what Android checks. Everything here runs on the display's looper thread; the API is looked
// up at run time, and without it (Android 12) these calls do nothing.
#define _GNU_SOURCE
#include "perf_hint.h"

#include <android/log.h>
#include <dirent.h>
#include <dlfcn.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define TAG "OmnihomeDirectDisplay"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

#define MAX_TIDS 32

typedef struct APerformanceHintManager APerformanceHintManager;
typedef struct APerformanceHintSession APerformanceHintSession;
typedef struct AWorkDuration AWorkDuration;

static struct {
    int loaded;
    APerformanceHintManager *(*get_manager)(void);
    APerformanceHintSession *(*create_session)(APerformanceHintManager *, const int32_t *, size_t, int64_t);
    int (*update_target)(APerformanceHintSession *, int64_t);
    int (*report)(APerformanceHintSession *, int64_t);
    void (*close_session)(APerformanceHintSession *);
    int (*set_threads)(APerformanceHintSession *, const pid_t *, size_t);                     // Android 14
    AWorkDuration *(*wd_create)(void);                                                         // Android 15
    void (*wd_release)(AWorkDuration *);
    void (*wd_start)(AWorkDuration *, int64_t);
    void (*wd_total)(AWorkDuration *, int64_t);
    void (*wd_cpu)(AWorkDuration *, int64_t);
    void (*wd_gpu)(AWorkDuration *, int64_t);
    int (*report2)(APerformanceHintSession *, AWorkDuration *);
    int (*notify_increase)(APerformanceHintSession *, bool, bool, const char *); // Android 16
} api;

struct perf_hint {
    APerformanceHintSession *session;
    AWorkDuration *work;
    int64_t target_ns, scanned_ns;
    int32_t tids[MAX_TIDS];
    size_t ntids;
    int refused; // Android would not take the desktop's threads: logged once
};

static void load(void) {
    if (api.loaded) return;
    api.loaded = 1;
    void *lib = dlopen("libandroid.so", RTLD_NOW);
    if (!lib) return;
#define SYM(field, name) *(void **) &api.field = dlsym(lib, name)
    SYM(get_manager, "APerformanceHint_getManager");
    SYM(create_session, "APerformanceHint_createSession");
    SYM(update_target, "APerformanceHint_updateTargetWorkDuration");
    SYM(report, "APerformanceHint_reportActualWorkDuration");
    SYM(close_session, "APerformanceHint_closeSession");
    SYM(set_threads, "APerformanceHint_setThreads");
    SYM(wd_create, "AWorkDuration_create");
    SYM(wd_release, "AWorkDuration_release");
    SYM(wd_start, "AWorkDuration_setWorkPeriodStartTimestampNanos");
    SYM(wd_total, "AWorkDuration_setActualTotalDurationNanos");
    SYM(wd_cpu, "AWorkDuration_setActualCpuDurationNanos");
    SYM(wd_gpu, "AWorkDuration_setActualGpuDurationNanos");
    SYM(report2, "APerformanceHint_reportActualWorkDuration2");
    SYM(notify_increase, "APerformanceHint_notifyWorkloadIncrease");
#undef SYM
    if (!api.wd_create || !api.wd_release || !api.wd_start || !api.wd_total || !api.wd_cpu || !api.wd_gpu)
        api.report2 = NULL;
}

static int read_comm(const char *path, char *out, size_t len) {
    FILE *f = fopen(path, "re");
    if (!f) return -1;
    int ok = fgets(out, (int) len, f) != NULL;
    fclose(f);
    if (!ok) return -1;
    out[strcspn(out, "\n")] = 0;
    return 0;
}

static int cmp_tid(const void *a, const void *b) {
    int32_t x = *(const int32_t *) a, y = *(const int32_t *) b;
    return (x > y) - (x < y);
}

// The desktop's frame threads, sorted, this thread first among equals.
static size_t find_threads(int32_t *tids) {
    size_t n = 0;
    tids[n++] = gettid();
    uid_t uid = getuid();
    DIR *proc = opendir("/proc");
    if (!proc) return n;
    struct dirent *e;
    char path[64], comm[32];
    while ((e = readdir(proc)) && n < MAX_TIDS) {
        char *end;
        long pid = strtol(e->d_name, &end, 10);
        if (*end || pid <= 0 || pid == getpid()) continue;
        struct stat st;
        snprintf(path, sizeof path, "/proc/%ld", pid);
        if (stat(path, &st) != 0 || st.st_uid != uid) continue;
        snprintf(path, sizeof path, "/proc/%ld/comm", pid);
        if (read_comm(path, comm, sizeof comm) != 0) continue;
        int shell = !strcmp(comm, "quickshell");
        if (!shell && strcmp(comm, "Hyprland") && strcmp(comm, "libproot.so")) continue;
        tids[n++] = (int32_t) pid; // the main thread
        if (!shell) continue;
        // The shell's render threads (Qt Quick's QSGRenderThread, or the software one).
        snprintf(path, sizeof path, "/proc/%ld/task", pid);
        DIR *task = opendir(path);
        if (!task) continue;
        struct dirent *t;
        while ((t = readdir(task)) && n < MAX_TIDS) {
            long tid = strtol(t->d_name, &end, 10);
            if (*end || tid <= 0 || tid == pid) continue;
            char tpath[96];
            snprintf(tpath, sizeof tpath, "/proc/%ld/task/%ld/comm", pid, tid);
            if (read_comm(tpath, comm, sizeof comm) == 0 && !strncmp(comm, "QSG", 3)) tids[n++] = (int32_t) tid;
        }
        closedir(task);
    }
    closedir(proc);
    qsort(tids, n, sizeof *tids, cmp_tid);
    return n;
}

struct perf_hint *perf_hint_create(void) {
    load();
    if (!api.get_manager || !api.create_session || !api.report || !api.close_session) return NULL;
    struct perf_hint *h = calloc(1, sizeof *h);
    h->target_ns = 16666667;
    return h;
}

void perf_hint_destroy(struct perf_hint *h) {
    if (!h) return;
    if (h->session) api.close_session(h->session);
    if (h->work) api.wd_release(h->work);
    free(h);
}

void perf_hint_threads(struct perf_hint *h, int64_t now_ns, int force) {
    if (!h || (!force && now_ns - h->scanned_ns < 3000000000LL)) return;
    h->scanned_ns = now_ns;
    int32_t tids[MAX_TIDS];
    size_t n = find_threads(tids);
    if (h->session && n == h->ntids && !memcmp(tids, h->tids, n * sizeof *tids)) return;
    if (h->session && api.set_threads && api.set_threads(h->session, (const pid_t *) tids, n) == 0) {
        memcpy(h->tids, tids, n * sizeof *tids);
        h->ntids = n;
        return;
    }
    if (h->session) api.close_session(h->session);
    h->session = api.create_session(api.get_manager(), tids, n, h->target_ns);
    if (!h->session && n > 1) {
        if (!h->refused) LOGI("performance hints: Android refused the desktop's %zu threads", n - 1);
        h->refused = 1;
        n = 1; // this thread alone still helps the frame's last step
        tids[0] = gettid();
        h->session = api.create_session(api.get_manager(), tids, 1, h->target_ns);
    }
    memcpy(h->tids, tids, n * sizeof *tids);
    h->ntids = h->session ? n : 0;
    if (h->session) LOGI("performance hints: %zu threads, target %.1f ms", n, h->target_ns / 1e6);
}

void perf_hint_target(struct perf_hint *h, int64_t period_ns) {
    if (!h || period_ns <= 0 || llabs(period_ns - h->target_ns) < 500000) return;
    h->target_ns = period_ns;
    if (h->session && api.update_target) api.update_target(h->session, period_ns);
}

void perf_hint_frame(struct perf_hint *h, int64_t start_ns, int64_t duration_ns) {
    if (!h || !h->session || duration_ns <= 0) return;
    // Which of CPU and GPU held the frame back is not known here: both are told it took this long.
    if (api.report2) {
        if (!h->work) h->work = api.wd_create();
        if (h->work) {
            api.wd_start(h->work, start_ns);
            api.wd_total(h->work, duration_ns);
            api.wd_cpu(h->work, duration_ns);
            api.wd_gpu(h->work, duration_ns);
            if (api.report2(h->session, h->work) == 0) return;
        }
    }
    api.report(h->session, duration_ns);
}

void perf_hint_boost(struct perf_hint *h, int64_t now_ns) {
    if (!h || !h->session) return;
    // A finger went down: work is coming. Without the Android 16 call, a late frame says the same.
    if (api.notify_increase && api.notify_increase(h->session, true, true, "touch") == 0) return;
    perf_hint_frame(h, now_ns, 2 * h->target_ns);
}
