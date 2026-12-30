#pragma once

#include <GLES3/gl3.h>
#include <stdbool.h>
#include <stdint.h>

typedef struct {
    GLuint texture;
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
               int x, int y, int w, int h, bool opaque, bool upscale, float sharpness);
