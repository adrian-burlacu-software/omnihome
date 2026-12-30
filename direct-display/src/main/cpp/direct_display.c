// Omnihome direct display: the Android half (MIT).
//
// Hyprland, on the aquamarine in the guest's /etc/phoshdroid/lib-direct/ (its backend is
// rootfs/graphics-runtime/patches/aquamarine-direct-display.patch), draws straight into
// Android's display buffers: no X server, no nested compositor, no copy. This side owns a small
// pool of AHardwareBuffers, lends one at a time over a Unix socket, and puts each finished one on
// screen with an ASurfaceTransaction:
//
//   app -> compositor  HELLO (size, buffer count), then every buffer
//                      (AHardwareBuffer_sendHandleToUnixSocket)
//   app -> compositor  REQUEST: draw into buffer i, after this release fence (if any)
//   compositor -> app  DONE: buffer i is drawn, readable once this acquire fence signals
//   app -> compositor  TOUCH and KEY: the screen's touches and the keyboard's keys
//
// The session starts with the desktop, before there is anything to show it on: the compositor
// must draw for the desktop to come up at all. Until a surface is attached the newest frame is
// kept, and shown the moment one is. Fences go both ways as sync_files attached to the message; a
// buffer is lent again only after Android hands it back: its own release callback on Android 16+
// (ASurfaceTransaction_setBufferWithRelease), else the previous buffer's release fence when the
// next frame's transaction completes (ASurfaceTransactionStats_getPreviousReleaseFenceFd). Frames are lent on the display's vsync (AChoreographer), at most two in flight.
// Android takes one buffer per vsync and drops all but the newest of those that came since, so a
// frame goes to Android only once the one before it is taken (its commit callback); one that is
// done sooner waits for that, and then shows a vsync later instead of being dropped.
//
// Everything runs on one looper thread; Android's callbacks and the app's calls, which arrive on
// other threads, are passed to it through a pipe. Input is sent from the caller's thread under
// conn_mu, the only lock around the connection.
#define _GNU_SOURCE
#include <android/choreographer.h>
#include <android/hardware_buffer.h>
#include <android/log.h>
#include <android/looper.h>
#include <android/native_window_jni.h>
#include <android/surface_control.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <limits.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

#include "perf_hint.h"

#define TAG "OmnihomeDirectDisplay"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

// The wire format; the backend (Android.hpp) carries the same definitions.
#define OHD_MAGIC 0x4f484431u /* "OHD1" */
#define OHD_VERSION 1
struct ohd_hello { uint32_t magic, version, width, height, nbuf, reserved; };
enum { OHD_REQUEST = 1, OHD_DONE = 2, OHD_TOUCH = 3, OHD_KEY = 4 };
#define OHD_HAS_FENCE 1u
struct ohd_msg { uint32_t type, seq, idx, flags; int64_t t_ns; };
struct ohd_input { uint32_t type, seq; int32_t id; uint32_t action; int64_t t_ns; float x, y; uint32_t code, reserved; };

#define NBUF 4      // with Android (on screen, next) and lent to draw into
#define IN_FLIGHT 2 // frames lent to the compositor or queued to Android but not yet latched

typedef void (*release_fn)(void *context, int release_fence_fd);
typedef void (*set_buffer_with_release_fn)(ASurfaceTransaction *, ASurfaceControl *, AHardwareBuffer *, int, void *,
                                           release_fn);

// FREE: ours; LENT: the compositor's; QUEUED: Android's; KEPT: the newest frame, kept for a
// surface that is not there yet (its acquire fence in kept_fd); HELD: a finished frame waiting
// for Android to take the one before it (its acquire fence in held_fd).
enum { FREE, LENT, QUEUED, KEPT, HELD };
// shows counts the times the buffer went up; a release names the showing it ends (gen).
struct buffer { AHardwareBuffer *ahb; int state; int release_fd; int64_t requested_ns, done_ns; uint32_t shows; };

// What Android's callbacks need, kept apart from the session: a callback can still arrive
// after the session has ended, and then finds `dead` set. Never freed (a few bytes a session).
struct mailbox { pthread_mutex_t mu; int fd; int dead; };
enum { EV_RELEASED = 1, EV_COMPLETED, EV_STOP, EV_ATTACH, EV_DETACH, EV_COMMITTED, EV_TOUCH_DOWN };
struct event { int type, idx, fd; int64_t t_ns; void *ptr; };
// prev, prev_gen: before Android 16, the buffer this transaction takes off the screen (or -1), and
// its showing, released from on_complete.
struct callback_ctx { struct mailbox *box; int idx; uint32_t gen; int prev; uint32_t prev_gen; };

struct session {
    ANativeWindow *window;
    ASurfaceControl *sc;
    int width, height, stride;
    // The surface's size. Larger than the buffers when they are drawn smaller (a CPU-drawn desktop
    // at half each axis): Android's compositor scales them up to it, for free.
    int shown_width, shown_height;
    char path[PATH_MAX];
    int listener, conn, dirfd, wake[2];
    struct mailbox *box;
    pthread_t thread;
    ALooper *looper;
    AChoreographer *choreographer;
    int vsync_posted, stopping;
    struct buffer buf[NBUF];
    int kept, kept_fd; // the newest frame while there is no surface, or -1
    int held, held_fd; // a finished frame waiting for Android to take the one before it, or -1
    int uncommitted;   // transactions Android has not taken yet
    int64_t applied_ns; // when the newest of them was applied
    struct perf_hint *hint;     // Android's performance hints for the frame threads (perf_hint.c)
    int64_t last_done_ns;       // when the compositor's previous frame came
    int64_t last_vsync_ns, vsync_deltas[8];
    int vsync_idx;
    int front;         // the buffer on screen (the last one shown), or -1
    uint32_t seq, input_seq;
    int lent, pending; // buffers with the compositor; transactions not yet completed
    long frames, window_frames;
    int64_t window_start, connected_ns;
    double fps;
};

static set_buffer_with_release_fn set_buffer_with_release;
// This session's: Android 16's call, or NULL for the older way (also forced, for testing it).
static set_buffer_with_release_fn with_release;
static pthread_mutex_t conn_mu = PTHREAD_MUTEX_INITIALIZER; // s->conn, for the input senders
static pthread_mutex_t status_mu = PTHREAD_MUTEX_INITIALIZER;
static char status_text[512] = "Not started.";
static volatile long total_frames; // frames drawn by the compositor since the session started
static volatile double current_fps;
static volatile int64_t last_frame_ns;
static volatile int connected;
static volatile long connections; // compositor connections since the session started
static struct session *current;

static int64_t now_ns(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000000000LL + t.tv_nsec;
}

static void set_status(const char *fmt, ...) __attribute__((format(printf, 1, 2)));
static void set_status(const char *fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    pthread_mutex_lock(&status_mu);
    vsnprintf(status_text, sizeof status_text, fmt, ap);
    pthread_mutex_unlock(&status_mu);
    va_end(ap);
}

static void post(struct mailbox *box, struct event ev) {
    pthread_mutex_lock(&box->mu);
    if (box->dead || write(box->fd, &ev, sizeof ev) != (ssize_t) sizeof ev) {
        if (ev.fd >= 0) close(ev.fd);
        if (ev.type == EV_ATTACH && ev.ptr) ANativeWindow_release(ev.ptr);
    }
    pthread_mutex_unlock(&box->mu);
}

// Android: this buffer may be reused once release_fd signals (Android 16+, any thread).
static void on_release(void *context, int release_fd) {
    struct callback_ctx *c = context;
    post(c->box, (struct event){EV_RELEASED, c->idx, release_fd, c->gen, NULL});
    free(c);
}

// Android: the transaction that shows buffer idx was taken for the next vsync (any thread).
static void on_commit(void *context, ASurfaceTransactionStats *stats) {
    (void) stats;
    struct callback_ctx *c = context;
    post(c->box, (struct event){EV_COMMITTED, c->idx, -1, 0, NULL});
    free(c);
}

// Android: the transaction that showed buffer idx was presented (any thread). Before Android 16
// it also hands back the buffer it replaced, with that buffer's release fence.
static void on_complete(void *context, ASurfaceTransactionStats *stats) {
    struct callback_ctx *c = context;
    if (c->prev >= 0) {
        // Asked of the transaction's own surface control: one it does not hold aborts the app.
        ASurfaceControl **list = NULL;
        size_t n = 0;
        ASurfaceTransactionStats_getASurfaceControls(stats, &list, &n);
        int fd = n > 0 ? ASurfaceTransactionStats_getPreviousReleaseFenceFd(stats, list[0]) : -1;
        if (list) ASurfaceTransactionStats_releaseASurfaceControls(list);
        post(c->box, (struct event){EV_RELEASED, c->prev, fd, c->prev_gen, NULL});
    }
    post(c->box, (struct event){EV_COMPLETED, c->idx, -1, ASurfaceTransactionStats_getLatchTime(stats), NULL});
    free(c);
}

static int send_with_fd(int sock, const void *data, size_t len, int fd) {
    struct iovec iov = {.iov_base = (void *) data, .iov_len = len};
    char cbuf[CMSG_SPACE(sizeof(int))];
    struct msghdr msg = {.msg_iov = &iov, .msg_iovlen = 1};
    if (fd >= 0) {
        memset(cbuf, 0, sizeof cbuf);
        msg.msg_control = cbuf;
        msg.msg_controllen = sizeof cbuf;
        struct cmsghdr *c = CMSG_FIRSTHDR(&msg);
        c->cmsg_level = SOL_SOCKET;
        c->cmsg_type = SCM_RIGHTS;
        c->cmsg_len = CMSG_LEN(sizeof(int));
        memcpy(CMSG_DATA(c), &fd, sizeof(int));
    }
    return sendmsg(sock, &msg, MSG_NOSIGNAL) == (ssize_t) len ? 0 : -1;
}

static void update_status(struct session *s) {
    if (s->conn < 0)
        set_status("waiting for the desktop (%dx%d)", s->width, s->height);
    else
        set_status("%.0f fps%s", s->fps, s->sc ? "" : ", not on screen");
}

static void drop_kept(struct session *s) {
    if (s->kept < 0) return;
    s->buf[s->kept].state = FREE;
    if (s->kept_fd >= 0) close(s->kept_fd);
    s->kept = s->kept_fd = -1;
}

static void drop_held(struct session *s) {
    if (s->held < 0) return;
    s->buf[s->held].state = FREE;
    if (s->held_fd >= 0) close(s->held_fd);
    s->held = s->held_fd = -1;
}

static void drop_connection(struct session *s, const char *why) {
    if (s->conn < 0) return;
    LOGI("desktop disconnected: %s", why);
    ALooper_removeFd(s->looper, s->conn);
    pthread_mutex_lock(&conn_mu);
    close(s->conn);
    s->conn = -1;
    pthread_mutex_unlock(&conn_mu);
    connected = 0;
    // Buffers the compositor held come back unfenced; Android's still come back through on_release.
    for (int i = 0; i < NBUF; i++)
        if (s->buf[i].state == LENT) s->buf[i].state = FREE;
    s->lent = 0;
    update_status(s);
}

static void request_frames(struct session *s, int64_t vsync_ns) {
    while (s->conn >= 0 && s->lent + s->pending + (s->held >= 0) < IN_FLIGHT) {
        int idx = -1;
        for (int i = 0; i < NBUF; i++)
            if (s->buf[i].state == FREE) { idx = i; break; }
        if (idx < 0) return;
        struct buffer *b = &s->buf[idx];
        struct ohd_msg m = {OHD_REQUEST, ++s->seq, (uint32_t) idx, b->release_fd >= 0 ? OHD_HAS_FENCE : 0, vsync_ns};
        pthread_mutex_lock(&conn_mu);
        int r = send_with_fd(s->conn, &m, sizeof m, b->release_fd);
        pthread_mutex_unlock(&conn_mu);
        if (r != 0) {
            drop_connection(s, strerror(errno));
            return;
        }
        if (b->release_fd >= 0) close(b->release_fd);
        b->release_fd = -1;
        b->state = LENT;
        b->requested_ns = now_ns();
        s->lent++;
    }
}

static void show(struct session *s, int idx, int acquire_fd);

// The display's period: the shortest of the last 8 vsync intervals (a late callback only lengthens one).
static void note_vsync(struct session *s, int64_t frame_ns) {
    int64_t d = frame_ns - s->last_vsync_ns;
    s->last_vsync_ns = frame_ns;
    if (d < 2000000 || d > 100000000) return;
    s->vsync_deltas[s->vsync_idx++ % 8] = d;
    int64_t period = 0;
    for (int i = 0; i < 8; i++)
        if (s->vsync_deltas[i] && (!period || s->vsync_deltas[i] < period)) period = s->vsync_deltas[i];
    if (s->vsync_idx >= 8) perf_hint_target(s->hint, period);
}

static void on_vsync(int64_t frame_ns, void *data) {
    struct session *s = data;
    s->vsync_posted = 0;
    note_vsync(s, frame_ns);
    if (s->stopping || s->conn < 0) return;
    // A commit callback that never came must not hold the screen still.
    if (s->held >= 0 && s->sc && now_ns() - s->applied_ns > 100000000LL) {
        int idx = s->held, fd = s->held_fd;
        s->held = s->held_fd = -1;
        s->uncommitted = 0;
        show(s, idx, fd);
    }
    request_frames(s, frame_ns);
    AChoreographer_postFrameCallback64(s->choreographer, on_vsync, s);
    s->vsync_posted = 1;
}

static void count_frame(struct session *s) {
    s->frames++;
    s->window_frames++;
    total_frames++;
    int64_t now = now_ns();
    last_frame_ns = now;
    if (now - s->window_start >= 500000000LL) {
        s->fps = s->window_frames * 1e9 / (double) (now - s->window_start);
        current_fps = s->fps;
        s->window_frames = 0;
        s->window_start = now;
        update_status(s);
    }
}

static void show(struct session *s, int idx, int acquire_fd) {
    struct buffer *b = &s->buf[idx];
    ASurfaceTransaction *t = ASurfaceTransaction_create();
    struct callback_ctx *rel = malloc(sizeof *rel), *done = malloc(sizeof *done), *commit = malloc(sizeof *commit);
    b->shows++;
    *rel = (struct callback_ctx){s->box, idx, b->shows, -1, 0};
    *done = (struct callback_ctx){s->box, idx, b->shows, -1, 0};
    *commit = (struct callback_ctx){s->box, idx, b->shows, -1, 0};
    if (with_release) {
        with_release(t, s->sc, b->ahb, acquire_fd, rel, on_release);
    } else {
        // Before Android 16: the frame on screen comes back when this one has replaced it.
        free(rel);
        ASurfaceTransaction_setBuffer(t, s->sc, b->ahb, acquire_fd);
        if (s->front >= 0 && s->front != idx) {
            done->prev = s->front;
            done->prev_gen = s->buf[s->front].shows;
        }
    }
    ASurfaceTransaction_setVisibility(t, s->sc, ASURFACE_TRANSACTION_VISIBILITY_SHOW);
    ASurfaceTransaction_setCrop(t, s->sc, &(ARect){0, 0, s->width, s->height});
    if (s->shown_width != s->width || s->shown_height != s->height)
        ASurfaceTransaction_setScale(t, s->sc, (float) s->shown_width / s->width, (float) s->shown_height / s->height);
    ASurfaceTransaction_setBufferTransparency(t, s->sc, ASURFACE_TRANSACTION_TRANSPARENCY_OPAQUE);
    ASurfaceTransaction_setOnComplete(t, done, on_complete);
    ASurfaceTransaction_setOnCommit(t, commit, on_commit);
    ASurfaceTransaction_apply(t);
    s->uncommitted++;
    s->applied_ns = now_ns();
    ASurfaceTransaction_delete(t);
    b->state = QUEUED;
    b->done_ns = now_ns();
    s->pending++;
    s->front = idx;
}

// A finished frame: on screen if there is one (after the one before it is taken: held until
// then, the newer of two held replacing the older), else kept as the newest (the older is free).
static void frame_done(struct session *s, int idx, int acquire_fd) {
    if (s->sc && s->uncommitted > 0) {
        drop_held(s);
        s->buf[idx].state = HELD;
        s->held = idx;
        s->held_fd = acquire_fd;
        return;
    }
    if (s->sc) {
        show(s, idx, acquire_fd);
        return;
    }
    drop_kept(s);
    s->buf[idx].state = KEPT;
    s->kept = idx;
    s->kept_fd = acquire_fd;
    count_frame(s);
}

static int on_conn(int fd, int events, void *data) {
    struct session *s = data;
    if (events & (ALOOPER_EVENT_HANGUP | ALOOPER_EVENT_ERROR)) {
        drop_connection(s, "hung up");
        return 0;
    }
    struct ohd_msg m;
    char cbuf[CMSG_SPACE(sizeof(int) * 4)];
    struct iovec iov = {.iov_base = &m, .iov_len = sizeof m};
    struct msghdr msg = {.msg_iov = &iov, .msg_iovlen = 1, .msg_control = cbuf, .msg_controllen = sizeof cbuf};
    ssize_t n = recvmsg(fd, &msg, MSG_CMSG_CLOEXEC | MSG_DONTWAIT);
    if (n < 0 && (errno == EAGAIN || errno == EINTR)) return 1;
    int fence = -1;
    for (struct cmsghdr *c = CMSG_FIRSTHDR(&msg); c; c = CMSG_NXTHDR(&msg, c))
        if (c->cmsg_level == SOL_SOCKET && c->cmsg_type == SCM_RIGHTS) {
            int k = (int) ((c->cmsg_len - CMSG_LEN(0)) / sizeof(int));
            int *fds = (int *) CMSG_DATA(c);
            for (int i = 0; i < k; i++) {
                if (fence < 0) fence = fds[i];
                else close(fds[i]);
            }
        }
    if (n != (ssize_t) sizeof m || m.type != OHD_DONE || m.idx >= NBUF || s->buf[m.idx].state != LENT) {
        if (fence >= 0) close(fence);
        drop_connection(s, n == 0 ? "closed" : "unexpected message");
        return 0;
    }
    s->lent--;
    // How long this frame took, from the one before: what Android's clocks are steered by. A gap
    // over 100 ms is the desktop resting, not a slow frame.
    int64_t now = now_ns();
    if (s->last_done_ns && now - s->last_done_ns < 100000000LL) perf_hint_frame(s->hint, s->last_done_ns, now - s->last_done_ns);
    s->last_done_ns = now;
    perf_hint_threads(s->hint, now, 0);
    if (!(m.flags & OHD_HAS_FENCE) && fence >= 0) {
        close(fence);
        fence = -1;
    }
    frame_done(s, (int) m.idx, fence);
    return 1;
}

static int send_hello(struct session *s) {
    struct ohd_hello h = {OHD_MAGIC, OHD_VERSION, (uint32_t) s->width, (uint32_t) s->height, NBUF, 0};
    if (send(s->conn, &h, sizeof h, MSG_NOSIGNAL) != (ssize_t) sizeof h) return -1;
    for (int i = 0; i < NBUF; i++)
        if (AHardwareBuffer_sendHandleToUnixSocket(s->buf[i].ahb, s->conn) != 0) return -1;
    return 0;
}

static int on_listener(int fd, int events, void *data) {
    struct session *s = data;
    int c = accept4(fd, NULL, NULL, SOCK_CLOEXEC);
    if (c < 0) return 1;
    if (s->conn >= 0) drop_connection(s, "a new compositor connected"); // a restarted desktop
    drop_kept(s);
    drop_held(s);
    pthread_mutex_lock(&conn_mu);
    s->conn = c;
    pthread_mutex_unlock(&conn_mu);
    if (send_hello(s) != 0) {
        drop_connection(s, "could not send the buffers");
        return 1;
    }
    ALooper_addFd(s->looper, c, 0, ALOOPER_EVENT_INPUT, on_conn, s);
    s->window_frames = 0;
    s->window_start = s->connected_ns = now_ns();
    s->fps = 0;
    connected = 1;
    connections++;
    LOGI("compositor connected");
    s->last_done_ns = 0;
    perf_hint_threads(s->hint, now_ns(), 1);
    update_status(s);
    if (!s->vsync_posted) {
        AChoreographer_postFrameCallback64(s->choreographer, on_vsync, s);
        s->vsync_posted = 1;
    }
    return 1;
}

static void detach(struct session *s) {
    if (!s->sc) return;
    // A held frame is the newest: it goes up first when a surface returns.
    if (s->held >= 0) {
        drop_kept(s);
        s->buf[s->held].state = KEPT;
        s->kept = s->held;
        s->kept_fd = s->held_fd;
        s->held = s->held_fd = -1;
        count_frame(s);
    }
    s->uncommitted = 0; // the old surface's callbacks no longer hold anything back
    // The frame on screen stays ours, to go straight back up when a surface returns: an idle
    // desktop draws nothing new, and the screen would stay black until it did. Android still
    // hands it back (on_release), which then only records the release fence.
    if (s->front >= 0 && s->kept < 0 && s->buf[s->front].state == QUEUED) {
        s->buf[s->front].state = KEPT;
        s->kept = s->front;
        s->kept_fd = -1; // drawn long ago
    }
    // Before Android 16 nothing hands back what the old surface still held (no frame replaces it
    // there): it is ours again, and a late release of it is stale (a new showing).
    if (!with_release) {
        for (int i = 0; i < NBUF; i++) {
            if (s->buf[i].state == QUEUED) {
                s->buf[i].state = FREE;
                s->buf[i].shows++;
            }
        }
    }
    s->front = -1;
    ASurfaceTransaction *t = ASurfaceTransaction_create();
    ASurfaceTransaction_reparent(t, s->sc, NULL);
    ASurfaceTransaction_apply(t);
    ASurfaceTransaction_delete(t);
    ASurfaceControl_release(s->sc);
    s->sc = NULL;
    if (s->window) ANativeWindow_release(s->window);
    s->window = NULL;
    update_status(s);
}

static int on_wake(int fd, int events, void *data) {
    struct session *s = data;
    struct event ev;
    while (read(fd, &ev, sizeof ev) == (ssize_t) sizeof ev) {
        if (ev.type == EV_STOP) {
            s->stopping = 1;
            ALooper_wake(s->looper);
        } else if (ev.type == EV_ATTACH) {
            detach(s);
            s->window = ev.ptr;
            s->sc = ASurfaceControl_createFromWindow(s->window, "omnihome-direct-display");
            if (!s->sc) {
                LOGI("no surface control for the window");
                ANativeWindow_release(s->window);
                s->window = NULL;
            } else if (s->kept >= 0) {
                // The newest frame goes up at once; it was counted when it arrived.
                int idx = s->kept, fd = s->kept_fd;
                s->kept = s->kept_fd = -1;
                show(s, idx, fd);
                s->frames--, s->window_frames--, total_frames--;
            }
            update_status(s);
        } else if (ev.type == EV_DETACH) {
            detach(s);
        } else if (ev.type == EV_RELEASED && ev.idx >= 0 && ev.idx < NBUF) {
            struct buffer *b = &s->buf[ev.idx];
            // A release from a surface that is gone can come after the buffer went up again on
            // the new one (Home pressed in quick succession): it must not free the frame on
            // screen, or the next return finds none to show and stays black until the desktop
            // draws again.
            if ((uint32_t) ev.t_ns != b->shows) {
                if (ev.fd >= 0) close(ev.fd);
                continue;
            }
            if (b->release_fd >= 0) close(b->release_fd);
            b->release_fd = ev.fd;
            if (b->state == QUEUED) b->state = FREE; // a KEPT one stays kept
        } else if (ev.type == EV_TOUCH_DOWN) {
            perf_hint_boost(s->hint, now_ns());
        } else if (ev.type == EV_COMMITTED) {
            if (s->uncommitted > 0) s->uncommitted--;
            if (s->uncommitted == 0 && s->held >= 0 && s->sc) {
                int idx = s->held, fd = s->held_fd;
                s->held = s->held_fd = -1;
                show(s, idx, fd);
            }
        } else if (ev.type == EV_COMPLETED && ev.idx >= 0 && ev.idx < NBUF) {
            s->pending--;
            count_frame(s);
        }
    }
    return 1;
}

// A Unix socket path holds at most 107 characters and the app's data directory uses most of
// them, so a long path is bound through its directory's descriptor: /proc/self/fd/<n>/<name>.
static int listen_at(struct session *s) {
    struct sockaddr_un addr = {.sun_family = AF_UNIX};
    const char *slash = strrchr(s->path, '/');
    if (strlen(s->path) < sizeof addr.sun_path) {
        strcpy(addr.sun_path, s->path);
    } else if (slash && slash != s->path) {
        char dir[PATH_MAX];
        snprintf(dir, sizeof dir, "%.*s", (int) (slash - s->path), s->path);
        s->dirfd = open(dir, O_PATH | O_DIRECTORY | O_CLOEXEC);
        if (s->dirfd < 0) return -1;
        int k = snprintf(addr.sun_path, sizeof addr.sun_path, "/proc/self/fd/%d%s", s->dirfd, slash);
        if (k < 0 || (size_t) k >= sizeof addr.sun_path) return -1;
    } else {
        return -1;
    }
    unlink(s->path);
    s->listener = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    if (s->listener < 0) return -1;
    if (bind(s->listener, (struct sockaddr *) &addr, sizeof addr) != 0 || listen(s->listener, 1) != 0) return -1;
    return 0;
}

static void *thread_main(void *data) {
    struct session *s = data;
    s->looper = ALooper_prepare(0);
    s->choreographer = AChoreographer_getInstance();
    s->hint = perf_hint_create();
    ALooper_addFd(s->looper, s->listener, 0, ALOOPER_EVENT_INPUT, on_listener, s);
    ALooper_addFd(s->looper, s->wake[0], 0, ALOOPER_EVENT_INPUT, on_wake, s);
    update_status(s);
    while (!s->stopping) ALooper_pollOnce(-1, NULL, NULL, NULL);
    drop_connection(s, "stopping");
    detach(s);
    ALooper_removeFd(s->looper, s->listener);
    ALooper_removeFd(s->looper, s->wake[0]);
    perf_hint_destroy(s->hint);
    s->hint = NULL;
    return NULL;
}

static void destroy(struct session *s) {
    if (s->box) {
        pthread_mutex_lock(&s->box->mu);
        s->box->dead = 1;
        pthread_mutex_unlock(&s->box->mu);
    }
    drop_kept(s);
    drop_held(s);
    for (int i = 0; i < NBUF; i++) {
        if (s->buf[i].ahb) AHardwareBuffer_release(s->buf[i].ahb);
        if (s->buf[i].release_fd >= 0) close(s->buf[i].release_fd);
    }
    if (s->listener >= 0) {
        close(s->listener);
        unlink(s->path);
    }
    if (s->dirfd >= 0) close(s->dirfd);
    if (s->wake[0] >= 0) close(s->wake[0]);
    if (s->wake[1] >= 0) close(s->wake[1]); // the mailbox's copy; its `dead` flag stops later writes
    free(s);
}

#define JNI(name) Java_com_phoshdroid_app_direct_DirectDisplay_##name

JNIEXPORT jstring JNICALL JNI(nativeStart)(JNIEnv *env, jclass cls, jint width, jint height, jint divisor, jboolean legacy, jstring jpath) {
    if (current) return (*env)->NewStringUTF(env, "a direct display session is already running"); // stop it first
    // Android 16+ hands each buffer back itself; before it, show() asks for the replaced one.
    if (!set_buffer_with_release) {
        void *lib = dlopen("libandroid.so", RTLD_NOW);
        if (lib) set_buffer_with_release = (set_buffer_with_release_fn) dlsym(lib, "ASurfaceTransaction_setBufferWithRelease");
    }
    with_release = legacy ? NULL : set_buffer_with_release;
    struct session *s = calloc(1, sizeof *s);
    s->listener = s->conn = s->dirfd = s->wake[0] = s->wake[1] = -1;
    s->kept = s->kept_fd = s->front = s->held = s->held_fd = -1;
    for (int i = 0; i < NBUF; i++) s->buf[i].release_fd = -1;
    // Buffers of the surface's size over [divisor] each axis; the compositor gets that size.
    if (divisor < 1) divisor = 1;
    s->shown_width = width;
    s->shown_height = height;
    s->width = width = (width + divisor - 1) / divisor;
    s->height = height = (height + divisor - 1) / divisor;
    const char *p = (*env)->GetStringUTFChars(env, jpath, NULL);
    snprintf(s->path, sizeof s->path, "%s", p);
    (*env)->ReleaseStringUTFChars(env, jpath, p);
    char err[256] = "";
    // AMD's GPUs (RADV on Xclipse) want an image's rows on 256-byte boundaries, and a 1080-pixel
    // row is not one, so the buffers are a little wider than the screen (a multiple of 64 pixels)
    // and shown cropped. The compositor draws the visible part, HELLO's width and height.
    AHardwareBuffer_Desc d = {
        .width = (uint32_t) ((width + 63) & ~63), .height = (uint32_t) height, .layers = 1,
        .format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM,
        // CPU_READ_RARELY asks for plain rows: on the Galaxy S26 FE, screen-sized buffers without it
        // come out in AMD's tiled block order (stride 0), which nothing on the desktop side can
        // draw into as rows. Speaking the tiled layout is a later optimisation.
        .usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT |
                 AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY | AHARDWAREBUFFER_USAGE_CPU_READ_RARELY,
    };
    for (int i = 0; i < NBUF; i++)
        if (AHardwareBuffer_allocate(&d, &s->buf[i].ahb) != 0) {
            snprintf(err, sizeof err, "could not allocate buffer %d", i);
            goto fail;
        }
    AHardwareBuffer_Desc got;
    AHardwareBuffer_describe(s->buf[0].ahb, &got);
    s->stride = (int) got.stride;
    LOGI("buffers %ux%u, stride %u px", got.width, got.height, got.stride);
    if (pipe2(s->wake, O_CLOEXEC | O_NONBLOCK) != 0 || listen_at(s) != 0) {
        snprintf(err, sizeof err, "could not listen on %s: %s", s->path, strerror(errno));
        goto fail;
    }
    s->box = calloc(1, sizeof *s->box);
    pthread_mutex_init(&s->box->mu, NULL);
    s->box->fd = s->wake[1];
    if (pthread_create(&s->thread, NULL, thread_main, s) != 0) {
        snprintf(err, sizeof err, "no thread");
        goto fail;
    }
    total_frames = 0;
    connections = 0;
    current = s;
    return NULL;
fail:
    set_status("%s", err);
    destroy(s);
    return (*env)->NewStringUTF(env, err);
}

JNIEXPORT void JNICALL JNI(nativeAttach)(JNIEnv *env, jclass cls, jobject surface) {
    struct session *s = current;
    if (!s) return;
    ANativeWindow *w = ANativeWindow_fromSurface(env, surface);
    if (w) post(s->box, (struct event){EV_ATTACH, -1, -1, 0, w});
}

JNIEXPORT void JNICALL JNI(nativeDetach)(JNIEnv *env, jclass cls) {
    struct session *s = current;
    if (s) post(s->box, (struct event){EV_DETACH, -1, -1, 0, NULL});
}

JNIEXPORT void JNICALL JNI(nativeStop)(JNIEnv *env, jclass cls) {
    struct session *s = current;
    if (!s) return;
    current = NULL;
    post(s->box, (struct event){EV_STOP, -1, -1, 0, NULL});
    pthread_join(s->thread, NULL);
    destroy(s);
    connected = 0;
    set_status("stopped");
}

static void send_input(struct ohd_input in) {
    struct session *s = current;
    if (!s) return;
    pthread_mutex_lock(&conn_mu);
    if (s->conn >= 0) {
        in.seq = ++s->input_seq;
        if (in.t_ns <= 0) in.t_ns = now_ns();
        send(s->conn, &in, sizeof in, MSG_NOSIGNAL | MSG_DONTWAIT);
        if (in.type == OHD_TOUCH && in.action == 0) post(s->box, (struct event){EV_TOUCH_DOWN, -1, -1, 0, NULL});
    }
    pthread_mutex_unlock(&conn_mu);
}

// t_ns: when the finger was there (MotionEvent's own time, CLOCK_MONOTONIC like now_ns), or 0 for now.
JNIEXPORT void JNICALL JNI(nativeTouch)(JNIEnv *env, jclass cls, jint id, jint action, jfloat x, jfloat y, jlong t_ns) {
    send_input((struct ohd_input){.type = OHD_TOUCH, .id = id, .action = (uint32_t) action, .x = x, .y = y, .t_ns = t_ns});
}

JNIEXPORT void JNICALL JNI(nativeKey)(JNIEnv *env, jclass cls, jint code, jboolean down) {
    send_input((struct ohd_input){.type = OHD_KEY, .action = down ? 1 : 0, .code = (uint32_t) code});
}

JNIEXPORT jlong JNICALL JNI(nativeFrames)(JNIEnv *env, jclass cls) { return total_frames; }

// An idle desktop draws nothing: no frame for a second reads as 0, not the last busy rate.
JNIEXPORT jdouble JNICALL JNI(nativeFps)(JNIEnv *env, jclass cls) {
    return now_ns() - last_frame_ns > 1000000000LL ? 0 : current_fps;
}

JNIEXPORT jlong JNICALL JNI(nativeConnections)(JNIEnv *env, jclass cls) { return connections; }

JNIEXPORT jboolean JNICALL JNI(nativeConnected)(JNIEnv *env, jclass cls) { return connected != 0; }

JNIEXPORT jstring JNICALL JNI(nativeStatus)(JNIEnv *env, jclass cls) {
    pthread_mutex_lock(&status_mu);
    jstring r = (*env)->NewStringUTF(env, status_text);
    pthread_mutex_unlock(&status_mu);
    return r;
}
