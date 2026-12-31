#pragma once

#include <GLES3/gl3.h>
#include <stdbool.h>
#include <stdint.h>

// Identifiers cover the contents, including alpha, rather than the address.
// A freed store can be replaced by a different surface at the same address.
typedef struct {
    uint64_t previous, current;
    int left, top, right, bottom;
} ApexDamage;

typedef struct {
    GLuint texture;
    uint64_t revision;
    int width, height;
} LayerTexture;

typedef struct {
    GLuint linear, spatial;
    GLint sharpness;
    LayerTexture scene, overlay;
} ApexGL;

// Requires a current, dedicated GLES 3+ context. Its lifetime owns the GL objects.
bool apex_init(ApexGL *gl);
void apex_begin(int height, int left, int top, int width, int clip_height);
bool apex_blit(ApexGL *gl, int height, const uint32_t *pixels, int sw, int sh,
               int x, int y, int w, int h, bool opaque, bool upscale, float sharpness,
               const ApexDamage *damage);
