#include "apex_gl.h"

#ifdef __ANDROID__
#include <android/log.h>
#define WARN(msg) __android_log_print(ANDROID_LOG_WARN, "wlbridge", "%s", msg)
#else
#include <stdio.h>
#define WARN(msg) fprintf(stderr, "%s\n", msg)
#endif

// Store pixels are top-left first. Flip exactly once, in the vertex shader.
static const char vertex[] =
    "out highp vec2 uv;\n"
    "void main() {\n"
    "    uv = vec2(gl_VertexID & 1, (gl_VertexID >> 1) & 1);\n"
    "    gl_Position = vec4(uv * vec2(2.0, -2.0) + vec2(-1.0, 1.0), 0.0, 1.0);\n"
    "}\n";
static const char linear[] =
    "#version 300 es\n"
    "precision highp float;\n"
    "uniform highp sampler2D scene_tex;\n"
    "in vec2 uv;\n"
    "out vec4 colour;\n"
    "void main() { colour = texture(scene_tex, uv); }\n";
static const char spatial[] =
#include "apex_sr2.inc"
;

static GLuint compile(GLenum kind, const char *version, const char *source) {
    GLuint shader = glCreateShader(kind);
    if (!shader) return 0;
    const char *parts[] = { version, source };
    glShaderSource(shader, 2, parts, NULL);
    glCompileShader(shader);
    GLint ok;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &ok);
    if (ok) return shader;
    char log[512] = {0};
    glGetShaderInfoLog(shader, sizeof(log), NULL, log);
    WARN(log);
    glDeleteShader(shader);
    return 0;
}

static GLuint link_program(const char *version, const char *fragment) {
    GLuint vs = compile(GL_VERTEX_SHADER, version, vertex);
    if (!vs) return 0;
    GLuint fs = compile(GL_FRAGMENT_SHADER, "", fragment);
    if (!fs) {
        glDeleteShader(vs);
        return 0;
    }
    GLuint program = glCreateProgram();
    if (program) {
        glAttachShader(program, vs);
        glAttachShader(program, fs);
        glLinkProgram(program);
        GLint ok;
        glGetProgramiv(program, GL_LINK_STATUS, &ok);
        if (!ok) {
            char log[512] = {0};
            glGetProgramInfoLog(program, sizeof(log), NULL, log);
            WARN(log);
            glDeleteProgram(program);
            program = 0;
        }
    }
    glDeleteShader(vs);
    glDeleteShader(fs);
    return program;
}

static void init_texture(LayerTexture *layer) {
    glGenTextures(1, &layer->texture);
    glBindTexture(GL_TEXTURE_2D, layer->texture);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
}

bool apex_init(ApexGL *gl) {
    GLint major = 0, minor = 0;
    glGetIntegerv(GL_MAJOR_VERSION, &major);
    glGetIntegerv(GL_MINOR_VERSION, &minor);
    if (major < 3) return false;
    gl->linear = link_program("#version 300 es\n", linear);
    if (!gl->linear) return false;
    if (major > 3 || minor >= 1) {
        gl->spatial = link_program("#version 310 es\n", spatial);
        if (gl->spatial) gl->sharpness = glGetUniformLocation(gl->spatial, "sr2_sharp");
    }
    // GL sampler uniforms default to unit zero in a newly linked program.
    init_texture(&gl->scene);
    init_texture(&gl->overlay);
    glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
    glClearColor(0, 0, 0, 1);
    return glGetError() == GL_NO_ERROR;
}

void apex_begin(int height, int left, int top, int width, int clip_height) {
    glDisable(GL_SCISSOR_TEST);
    glClear(GL_COLOR_BUFFER_BIT);
    glEnable(GL_SCISSOR_TEST);
    glScissor(left, height - top - clip_height, width, clip_height);
}

// The upload consumes the private PixelStore copy under its existing lock.
// Keep UI uploads separate so popups don't resize the game texture each frame.
bool apex_blit(ApexGL *gl, int height, const uint32_t *pixels, int sw, int sh,
               int x, int y, int w, int h, bool opaque, bool upscale, float sharpness,
               const ApexDamage *damage) {
    if (w <= 0 || h <= 0 || y >= height || y <= -h || x <= -w) return false;
    bool use_sr = gl->spatial && upscale && opaque && w > sw && h > sh;
    LayerTexture *layer = upscale && opaque ? &gl->scene : &gl->overlay;
    glBindTexture(GL_TEXTURE_2D, layer->texture);
    if (layer->width != sw || layer->height != sh) {
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, sw, sh, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
        layer->width = sw;
        layer->height = sh;
    } else if (!damage || !layer->revision || layer->revision != damage->current) {
        // A popup, a skipped commit or an opacity change can leave this texture
        // holding unrelated content. Only apply a patch to its exact predecessor.
        if (damage && layer->revision && layer->revision == damage->previous &&
            damage->left >= 0 && damage->top >= 0 && damage->right <= sw && damage->bottom <= sh &&
            damage->right > damage->left && damage->bottom > damage->top &&
            (damage->left || damage->top || damage->right < sw || damage->bottom < sh)) {
            glPixelStorei(GL_UNPACK_ROW_LENGTH, sw);
            glTexSubImage2D(GL_TEXTURE_2D, 0, damage->left, damage->top,
                            damage->right - damage->left, damage->bottom - damage->top,
                            GL_RGBA, GL_UNSIGNED_BYTE, pixels + damage->top * sw + damage->left);
            glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
        } else {
            glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, sw, sh, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
        }
    }
    layer->revision = damage ? damage->current : 0;
    glViewport(x, height - (y + (int64_t)h), w, h);
    if (opaque) glDisable(GL_BLEND);
    else glEnable(GL_BLEND);
    glUseProgram(use_sr ? gl->spatial : gl->linear);
    if (use_sr) glUniform1f(gl->sharpness, sharpness);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    return use_sr;
}
