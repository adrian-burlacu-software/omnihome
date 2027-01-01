#include <jni.h>
#include <EGL/egl.h>
#include "apex_gl.h"
#include "swizzle.h"
#include <stdatomic.h>
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <errno.h>
#include <fcntl.h>
#include <setjmp.h>
#include <signal.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

#define TAG "wlbridge"
#define MAX_FDS 28
#define FN(name) Java_dev_omalauncher_wayland_Native_##name

static inline int min_i(int a, int b) { return a < b ? a : b; }
static inline int max_i(int a, int b) { return a > b ? a : b; }

JNIEXPORT jint JNICALL FN(listen)(JNIEnv *env, jclass cls, jstring jpath) {
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    struct sockaddr_un addr = {.sun_family = AF_UNIX};
    size_t len = strlen(path);
    if (len >= sizeof(addr.sun_path)) {
        (*env)->ReleaseStringUTFChars(env, jpath, path);
        return -ENAMETOOLONG;
    }
    memcpy(addr.sun_path, path, len + 1);
    (*env)->ReleaseStringUTFChars(env, jpath, path);

    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -errno;
    if (bind(fd, (struct sockaddr *) &addr, sizeof(addr)) < 0 || listen(fd, 16) < 0) {
        int err = errno;
        close(fd);
        return -err;
    }
    return fd;
}

JNIEXPORT jint JNICALL FN(accept)(JNIEnv *env, jclass cls, jint fd) {
    int c;
    do c = accept4(fd, NULL, NULL, SOCK_CLOEXEC); while (c < 0 && errno == EINTR);
    return c < 0 ? -errno : c;
}

// Reads into the direct buffer at [off, capacity) and received fds into
// fds[1..], fds[0] = fd count. Returns bytes read, 0 on EOF, -errno on failure.
JNIEXPORT jint JNICALL FN(recv)(JNIEnv *env, jclass cls, jint fd, jobject jbuf, jint off, jintArray jfds) {
    uint8_t *buf = (*env)->GetDirectBufferAddress(env, jbuf);
    jlong cap = (*env)->GetDirectBufferCapacity(env, jbuf);
    if (!buf || off < 0 || off >= cap) return -ENOBUFS;
    char cbuf[CMSG_SPACE(sizeof(int) * MAX_FDS)];
    struct iovec iov = {.iov_base = buf + off, .iov_len = (size_t) (cap - off)};
    struct msghdr msg = {.msg_iov = &iov, .msg_iovlen = 1, .msg_control = cbuf, .msg_controllen = sizeof(cbuf)};
    ssize_t n;
    do n = recvmsg(fd, &msg, MSG_CMSG_CLOEXEC); while (n < 0 && errno == EINTR);
    if (n < 0) return -errno;

    jint fds[MAX_FDS + 1];
    int count = 0;
    for (struct cmsghdr *c = CMSG_FIRSTHDR(&msg); c; c = CMSG_NXTHDR(&msg, c)) {
        if (c->cmsg_level != SOL_SOCKET || c->cmsg_type != SCM_RIGHTS) continue;
        int nfd = (int) ((c->cmsg_len - CMSG_LEN(0)) / sizeof(int));
        int *p = (int *) CMSG_DATA(c);
        for (int i = 0; i < nfd; i++) {
            if (count < MAX_FDS) fds[1 + count++] = p[i];
            else close(p[i]);
        }
    }
    fds[0] = count;
    (*env)->SetIntArrayRegion(env, jfds, 0, count + 1, fds);
    return (jint) n;
}

// Sends len bytes of the direct buffer, attaching fds[0..nfds) to the first
// chunk. Returns bytes sent or -errno.
JNIEXPORT jint JNICALL FN(send)(JNIEnv *env, jclass cls, jint fd, jobject jbuf, jint len, jintArray jfds, jint nfds) {
    uint8_t *buf = (*env)->GetDirectBufferAddress(env, jbuf);
    if (!buf) return -EINVAL;
    int fds[MAX_FDS];
    if (nfds > MAX_FDS) return -EINVAL;
    if (nfds > 0) (*env)->GetIntArrayRegion(env, jfds, 0, nfds, fds);
    int sent = 0;
    while (sent < len) {
        struct iovec iov = {.iov_base = buf + sent, .iov_len = (size_t) (len - sent)};
        struct msghdr msg = {.msg_iov = &iov, .msg_iovlen = 1};
        char cbuf[CMSG_SPACE(sizeof(int) * MAX_FDS)];
        if (nfds > 0 && sent == 0) {
            msg.msg_control = cbuf;
            msg.msg_controllen = CMSG_SPACE(sizeof(int) * nfds);
            struct cmsghdr *c = CMSG_FIRSTHDR(&msg);
            c->cmsg_level = SOL_SOCKET;
            c->cmsg_type = SCM_RIGHTS;
            c->cmsg_len = CMSG_LEN(sizeof(int) * nfds);
            memcpy(CMSG_DATA(c), fds, sizeof(int) * nfds);
        }
        ssize_t n = sendmsg(fd, &msg, MSG_NOSIGNAL);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -errno;
        }
        sent += (int) n;
    }
    return sent;
}

JNIEXPORT void JNICALL FN(close)(JNIEnv *env, jclass cls, jint fd) {
    close(fd);
}

JNIEXPORT void JNICALL FN(shutdown)(JNIEnv *env, jclass cls, jint fd) {
    shutdown(fd, SHUT_RDWR);
}

JNIEXPORT jint JNICALL FN(openReadOnly)(JNIEnv *env, jclass cls, jstring jpath) {
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    return fd < 0 ? -errno : fd;
}

JNIEXPORT jlong JNICALL FN(mmap)(JNIEnv *env, jclass cls, jint fd, jint size) {
    if (size <= 0) return 0;
    void *p = mmap(NULL, (size_t) size, PROT_READ, MAP_SHARED, fd, 0);
    return p == MAP_FAILED ? 0 : (jlong) (intptr_t) p;
}

JNIEXPORT void JNICALL FN(munmap)(JNIEnv *env, jclass cls, jlong ptr, jint size) {
    if (ptr) munmap((void *) (intptr_t) ptr, (size_t) size);
}

// A client may shrink its pool file under us: reads catch SIGBUS.
static __thread sigjmp_buf *bus_jmp;
static struct sigaction old_bus;

static void on_sigbus(int sig, siginfo_t *info, void *ctx) {
    if (bus_jmp) siglongjmp(*bus_jmp, 1);
    sigaction(SIGBUS, &old_bus, NULL);
    raise(SIGBUS);
}

JNIEXPORT void JNICALL FN(installSigbusGuard)(JNIEnv *env, jclass cls) {
    struct sigaction sa = {.sa_sigaction = on_sigbus, .sa_flags = SA_SIGINFO | SA_ONSTACK};
    sigaction(SIGBUS, &sa, &old_bus);
}

// RGBA with premultiplied alpha. Callers serialize access per store.
typedef struct {
    int width, height;
    int translucent;
    ApexDamage damage;
    uint32_t px[];
} Store;

JNIEXPORT jlong JNICALL FN(storeAlloc)(JNIEnv *env, jclass cls, jint width, jint height) {
    if (width <= 0 || height <= 0 || width > 16384 || height > 16384) return 0;
    Store *s = calloc(1, sizeof(Store) + (size_t) width * height * 4);
    if (!s) return 0;
    s->width = width;
    s->height = height;
    s->translucent = 1;
    return (jlong) (intptr_t) s;
}

JNIEXPORT void JNICALL FN(storeFree)(JNIEnv *env, jclass cls, jlong ptr) {
    free((void *) (intptr_t) ptr);
}

// Independent clients can commit concurrently. Zero is reserved for
// uninitialised stores and textures without cached pixels.
static _Atomic uint64_t next_revision = 1;

// Copies the given rects (x, y, w, h in buffer pixels) of a shm buffer into
// the store, which has the buffer's size. Returns 0, or -1 on SIGBUS.
JNIEXPORT jint JNICALL FN(storeCopy)(JNIEnv *env, jclass cls, jlong shm, jint offset, jint stride, jint format,
                                     jlong store, jintArray jrects, jint count) {
    Store *st = (Store *) (intptr_t) store;
    jint *rects = (*env)->GetIntArrayElements(env, jrects, NULL);
    if (!rects) return -1;
    const uint8_t *src = (const uint8_t *) (intptr_t) shm + offset;
    uint32_t alpha = format == 1 ? 0xff000000u : 0;
    sigjmp_buf jmp;
    int result = 0;
    if (sigsetjmp(jmp, 1) == 0) {
        bus_jmp = &jmp;
        st->damage = (ApexDamage) {
            .previous = st->damage.current,
            .current = atomic_fetch_add_explicit(&next_revision, 1, memory_order_relaxed),
            .left = st->width, .top = st->height,
        };
        for (int i = 0; i < count; i++) {
            int x0 = max_i(rects[i * 4], 0), y0 = max_i(rects[i * 4 + 1], 0);
            int x1 = min_i(rects[i * 4] + rects[i * 4 + 2], st->width);
            int y1 = min_i(rects[i * 4 + 1] + rects[i * 4 + 3], st->height);
            st->damage.left = min_i(st->damage.left, x0);
            st->damage.top = min_i(st->damage.top, y0);
            st->damage.right = max_i(st->damage.right, x1);
            st->damage.bottom = max_i(st->damage.bottom, y1);
            uint32_t all = 0xff000000u;
            for (int y = y0; y < y1; y++) {
                const uint8_t *s = src + (size_t) y * stride + x0 * 4;
                all &= swizzle_row(st->px + (size_t) y * st->width + x0, s, x1 - x0, alpha);
            }
            if (all != 0xff000000u) {
                st->translucent = 1;
            } else if (x0 == 0 && y0 == 0 && x1 == st->width && y1 == st->height) {
                st->translucent = 0;
            }
        }
    } else {
        st->damage = (ApexDamage) {0};
        __android_log_print(ANDROID_LOG_WARN, TAG, "SIGBUS reading client buffer");
        result = -1;
    }
    bus_jmp = NULL;
    (*env)->ReleaseIntArrayElements(env, jrects, rects, JNI_ABORT);
    return result;
}

// Locking less than the whole window makes Android copy the rest of the frame over from the buffer on screen, a
// full-window memmove that cost more than all our drawing. The caller keeps, per buffer, what that buffer has missed
// since it was last drawn, and repaints just that.
typedef struct {
    ANativeWindow *window;
    ANativeWindow_Buffer buf;
    ARect dirty;
    int locked;
    int translucent;
    int width, height;
    ARect clip;
    bool tried_gl;
    bool gl_current;
    EGLDisplay display;
    EGLSurface surface;
    EGLContext context;
    ApexGL gl;
} Window;

// The wl-render thread keeps this context current across game frames to avoid
// per-frame eglMakeCurrent teardown. WindowRenderer dispatches windowRelease
// back to wl-render before freeing or reconfiguring the surface so EGL unbinds
// and destroys on the owning thread.
static void release_gl(Window *win) {
    if (!win->display) return;
    if (win->gl_current || eglGetCurrentContext() == win->context) {
        eglMakeCurrent(win->display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        win->gl_current = false;
    }
    if (win->surface) eglDestroySurface(win->display, win->surface);
    if (win->context) eglDestroyContext(win->display, win->context);
    eglTerminate(win->display);
    win->surface = EGL_NO_SURFACE;
    win->context = EGL_NO_CONTEXT;
    win->display = EGL_NO_DISPLAY;
}

static bool open_gl(Window *win) {
    const EGLint attrs[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_NONE,
    };
    const EGLint version[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    EGLConfig config;
    EGLint count = 0;
    EGLDisplay d = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (!d || !eglInitialize(d, NULL, NULL)) return false;
    win->display = d;
    if (!eglChooseConfig(d, attrs, &config, 1, &count) || count < 1) return false;
    win->context = eglCreateContext(d, config, EGL_NO_CONTEXT, version);
    if (!win->context) return false;
    win->surface = eglCreateWindowSurface(d, config, win->window, NULL);
    if (!win->surface || !eglMakeCurrent(d, win->surface, win->surface, win->context)) return false;
    win->gl_current = true;
    if (apex_init(&win->gl)) return true;
    eglMakeCurrent(d, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    win->gl_current = false;
    return false;
}

static void use_software(Window *win) {
    __android_log_print(ANDROID_LOG_WARN, TAG, "Game EGL unavailable, using CPU scaler");
    release_gl(win);
    ANativeWindow_setBuffersGeometry(win->window, win->width, win->height, WINDOW_FORMAT_RGBX_8888);
}

JNIEXPORT jboolean JNICALL FN(gameBegin)(JNIEnv *env, jclass cls, jlong ptr,
                                         jint x, jint y, jint w, jint h) {
    Window *win = (Window *) (intptr_t) ptr;
    win->clip = (ARect) {x, y, x + w, y + h};
    // Do not try to connect EGL again after ANativeWindow_lock took ownership.
    if (!win->tried_gl) {
        win->tried_gl = true;
        if (!open_gl(win)) {
            use_software(win);
            return JNI_FALSE;
        }
    } else {
        if (!win->display) return JNI_FALSE;
        if (!win->gl_current) {
            if (!eglMakeCurrent(win->display, win->surface, win->surface, win->context)) {
                use_software(win);
                return JNI_FALSE;
            }
            win->gl_current = true;
        }
    }
    apex_begin(win->height, x, y, w, h);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL FN(gameBlit)(JNIEnv *env, jclass cls, jlong ptr, jlong store,
                                        jint x, jint y, jint w, jint h, jboolean upscale, jfloat sharpness) {
    Window *win = (Window *) (intptr_t) ptr;
    Store *st = (Store *) (intptr_t) store;
    return apex_blit(&win->gl, win->height, st->px, st->width, st->height,
                     x, y, w, h, !st->translucent, upscale, sharpness, &st->damage);
}

JNIEXPORT jboolean JNICALL FN(gameEnd)(JNIEnv *env, jclass cls, jlong ptr) {
    Window *win = (Window *) (intptr_t) ptr;
    bool ok = eglSwapBuffers(win->display, win->surface) == EGL_TRUE;
    if (!ok) use_software(win);
    return ok;
}

JNIEXPORT jlong JNICALL FN(windowCreate)(JNIEnv *env, jclass cls, jobject surface, jint width, jint height, jboolean translucent) {
    ANativeWindow *w = ANativeWindow_fromSurface(env, surface);
    if (!w) return 0;
    // Opaque unless translucent: we fill every pixel, so SurfaceFlinger needn't blend the window.
    if (ANativeWindow_setBuffersGeometry(w, width, height, translucent ? WINDOW_FORMAT_RGBA_8888 : WINDOW_FORMAT_RGBX_8888) != 0) {
        ANativeWindow_release(w);
        return 0;
    }
    Window *win = calloc(1, sizeof(Window));
    if (!win) { ANativeWindow_release(w); return 0; }
    win->window = w;
    win->width = width;
    win->height = height;
    win->clip = (ARect) {0, 0, INT32_MAX, INT32_MAX};
    win->translucent = translucent;
    return (jlong) (intptr_t) win;
}

JNIEXPORT void JNICALL FN(windowRelease)(JNIEnv *env, jclass cls, jlong ptr) {
    Window *win = (Window *) (intptr_t) ptr;
    if (!win) return;
    release_gl(win);
    if (win->locked) ANativeWindow_unlockAndPost(win->window);
    ANativeWindow_release(win->window);
    free(win);
}

// The address of the locked buffer's pixels, which is all Android tells about which of the window's few buffers this
// is, or 0 if the lock failed. Nothing may be drawn before windowClear.
JNIEXPORT jlong JNICALL FN(windowBegin)(JNIEnv *env, jclass cls, jlong ptr) {
    Window *win = (Window *) (intptr_t) ptr;
    if (ANativeWindow_lock(win->window, &win->buf, NULL) != 0) return 0;
    win->locked = 1;
    win->dirty = (ARect) {0, 0, 0, 0};
    return (jlong) (intptr_t) win->buf.bits;
}

// A fingerprint of the locked buffer, taken after drawing and again at its next lock, tells a buffer that still holds
// our last frame from another one that Android has since put at the same address. (A new buffer is zeroed and an
// opaque window has alpha 255 everywhere, so those never match; a translucent window whose samples are all fully
// transparent is the one case it can't tell.)
JNIEXPORT jlong JNICALL FN(windowCanary)(JNIEnv *env, jclass cls, jlong ptr) {
    Window *win = (Window *) (intptr_t) ptr;
    if (!win->locked) return 0;
    const ANativeWindow_Buffer *b = &win->buf;
    uint64_t h = 0xcbf29ce484222325ull;
    const uint32_t geometry[] = {(uint32_t) b->width, (uint32_t) b->height, (uint32_t) b->stride, (uint32_t) b->format};
    for (int i = 0; i < 4; i++) h = (h ^ geometry[i]) * 0x100000001b3ull;
    const uint32_t *px = b->bits;
    for (int j = 0; j < 4; j++) {
        const uint32_t *row = px + (size_t) (b->height * (2 * j + 1) / 8) * b->stride;
        for (int i = 0; i < 4; i++) h = (h ^ row[b->width * (2 * i + 1) / 8]) * 0x100000001b3ull;
    }
    return (jlong) h;
}

// Blits are clipped to dirty (left, top, right, bottom). The first count rects of fills (the same form) are filled
// with background, 0xAARRGGBB, whose alpha only a translucent window keeps.
JNIEXPORT void JNICALL FN(windowClear)(JNIEnv *env, jclass cls, jlong ptr, jintArray jdirty, jintArray jfills, jint count,
                                       jint background) {
    Window *win = (Window *) (intptr_t) ptr;
    if (!win->locked) return;
    jint d[4];
    (*env)->GetIntArrayRegion(env, jdirty, 0, 4, d);
    ARect r = {.left = max_i(d[0], 0), .top = max_i(d[1], 0), .right = min_i(d[2], win->buf.width), .bottom = min_i(d[3], win->buf.height)};
    win->dirty = r;
    if (count <= 0 || (*env)->GetArrayLength(env, jfills) < count * 4) return;

    uint32_t bg = (uint32_t) background;
    uint32_t fill = 0xff000000u | ((bg & 0xffu) << 16) | (bg & 0xff00u) | ((bg >> 16) & 0xffu);
    if (win->translucent) {
        uint32_t a = bg >> 24;
        uint32_t rb = ((fill & 0x00ff00ffu) * a + 0x00800080u) >> 8 & 0x00ff00ffu;
        uint32_t g = ((fill & 0x0000ff00u) * a + 0x00008000u) >> 8 & 0x0000ff00u;
        fill = (a << 24) | rb | g;
    }
    jint *fills = (*env)->GetIntArrayElements(env, jfills, NULL);
    if (!fills) return;
    uint32_t *px = win->buf.bits;
    for (int i = 0; i < count; i++) {
        int x0 = max_i(fills[i * 4], r.left), y0 = max_i(fills[i * 4 + 1], r.top);
        int x1 = min_i(fills[i * 4 + 2], r.right), y1 = min_i(fills[i * 4 + 3], r.bottom);
        for (int y = y0; y < y1; y++) {
            uint32_t *row = px + (size_t) y * win->buf.stride;
            for (int x = x0; x < x1; x++) row[x] = fill;
        }
    }
    (*env)->ReleaseIntArrayElements(env, jfills, fills, JNI_ABORT);
}

JNIEXPORT jboolean JNICALL FN(storeOpaque)(JNIEnv *env, jclass cls, jlong store) {
    Store *st = (Store *) (intptr_t) store;
    return st && !st->translucent;
}

JNIEXPORT void JNICALL FN(windowBlit)(JNIEnv *env, jclass cls, jlong ptr, jlong store, jint dx, jint dy, jint dw, jint dh,
                                      jboolean opaque) {
    Window *win = (Window *) (intptr_t) ptr;
    Store *st = (Store *) (intptr_t) store;
    if (!win->locked || !st || dw <= 0 || dh <= 0) return;
    int x0 = max_i(dx, max_i(win->clip.left, win->dirty.left));
    int y0 = max_i(dy, max_i(win->clip.top, win->dirty.top));
    int x1 = min_i(dx + dw, min_i(win->clip.right, win->dirty.right));
    int y1 = min_i(dy + dh, min_i(win->clip.bottom, win->dirty.bottom));
    if (x0 >= x1 || y0 >= y1) return;
    opaque = opaque || !st->translucent;
    uint32_t *px = win->buf.bits;
    int scaled = dw != st->width || dh != st->height;
    uint32_t sx = ((uint32_t) st->width << 16) / (uint32_t) dw;
    uint32_t sy = ((uint32_t) st->height << 16) / (uint32_t) dh;
    for (int y = y0; y < y1; y++) {
        int srcY = scaled ? (int) (((uint32_t) (y - dy) * sy) >> 16) : y - dy;
        const uint32_t *src = st->px + (size_t) srcY * st->width;
        uint32_t *dst = px + (size_t) y * win->buf.stride;
        if (!scaled && opaque) {
            memcpy(dst + x0, src + (x0 - dx), (size_t) (x1 - x0) * 4);
            continue;
        }
        for (int x = x0; x < x1;) {
            if (!scaled) {
                int end = x;
                while (end < x1 && src[end - dx] >= 0xff000000u) end++;
                if (end > x) {
                    memcpy(dst + x, src + (x - dx), (size_t) (end - x) * 4);
                    x = end;
                    continue;
                }
            }
            uint32_t s = src[scaled ? (int) (((uint32_t) (x - dx) * sx) >> 16) : x - dx];
            uint32_t a = s >> 24;
            if (opaque || a == 255) {
                dst[x] = s;
            } else if (a != 0 && win->translucent) {
                uint32_t d = dst[x], k = 255 - a;
                uint32_t rb = ((d & 0x00ff00ffu) * k + 0x00800080u) >> 8 & 0x00ff00ffu;
                uint32_t ag = (((d >> 8) & 0x00ff00ffu) * k + 0x00800080u) >> 8 & 0x00ff00ffu;
                dst[x] = s + rb + (ag << 8);
            } else if (a != 0) {
                uint32_t d = dst[x], k = 255 - a;
                uint32_t rb = ((d & 0x00ff00ffu) * k + 0x00800080u) >> 8 & 0x00ff00ffu;
                uint32_t g = ((d & 0x0000ff00u) * k + 0x00008000u) >> 8 & 0x0000ff00u;
                dst[x] = 0xff000000u | ((s & 0x00ffffffu) + rb + g);
            }
            x++;
        }
    }
}

JNIEXPORT void JNICALL FN(windowEnd)(JNIEnv *env, jclass cls, jlong ptr) {
    Window *win = (Window *) (intptr_t) ptr;
    if (!win->locked) return;
    win->locked = 0;
    ANativeWindow_unlockAndPost(win->window);
}
