// Synthetic 720p scene with ramps, horizontal and vertical edges, letterbox and popup.
#include "apex_gl.h"
#include "swizzle.h"
#include <EGL/egl.h>
#include <assert.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

enum { W = 1280, H = 720, OW = 3200, OH = 2136, VH = 1800, Y = (OH - VH) / 2 };
static uint32_t src[H][W], dst[OH][OW], linear[OH][OW], soft[OH][OW], mid[OH][OW];

static int green(uint32_t rgba) { return (rgba >> 8) & 255; }
static int bounded(int i, int len) { return i < 0 ? 0 : i >= len ? len - 1 : i; }
static int sample(int x, int y) { return green(src[bounded(y, H)][bounded(x, W)]); }
static uint32_t pixel(int x, int y) { return dst[OH - 1 - y][x]; }

static void draw(ApexGL *gl, bool enabled, bool expect_sr, float sharpness) {
    apex_begin(OH, 0, Y, OW, VH);
    bool used = apex_blit(gl, OH, &src[0][0], W, H, 0, Y, OW, VH, true, enabled, sharpness, NULL);
    assert(used == expect_sr);
    glReadPixels(0, 0, OW, OH, GL_RGBA, GL_UNSIGNED_BYTE, dst);
    assert(glGetError() == GL_NO_ERROR);
}

static void check_scene(bool spatial) {
    // Verify orientation, channel order and clamp-to-edge sampling at the corners.
    assert(pixel(0, Y) == src[0][0]);
    assert(pixel(OW - 1, Y + VH - 1) == src[H - 1][W - 1]);
    int changed = 0, sharpened = 0, boosted = 0, outside_base = 0, max_overshoot = 0;
    for (int y = 0; y < OH; ++y) {
        for (int x = 0; x < OW; ++x) {
            uint32_t p = pixel(x, y);
            uint32_t p0 = soft[OH - 1 - y][x];
            uint32_t p60 = mid[OH - 1 - y][x];
            if (y < Y || y >= Y + VH) {
                assert(p == 0xff000000);
                continue;
            }
            changed += p0 != linear[OH - 1 - y][x];
            sharpened += p60 != p0;
            boosted += p != p60;
            int u = (int)floor((x + 0.5) * W / OW - 0.5);
            int v = (int)floor((y - Y + 0.5) * H / VH - 0.5);
            int lo = 255, hi = 0;
            for (int j = 0; j < 2; ++j) for (int i = 0; i < 2; ++i) {
                int g = sample(u + i, v + j);
                if (g < lo) lo = g;
                if (g > hi) hi = g;
            }
            // At sharpness 0, spatial reconstruction stays strictly within the 2x2 quad (+-2 quantization).
            outside_base += green(p0) < lo - 2 || green(p0) > hi + 2;
            // With RCAS sharpening up to 100%, overshoot beyond the 12-tap neighbourhood stays tightly bounded.
            int lo12 = lo, hi12 = hi;
            const int taps[8][2] = {{0,-1},{1,-1},{-1,0},{2,0},{-1,1},{2,1},{0,2},{1,2}};
            for (int t = 0; t < 8; ++t) {
                int g = sample(u + taps[t][0], v + taps[t][1]);
                if (g < lo12) lo12 = g;
                if (g > hi12) hi12 = g;
            }
            int g100 = green(p);
            if (lo12 - g100 > max_overshoot) max_overshoot = lo12 - g100;
            if (g100 - hi12 > max_overshoot) max_overshoot = g100 - hi12;
        }
    }
    printf("%d pixels changed at 0%% vs bilinear, %d at 60%% vs 0%%, %d at 100%% vs 60%%, %d outside 2x2 at 0%%, max 100%% overshoot %d\n",
           changed, sharpened, boosted, outside_base, max_overshoot);
    assert(!outside_base);
    assert(max_overshoot <= 36);
    assert(spatial ? changed > 500000 && sharpened > 500000 && boosted > 500000
                   : !changed && !sharpened && !boosted);
}

static void check_invariants(ApexGL *gl, bool spatial) {
    // Solid flat colour and smooth diagonal ramps must remain free of spurious sharpening.
    for (int y = 0; y < H; ++y) for (int x = 0; x < W; ++x) src[y][x] = 0xffd38b49u;
    draw(gl, true, spatial, 1.0f);
    for (int y = Y; y < Y + VH; ++y) for (int x = 0; x < OW; ++x) assert(pixel(x, y) == 0xffd38b49u);

    for (int y = 0; y < H; ++y) for (int x = 0; x < W; ++x) {
        uint32_t v = (uint32_t)(16 + (x * 130) / W + (y * 90) / H);
        src[y][x] = 0xff000000u | (v << 16) | (v << 8) | v;
    }
    draw(gl, false, false, 0.0f);
    memcpy(linear, dst, sizeof(dst));
    draw(gl, true, spatial, 1.0f);
    int ramp_max = 0;
    for (int y = Y; y < Y + VH; ++y) for (int x = 0; x < OW; ++x) {
        int diff = abs(green(pixel(x, y)) - green(linear[OH - 1 - y][x]));
        if (diff > ramp_max) ramp_max = diff;
    }
    printf("flat exact, smooth ramp max diff %d\n", ramp_max);
    assert(ramp_max <= 1);
}

static void check_overlay(ApexGL *gl) {
    uint32_t overlay = 0x80000080; // premultiplied half-red
    uint32_t black = 0xff000000;
    apex_begin(OH, 0, Y, OW, VH);
    assert(!apex_blit(gl, OH, &black, 1, 1, 0, Y, 1, 1, true, true, 1.0f, NULL));
    assert(!apex_blit(gl, OH, &overlay, 1, 1, 0, Y - 5, 20, 20, false, true, 1.0f, NULL));
    glReadPixels(0, 0, OW, OH, GL_RGBA, GL_UNSIGNED_BYTE, dst);
    assert(glGetError() == GL_NO_ERROR);
    assert(pixel(0, Y - 1) == black && pixel(0, Y) == 0xff000080 && pixel(20, Y) == black);
}

// Source pixels outside the declared patch are poisoned to prove that
// unchanged and partial redraws preserve the previous texture. A missed
// commit must force a full upload, even when dimensions still match.
static void check_damage(ApexGL *gl) {
    enum { WIDTH = 1280, HEIGHT = 720 };
    const uint32_t base = 0xff244282, other = 0xffaa77ee;
    for (int y = 0; y < HEIGHT; ++y) for (int x = 0; x < WIDTH; ++x) src[y][x] = base;
    ApexDamage damage = {0, 1, 0, 0, WIDTH, HEIGHT};
    for (int frame = 0; frame < 4; ++frame) {
        if (frame == 1) {
            src[0][0] = other; // redraw with the same revision
        } else if (frame == 2) {
            damage = (ApexDamage) {1, 2, 7, 4, 10, 6};
            for (int y = 4; y < 6; ++y) for (int x = 7; x < 10; ++x)
                src[y][x] = other + (uint32_t) (x * 3 + y);
        } else if (frame == 3) {
            damage = (ApexDamage) {3, 4, 8, 6, 9, 7}; // missed revision 3
        }
        apex_begin(OH, 0, Y, WIDTH, HEIGHT);
        assert(!apex_blit(gl, OH, &src[0][0], WIDTH, HEIGHT, 0, Y, WIDTH, HEIGHT,
                          true, true, 0.0f, &damage));
        GLint stride = -1;
        glGetIntegerv(GL_UNPACK_ROW_LENGTH, &stride);
        assert(stride == 0);
        glReadPixels(0, OH - Y - HEIGHT, WIDTH, HEIGHT, GL_RGBA, GL_UNSIGNED_BYTE, dst);
        assert(glGetError() == GL_NO_ERROR);
        for (int y = 0; y < HEIGHT; ++y) for (int x = 0; x < WIDTH; ++x) {
            uint32_t expected = x == 0 && y == 0 && frame < 3 ? base : src[y][x];
            assert(((uint32_t *)dst)[(HEIGHT - 1 - y) * WIDTH + x] == expected);
        }
    }
    puts("720p texture verified: unchanged, 3x2 patch, full recovery after missed revision");
}

static void check_swizzle(void) {
    uint8_t input[1280 * 4 + 4];
    uint32_t output[1281];
    const int widths[] = {1, 2, 3, 4, 7, 8, 9, 15, 16, 17, 960, 1279, 1280};
    for (int off = 0; off < 4; ++off) {
        for (unsigned i = 0; i < sizeof(widths) / sizeof(*widths); ++i) {
            int n = widths[i];
            for (int mode = 0; mode < 3; ++mode) {
                uint32_t alpha = mode == 0 ? 0xff000000 : 0;
                for (int x = 0; x < n; x++) {
                    uint8_t *p = input + off + 4 * x;
                    p[0] = x * 7;
                    p[1] = x * 11;
                    p[2] = x * 17;
                    p[3] = mode == 1 || x != n / 2 ? 255 : 33;
                }
                output[n] = 0;
                uint32_t opacity = swizzle_row(output, input + off, n, alpha);
                assert((opacity == 0xff000000) == (mode != 2));
                assert(output[n] == 0);
                for (int x = 0; x < n; x++) {
                    uint8_t *p = input + off + 4 * x;
                    assert(output[x] == (alpha | (uint32_t)p[3] << 24 | p[0] << 16 | p[1] << 8 | p[2]));
                }
            }
        }
    }
}

int main(int argc, char **argv) {
    check_swizzle();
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
    memcpy(mid, dst, sizeof(dst));
    draw(&gl, true, spatial, 1.0f);
    check_scene(spatial);
    check_invariants(&gl, spatial);
    check_overlay(&gl);
    check_damage(&gl);
    assert(eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT));
    assert(eglDestroySurface(display, surface) && eglDestroyContext(display, context) && eglTerminate(display));
    puts("PASS");
    return 0;
}
