// Omnihome GPU display test, Android half (MIT).
//
// Allocates one buffer from Android's display allocator (the kind SurfaceFlinger shows), serves
// it on a Unix socket in the desktop's runtime directory, and waits for the desktop's test program
// (omnihome-display-test) to draw into it with its own Vulkan driver. The buffer goes over with
// AHardwareBuffer_sendHandleToUnixSocket; the desktop reads that message itself. Afterwards the
// buffer is returned to Kotlin as a HardwareBuffer, to be put on screen.
#include <android/hardware_buffer.h>
#include <android/hardware_buffer_jni.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <jni.h>
#include <poll.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

static long now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000L + t.tv_nsec / 1000000L;
}

static int wait_readable(int fd, long deadline) {
    for (;;) {
        long left = deadline - now_ms();
        if (left <= 0) return 0;
        struct pollfd p = {.fd = fd, .events = POLLIN};
        int r = poll(&p, 1, (int) (left > 1000 ? 1000 : left));
        if (r > 0) return 1;
        if (r < 0 && errno != EINTR) return -1;
    }
}

// serve(socketPath, width, height, usageMask, timeoutMs, out[1]) -> report text.
// out[0] receives the HardwareBuffer when the desktop reported drawing into it.
JNIEXPORT jstring JNICALL
Java_com_phoshdroid_app_experiments_DisplayTest_serve(JNIEnv *env, jclass cls, jstring jpath, jint width, jint height,
                                                       jlong usage, jint timeoutMs, jobjectArray out) {
    (void) cls;
    char report[2048];
    size_t n = 0;
#define SAY(...) n += (size_t) snprintf(report + n, n < sizeof report ? sizeof report - n : 0, __VA_ARGS__)
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    AHardwareBuffer_Desc want = {
        .width = (uint32_t) width, .height = (uint32_t) height, .layers = 1,
        .format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM, .usage = (uint64_t) usage,
    };
    AHardwareBuffer *buf = NULL;
    int listener = -1, conn = -1, dirfd = -1;
    int r = AHardwareBuffer_allocate(&want, &buf);
    if (r != 0 || !buf) {
        SAY("Android could not allocate the buffer (%d)\n", r);
        goto done;
    }
    AHardwareBuffer_Desc got;
    AHardwareBuffer_describe(buf, &got);
    SAY("Android buffer: %ux%u, stride %u px, format %u, usage 0x%llx\n", got.width, got.height, got.stride,
        got.format, (unsigned long long) got.usage);

    listener = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    struct sockaddr_un addr = {.sun_family = AF_UNIX};
    if (listener < 0) {
        SAY("no socket: %s\n", strerror(errno));
        goto done;
    }
    // A Unix socket path holds at most 107 characters, and the app's data directory uses most of
    // them (the TensorFold package id is longer still). When the full path does not fit, bind
    // through the directory's descriptor: /proc/self/fd/<n>/<name> names the same place.
    const char *slash = strrchr(path, '/');
    if (strlen(path) < sizeof addr.sun_path) {
        strcpy(addr.sun_path, path);
    } else if (slash && slash != path) {
        char dir[PATH_MAX];
        snprintf(dir, sizeof dir, "%.*s", (int) (slash - path), path);
        dirfd = open(dir, O_PATH | O_DIRECTORY | O_CLOEXEC);
        if (dirfd < 0) {
            SAY("cannot open %s: %s\n", dir, strerror(errno));
            goto done;
        }
        int k = snprintf(addr.sun_path, sizeof addr.sun_path, "/proc/self/fd/%d%s", dirfd, slash);
        if (k < 0 || (size_t) k >= sizeof addr.sun_path) {
            SAY("the socket name is too long: %s\n", slash + 1);
            goto done;
        }
    } else {
        SAY("not a socket path: %s\n", path);
        goto done;
    }
    unlink(path);
    if (bind(listener, (struct sockaddr *) &addr, sizeof addr) != 0 || listen(listener, 1) != 0) {
        SAY("could not listen on %s: %s\n", path, strerror(errno));
        goto done;
    }
    long deadline = now_ms() + timeoutMs;
    if (wait_readable(listener, deadline) != 1) {
        SAY("the desktop's test program did not connect within %d s\n", timeoutMs / 1000);
        goto done;
    }
    conn = accept4(listener, NULL, NULL, SOCK_CLOEXEC);
    if (conn < 0) {
        SAY("accept: %s\n", strerror(errno));
        goto done;
    }
    r = AHardwareBuffer_sendHandleToUnixSocket(buf, conn);
    if (r != 0) {
        SAY("could not send the buffer (%d)\n", r);
        goto done;
    }
    // The desktop answers with one line of text once it has drawn (or failed).
    char line[1024];
    size_t got_n = 0;
    while (got_n < sizeof line - 1) {
        if (wait_readable(conn, deadline) != 1) break;
        ssize_t k = read(conn, line + got_n, sizeof line - 1 - got_n);
        if (k <= 0) break;
        got_n += (size_t) k;
        if (memchr(line, '\n', got_n)) break;
    }
    line[got_n] = 0;
    if (!got_n) {
        SAY("the desktop did not answer\n");
        goto done;
    }
    SAY("desktop: %s", line);
    if (line[got_n - 1] != '\n') SAY("\n");
    if (!strncmp(line, "DRAWN", 5)) {
        jobject hb = AHardwareBuffer_toHardwareBuffer(env, buf);
        (*env)->SetObjectArrayElement(env, out, 0, hb);
    }

done:
    if (conn >= 0) close(conn);
    if (listener >= 0) {
        close(listener);
        unlink(path);
    }
    if (dirfd >= 0) close(dirfd);
    if (buf) AHardwareBuffer_release(buf);
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    return (*env)->NewStringUTF(env, report);
}
