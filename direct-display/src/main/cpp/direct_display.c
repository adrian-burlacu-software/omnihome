// Omnihome direct display, stage 1: the Android half (MIT).
//
// Shows frames that the desktop's GPU draws straight into Android's buffers, with no X server
// and no copy. The app owns a small pool of AHardwareBuffers, lends one at a time to the
// desktop's program (omnihome-display-demo) over a Unix socket, and puts each finished one on
// screen with an ASurfaceTransaction:
//
//   app  -> desktop  HELLO (size, buffer count), then every buffer
//                    (AHardwareBuffer_sendHandleToUnixSocket)
//   app  -> desktop  REQUEST: draw into buffer i, after this release fence (if any)
//   desktop -> app   DONE: buffer i is drawn, readable once this acquire fence signals
//
// Fences go both ways as sync_files attached to the message. A buffer is lent again only after
// Android hands it back (ASurfaceTransaction_setBufferWithRelease, Android 16+). Frames are
// requested on the display's vsync (AChoreographer), at most two in flight.
//
// Everything runs on one looper thread; Android's callbacks, which arrive on other threads,
// are passed to it through a pipe.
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

#define TAG "OmnihomeDirectDisplay"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

// The wire format; omnihome-display-demo.c carries the same definitions.
#define OHD_MAGIC 0x4f484431u /* "OHD1" */
#define OHD_VERSION 1
struct ohd_hello { uint32_t magic, version, width, height, nbuf, reserved; };
enum { OHD_REQUEST = 1, OHD_DONE = 2 };
#define OHD_HAS_FENCE 1u
struct ohd_msg { uint32_t type, seq, idx, flags; int64_t t_ns; };

#define NBUF 4      // two with Android (on screen, next), two to draw into
#define IN_FLIGHT 2 // frames lent to the desktop or queued to Android but not yet latched

typedef void (*release_fn)(void *context, int release_fence_fd);
typedef void (*set_buffer_with_release_fn)(ASurfaceTransaction *, ASurfaceControl *, AHardwareBuffer *, int, void *,
                                           release_fn);

enum { FREE, LENT, QUEUED };
struct buffer { AHardwareBuffer *ahb; int state; int release_fd; int64_t requested_ns, done_ns; };

// What Android's callbacks need, kept apart from the session: a callback can still arrive
// after the session has ended, and then finds `dead` set. Never freed (a few bytes a session).
struct mailbox { pthread_mutex_t mu; int fd; int dead; };
enum { EV_RELEASED = 1, EV_COMPLETED, EV_STOP };
struct event { int type, idx, fd; int64_t t_ns; };
struct callback_ctx { struct mailbox *box; int idx; };

struct session {
    ANativeWindow *window;
    ASurfaceControl *sc;
    int width, height, stride;
    char path[PATH_MAX];
    int listener, conn, dirfd, wake[2];
    struct mailbox *box;
    pthread_t thread;
    ALooper *looper;
    AChoreographer *choreographer;
    int vsync_posted, stopping;
    struct buffer buf[NBUF];
    uint32_t seq;
    int lent, pending; // buffers with the desktop; transactions not yet completed
    // statistics, for the status line
    long frames, window_frames;
    int64_t window_start;
    double draw_ms, latch_ms; // moving averages
    double fps;
};

static set_buffer_with_release_fn set_buffer_with_release;
static pthread_mutex_t status_mu = PTHREAD_MUTEX_INITIALIZER;
static char status_text[1024] = "Not started.";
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
    }
    pthread_mutex_unlock(&box->mu);
}

// Android: this buffer may be reused once release_fd signals (Android 16+, any thread).
static void on_release(void *context, int release_fd) {
    struct callback_ctx *c = context;
    post(c->box, (struct event){EV_RELEASED, c->idx, release_fd, 0});
    free(c);
}

// Android: the transaction that showed buffer idx was latched (any thread).
static void on_complete(void *context, ASurfaceTransactionStats *stats) {
    struct callback_ctx *c = context;
    post(c->box, (struct event){EV_COMPLETED, c->idx, -1, ASurfaceTransactionStats_getLatchTime(stats)});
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
    if (s->conn < 0) {
        set_status("Waiting for the desktop.\n\nIn a desktop terminal, run:\nomnihome-display-demo\n\n%dx%d, %d buffers, stride %d px",
                   s->width, s->height, NBUF, s->stride);
        return;
    }
    set_status("%.1f fps  (%ld frames)\ndesktop draws in %.2f ms\nAndroid latches %.2f ms later\n%dx%d, %d buffers, stride %d px, %d lent",
               s->fps, s->frames, s->draw_ms, s->latch_ms, s->width, s->height, NBUF, s->stride, s->lent);
}

static void drop_connection(struct session *s, const char *why) {
    if (s->conn < 0) return;
    LOGI("desktop disconnected: %s", why);
    ALooper_removeFd(s->looper, s->conn);
    close(s->conn);
    s->conn = -1;
    // Buffers the desktop held come back unfenced; Android's still come back through on_release.
    for (int i = 0; i < NBUF; i++)
        if (s->buf[i].state == LENT) s->buf[i].state = FREE;
    s->lent = 0;
    update_status(s);
}

static void request_frames(struct session *s, int64_t vsync_ns) {
    while (s->conn >= 0 && s->lent + s->pending < IN_FLIGHT) {
        int idx = -1;
        for (int i = 0; i < NBUF; i++)
            if (s->buf[i].state == FREE) { idx = i; break; }
        if (idx < 0) return;
        struct buffer *b = &s->buf[idx];
        struct ohd_msg m = {OHD_REQUEST, ++s->seq, (uint32_t) idx, b->release_fd >= 0 ? OHD_HAS_FENCE : 0, vsync_ns};
        if (send_with_fd(s->conn, &m, sizeof m, b->release_fd) != 0) {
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

static void on_vsync(int64_t frame_ns, void *data) {
    struct session *s = data;
    s->vsync_posted = 0;
    if (s->stopping || s->conn < 0) return;
    request_frames(s, frame_ns);
    AChoreographer_postFrameCallback64(s->choreographer, on_vsync, s);
    s->vsync_posted = 1;
}

static void show(struct session *s, int idx, int acquire_fd) {
    struct buffer *b = &s->buf[idx];
    ASurfaceTransaction *t = ASurfaceTransaction_create();
    struct callback_ctx *rel = malloc(sizeof *rel), *done = malloc(sizeof *done);
    *rel = (struct callback_ctx){s->box, idx};
    *done = (struct callback_ctx){s->box, idx};
    set_buffer_with_release(t, s->sc, b->ahb, acquire_fd, rel, on_release);
    ASurfaceTransaction_setVisibility(t, s->sc, ASURFACE_TRANSACTION_VISIBILITY_SHOW);
    ASurfaceTransaction_setCrop(t, s->sc, &(ARect){0, 0, s->width, s->height});
    ASurfaceTransaction_setBufferTransparency(t, s->sc, ASURFACE_TRANSACTION_TRANSPARENCY_OPAQUE);
    ASurfaceTransaction_setOnComplete(t, done, on_complete);
    ASurfaceTransaction_apply(t);
    ASurfaceTransaction_delete(t);
    b->state = QUEUED;
    b->done_ns = now_ns();
    s->pending++;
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
    struct buffer *b = &s->buf[m.idx];
    s->lent--;
    double ms = (now_ns() - b->requested_ns) / 1e6;
    s->draw_ms = s->draw_ms ? s->draw_ms * 0.9 + ms * 0.1 : ms;
    show(s, (int) m.idx, (m.flags & OHD_HAS_FENCE) ? fence : -1);
    if (!(m.flags & OHD_HAS_FENCE) && fence >= 0) close(fence);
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
    if (s->conn >= 0) { // one desktop program at a time
        close(c);
        return 1;
    }
    s->conn = c;
    if (send_hello(s) != 0) {
        drop_connection(s, "could not send the buffers");
        return 1;
    }
    ALooper_addFd(s->looper, c, 0, ALOOPER_EVENT_INPUT, on_conn, s);
    s->frames = s->window_frames = 0;
    s->window_start = now_ns();
    s->fps = 0;
    LOGI("desktop connected");
    update_status(s);
    if (!s->vsync_posted) {
        AChoreographer_postFrameCallback64(s->choreographer, on_vsync, s);
        s->vsync_posted = 1;
    }
    return 1;
}

static int on_wake(int fd, int events, void *data) {
    struct session *s = data;
    struct event ev;
    while (read(fd, &ev, sizeof ev) == (ssize_t) sizeof ev) {
        if (ev.type == EV_STOP) {
            s->stopping = 1;
            ALooper_wake(s->looper);
        } else if (ev.type == EV_RELEASED && ev.idx >= 0 && ev.idx < NBUF) {
            struct buffer *b = &s->buf[ev.idx];
            if (b->release_fd >= 0) close(b->release_fd);
            b->release_fd = ev.fd;
            if (b->state == QUEUED) b->state = FREE;
        } else if (ev.type == EV_COMPLETED && ev.idx >= 0 && ev.idx < NBUF) {
            s->pending--;
            s->frames++;
            s->window_frames++;
            double ms = (ev.t_ns - s->buf[ev.idx].done_ns) / 1e6;
            if (ms >= 0) s->latch_ms = s->latch_ms ? s->latch_ms * 0.9 + ms * 0.1 : ms;
            int64_t now = now_ns();
            if (now - s->window_start >= 500000000LL) {
                s->fps = s->window_frames * 1e9 / (double) (now - s->window_start);
                s->window_frames = 0;
                s->window_start = now;
                update_status(s);
            }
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
    ALooper_addFd(s->looper, s->listener, 0, ALOOPER_EVENT_INPUT, on_listener, s);
    ALooper_addFd(s->looper, s->wake[0], 0, ALOOPER_EVENT_INPUT, on_wake, s);
    update_status(s);
    while (!s->stopping) ALooper_pollOnce(-1, NULL, NULL, NULL);
    drop_connection(s, "stopping");
    ALooper_removeFd(s->looper, s->listener);
    ALooper_removeFd(s->looper, s->wake[0]);
    return NULL;
}

static void destroy(struct session *s) {
    if (s->box) {
        pthread_mutex_lock(&s->box->mu);
        s->box->dead = 1;
        pthread_mutex_unlock(&s->box->mu);
    }
    if (s->sc) {
        ASurfaceTransaction *t = ASurfaceTransaction_create();
        ASurfaceTransaction_reparent(t, s->sc, NULL);
        ASurfaceTransaction_apply(t);
        ASurfaceTransaction_delete(t);
        ASurfaceControl_release(s->sc);
    }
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
    if (s->window) ANativeWindow_release(s->window);
    free(s);
}

JNIEXPORT jstring JNICALL
Java_com_phoshdroid_app_experiments_DirectDisplay_nativeStart(JNIEnv *env, jclass cls, jobject surface, jint width,
                                                        jint height, jstring jpath) {
    if (current) return (*env)->NewStringUTF(env, "already running");
    if (!set_buffer_with_release) {
        void *lib = dlopen("libandroid.so", RTLD_NOW);
        if (lib) set_buffer_with_release = (set_buffer_with_release_fn) dlsym(lib, "ASurfaceTransaction_setBufferWithRelease");
    }
    if (!set_buffer_with_release) return (*env)->NewStringUTF(env, "This needs Android 16 or later.");
    struct session *s = calloc(1, sizeof *s);
    s->listener = s->conn = s->dirfd = s->wake[0] = s->wake[1] = -1;
    for (int i = 0; i < NBUF; i++) s->buf[i].release_fd = -1;
    s->width = width;
    s->height = height;
    const char *p = (*env)->GetStringUTFChars(env, jpath, NULL);
    snprintf(s->path, sizeof s->path, "%s", p);
    (*env)->ReleaseStringUTFChars(env, jpath, p);
    char err[256] = "";
    s->window = ANativeWindow_fromSurface(env, surface);
    if (!s->window || !(s->sc = ASurfaceControl_createFromWindow(s->window, "omnihome-direct-display"))) {
        snprintf(err, sizeof err, "no surface control for the window");
        goto fail;
    }
    // AMD's GPUs (RADV on Xclipse) want an image's rows on 256-byte boundaries, and a 1080-pixel
    // row is not one, so the buffers are a little wider than the screen (a multiple of 64 pixels)
    // and shown cropped. The desktop draws the visible part, HELLO's width and height.
    AHardwareBuffer_Desc d = {
        .width = (uint32_t) ((width + 63) & ~63), .height = (uint32_t) height, .layers = 1,
        .format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM,
        // CPU_READ_RARELY asks for plain rows: on the Galaxy S26 FE, screen-sized buffers without it
        // come out in AMD's tiled block order (stride 0), which the desktop drew into as rows and
        // Android showed as black. Speaking the tiled layout is a later optimisation.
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
    LOGI("buffers %ux%u, stride %u px, usage 0x%llx", got.width, got.height, got.stride, (unsigned long long) got.usage);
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
    current = s;
    return NULL;
fail:
    set_status("%s", err);
    destroy(s);
    return (*env)->NewStringUTF(env, err);
}

JNIEXPORT void JNICALL Java_com_phoshdroid_app_experiments_DirectDisplay_nativeStop(JNIEnv *env, jclass cls) {
    struct session *s = current;
    if (!s) return;
    current = NULL;
    post(s->box, (struct event){EV_STOP, -1, -1, 0});
    pthread_join(s->thread, NULL);
    destroy(s);
    set_status("Stopped.");
}

JNIEXPORT jstring JNICALL Java_com_phoshdroid_app_experiments_DirectDisplay_nativeStatus(JNIEnv *env, jclass cls) {
    pthread_mutex_lock(&status_mu);
    jstring r = (*env)->NewStringUTF(env, status_text);
    pthread_mutex_unlock(&status_mu);
    return r;
}
