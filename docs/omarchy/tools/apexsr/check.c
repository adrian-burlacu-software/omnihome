// Synthetic 720p scene with ramps, horizontal and vertical edges, letterbox and popup.
#include "apex_gl.h"
#include <EGL/egl.h>
#include <assert.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

enum { W = 1280, H = 720, OW = 3200, OH = 2136, VH = 1800, Y = (OH - VH) / 2 };
static uint32_t src[H][W], dst[OH][OW], linear[OH][OW], soft[OH][OW];

static int green(uint32_t rgba) { return (rgba >> 8) & 255; }
static int bounded(int i, int len) { return i < 0 ? 0 : i >= len ? len - 1 : i; }
static int sample(int x, int y) { return green(src[bounded(y, H)][bounded(x, W)]); }
static uint32_t pixel(int x, int y) { return dst[OH - 1 - y][x]; }

static void draw(ApexGL *gl, bool enabled, bool expect_sr, float sharpness) {
    apex_begin(OH, 0, Y, OW, VH);
    bool used = apex_blit(gl, OH, &src[0][0], W, H, 0, Y, OW, VH, true, enabled, sharpness);
    assert(used == expect_sr);
    glReadPixels(0, 0, OW, OH, GL_RGBA, GL_UNSIGNED_BYTE, dst);
    assert(glGetError() == GL_NO_ERROR);
}

static void check_scene(bool spatial) {
    // Verify orientation, channel order and clamp-to-edge sampling at the corners.
    assert(pixel(0, Y) == src[0][0]);
    assert(pixel(OW - 1, Y + VH - 1) == src[H - 1][W - 1]);
    int changed = 0, sharpened = 0, outside = 0;
    for (int y = 0; y < OH; ++y) {
        for (int x = 0; x < OW; ++x) {
            uint32_t p = pixel(x, y);
            if (y < Y || y >= Y + VH) {
                assert(p == 0xff000000);
                continue;
            }
            changed += p != linear[OH - 1 - y][x];
            sharpened += p != soft[OH - 1 - y][x];
            // Anti-ringing constrains corrected green to its four adjacent samples.
            // Allow two levels for texture filtering, mediump arithmetic and quantization.
            int u = (int)floor((x + 0.5) * W / OW - 0.5);
            int v = (int)floor((y - Y + 0.5) * H / VH - 0.5);
            int lo = 255, hi = 0;
            for (int j = 0; j < 2; ++j) for (int i = 0; i < 2; ++i) {
                int g = sample(u + i, v + j);
                if (g < lo) lo = g;
                if (g > hi) hi = g;
            }
            outside += green(p) < lo - 2 || green(p) > hi + 2;
        }
    }
    printf("%d pixels changed vs bilinear, %d vs sharpness 0, %d outside local bounds\n",
           changed, sharpened, outside);
    assert(!outside);
    assert(spatial ? changed > 100000 && sharpened > 100000 : !changed && !sharpened);
}

static void check_overlay(ApexGL *gl) {
    uint32_t overlay = 0x80000080; // premultiplied half-red
    uint32_t black = 0xff000000;
    apex_begin(OH, 0, Y, OW, VH);
    assert(!apex_blit(gl, OH, &black, 1, 1, 0, Y, 1, 1, true, true, 1.0f));
    assert(!apex_blit(gl, OH, &overlay, 1, 1, 0, Y - 5, 20, 20, false, true, 1.0f));
    glReadPixels(0, 0, OW, OH, GL_RGBA, GL_UNSIGNED_BYTE, dst);
    assert(glGetError() == GL_NO_ERROR);
    assert(pixel(0, Y - 1) == black && pixel(0, Y) == 0xff000080 && pixel(20, Y) == black);
}

int main(int argc, char **argv) {
    assert(argc == 2);
    bool spatial = strcmp(argv[1], "spatial") == 0;
    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    assert(display && eglInitialize(display, NULL, NULL));
    EGLConfig config;
    EGLint count;
    const EGLint attrs[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE,
    };
    assert(eglChooseConfig(display, attrs, &config, 1, &count) && count == 1);
    const EGLint version[] = { EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE };
    EGLContext context = eglCreateContext(display, config, EGL_NO_CONTEXT, version);
    const EGLint size[] = { EGL_WIDTH, OW, EGL_HEIGHT, OH, EGL_NONE };
    EGLSurface surface = eglCreatePbufferSurface(display, config, size);
    assert(surface && context && eglMakeCurrent(display, surface, surface, context));
    printf("%s, %s, 1280x720 to 3200x1800\n", glGetString(GL_VERSION), glGetString(GL_RENDERER));
    ApexGL gl = {0};
    assert(apex_init(&gl) && !!gl.spatial == spatial);
    for (int y = 0; y < H; ++y) for (int x = 0; x < W; ++x) {
        int g = 20 + ((x / 4 + y / 7) % 5) * 26 + ((x / 97 ^ y / 83) & 1) * 108;
        src[y][x] = 0xff000000u | (uint32_t)(y % 256 << 16) | (uint32_t)(g << 8) | (uint32_t)(x % 256);
    }
    draw(&gl, false, false, 0.6f);
    memcpy(linear, dst, sizeof(dst));
    draw(&gl, true, spatial, 0.0f);
    memcpy(soft, dst, sizeof(dst));
    draw(&gl, true, spatial, 0.6f);
    check_scene(spatial);
    check_overlay(&gl);
    assert(eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT));
    assert(eglDestroySurface(display, surface) && eglDestroyContext(display, context) && eglTerminate(display));
    puts("PASS");
    return 0;
}
