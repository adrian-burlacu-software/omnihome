#include <jni.h>
#include <EGL/egl.h>
// A memory buffer cannot be used as an EGL window. Exercise the CPU fallback here.
// tools/apexsr/check.sh exercises both GLES paths with a real offscreen surface.
#define eglGetDisplay(display) EGL_NO_DISPLAY
#include <stdint.h>
#include <stdlib.h>
#include <stdio.h>
#define __android_log_print(level, tag, msg) fprintf(stderr, "%s\n", msg)
#define WINDOW_FORMAT_RGBA_8888 1
#define WINDOW_FORMAT_RGBX_8888 2
typedef struct { int left, top, right, bottom; } ARect;
typedef struct { int width, height, stride, format; void *bits; } ANativeWindow_Buffer;
typedef ANativeWindow_Buffer ANativeWindow;
static ANativeWindow *ANativeWindow_fromSurface(JNIEnv *env, jobject object) {
    return calloc(1, sizeof(ANativeWindow));
}
static int ANativeWindow_setBuffersGeometry(ANativeWindow *w, int width, int height, int format) {
    w->width = w->stride = width;
    w->height = height;
    w->format = format;
    free(w->bits);
    w->bits = calloc((size_t) width * height, 4);
    return w->bits ? 0 : -1;
}
static int ANativeWindow_lock(ANativeWindow *w, ANativeWindow_Buffer *b, ARect *rect) {
    *b = *w;
    return 0;
}
static void ANativeWindow_unlockAndPost(ANativeWindow *w) {
    const char *path = getenv("WL_SNAPSHOT");
    const uint32_t *px = w->bits;
    const int n = w->width * w->height;
    int different = 0;
    for (int i = 0; i < n; i++) if (px[i] != px[0]) different++;
    if (different == 0) return;
    fprintf(stderr, "PIXELS %dx%d varying=%d\n", w->width, w->height, different);
    if (path) {
        FILE *stream = fopen(path, "wb");
        if (!stream) return;
        fprintf(stream, "P6\n%d %d\n255\n", w->width, w->height);
        for (int i = 0; i < n; i++) fwrite(px + i, 1, 3, stream);
        fclose(stream);
    }
}
static void ANativeWindow_release(ANativeWindow *w) {
    free(w->bits);
    free(w);
}
