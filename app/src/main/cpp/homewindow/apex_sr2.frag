#version 310 es
// Spatial edge-directed reconstruction (12-tap anisotropic Lanczos2) combined
// with seamless per-texel contrast-adaptive sharpening (RCAS-style) on the 4x4
// green-luma neighbourhood. Single pass, no temporal history.
// The source is an opaque RGBA8 Wayland layer with linear, clamp-to-edge sampling.
precision mediump float;
uniform mediump sampler2D scene_tex;
uniform float sr2_sharp;
in highp vec2 uv;
out vec4 colour;

vec3 sr2_safe(vec3 c) {
    // Some mobile drivers hand back NaN / inf texels in the 3D image.
    bvec3 bad = bvec3(isnan(c.r) || isinf(c.r), isnan(c.g) || isinf(c.g), isnan(c.b) || isinf(c.b));
    c = vec3(bad.r ? 0.0 : c.r, bad.g ? 0.0 : c.g, bad.b ? 0.0 : c.b);
    return clamp(c, vec3(0.0), vec3(16.0));
}

void sr2_dir(inout vec2 dir, inout float len, float w,
             float top, float left, float mid, float right, float bot) {
    float dc = right - left;
    float lenX = max(abs(right - mid), abs(mid - left));
    float ex = lenX > 1e-4 ? clamp(abs(dc) / lenX, 0.0, 1.0) : 0.0;
    dir.x += dc * w;
    len += ex * ex * w;

    float ec = bot - top;
    float lenY = max(abs(bot - mid), abs(mid - top));
    float ey = lenY > 1e-4 ? clamp(abs(ec) / lenY, 0.0, 1.0) : 0.0;
    dir.y += ec * w;
    len += ey * ey * w;
}

void sr2_tap(inout float acc, inout float wsum, vec2 off, vec2 dir, vec2 invLen, float lob, float clip, float val) {
    // Project onto edge gradient (across) and edge tangent (along).
    float across = (off.x * dir.x + off.y * dir.y) * invLen.x;
    float along = (off.x * (-dir.y) + off.y * dir.x) * invLen.y;
    float d2 = min(across * across + along * along, clip);
    // Lanczos2-like polynomial: 1 at d2=0, 0 at d2=1, negative lobe on (1, clip).
    float wB = 0.4 * d2 - 1.0;
    float wA = lob * d2 - 1.0;
    wB = (25.0 / 16.0) * wB * wB - (9.0 / 16.0);
    wA = wA * wA;
    float w = wB * wA;
    acc += val * w;
    wsum += w;
}

// Per-texel contrast-adaptive sharpening delta (continuous across texel boundaries).
float sr2_rcas_delta(float mid, float top, float left, float right, float bot, float sharp) {
    float mn4 = min(min(top, bot), min(left, right));
    float mx4 = max(max(top, bot), max(left, right));
    float mn5 = min(mn4, mid);
    float mx5 = max(mx4, mid);
    float contrast = mx5 - mn5;
    // Suppress flat/dark noise while keeping fine details and UI text responsive.
    float gate = smoothstep(0.015, 0.06, contrast);
    // Adaptive lobe avoids clipping near 0/1 and dark/bright halos beside hard edges.
    float hitMin = mn5 / max(4.0 * mx4, 1e-4);
    float hitMax = (1.0 - mx5) / max(4.0 * (1.0 - mn4), 1e-4);
    float lobe = min(min(hitMin, hitMax), 0.1875);
    float w = -lobe * sharp * gate;
    float outY = (mid + w * (top + left + right + bot)) / (1.0 + 4.0 * w);
    float margin = 0.14 * sharp * contrast;
    outY = clamp(outY, max(0.0, mn5 - margin), min(1.0, mx5 + margin));
    return outY - mid;
}

vec3 sr2_resolve(highp vec2 uv) {
    highp vec2 size = vec2(textureSize(scene_tex, 0));
    highp vec2 inv = 1.0 / size;
    vec3 rgb = sr2_safe(textureLod(scene_tex, uv, 0.0).rgb);
    highp vec2 p = uv * size - 0.5;
    highp vec2 base = floor(p);
    vec2 f = p - base;

    // 4x4 green-luma neighbourhood via four non-overlapping textureGather calls.
    // Gather at (i+1, j+1)*inv returns: w=(i,j), z=(i+1,j), x=(i,j+1), y=(i+1,j+1).
    vec4 tl = textureGather(scene_tex, base * inv, 1);
    vec4 tr = textureGather(scene_tex, (base + vec2(2.0, 0.0)) * inv, 1);
    vec4 bl = textureGather(scene_tex, (base + vec2(0.0, 2.0)) * inv, 1);
    vec4 br = textureGather(scene_tex, (base + vec2(2.0, 2.0)) * inv, 1);

    float t0m = tl.z, t1m = tr.w;
    float tm0 = tl.x, c00 = tl.y, c10 = tr.x, t20 = tr.y;
    float tm1 = bl.w, c01 = bl.z, c11 = br.w, t21 = br.z;
    float t02 = bl.y, t12 = br.x;

    float y_lin = mix(mix(c00, c10, f.x), mix(c01, c11, f.x), f.y);
    float mn2 = min(min(c00, c10), min(c01, c11));
    float mx2 = max(max(c00, c10), max(c01, c11));

    // Stage 1: 2D edge-directed anisotropic spatial reconstruction (clamped to 2x2).
    vec2 dir = vec2(0.0);
    float len = 0.0;
    float omx = 1.0 - f.x;
    float omy = 1.0 - f.y;
    sr2_dir(dir, len, omx * omy, t0m, tm0, c00, c10, c01);
    sr2_dir(dir, len, f.x * omy, t1m, c00, c10, t20, c11);
    sr2_dir(dir, len, omx * f.y, c00, tm1, c01, c11, t02);
    sr2_dir(dir, len, f.x * f.y, c10, c01, c11, t21, t12);

    float dir2 = dot(dir, dir);
    if (dir2 < 1e-4) {
        dir = vec2(1.0, 0.0);
        len = 0.0;
    } else {
        dir *= inversesqrt(dir2);
    }
    len *= 0.5;
    len *= len;

    // Smooth along diagonal edges (stretch) without turning axis edges into blocks.
    float stretch = 1.0 / max(abs(dir.x), abs(dir.y));
    vec2 invLen = vec2(1.0, 1.0 / (1.0 + (stretch - 1.0) * len));
    // Negative lobe: crisp Lanczos2 edge reconstruction while preserving smooth curves.
    float lob = 0.5 - 0.25 * len;
    float clip = 1.0 / lob;

    float acc = 0.0;
    float wsum = 0.0;
    sr2_tap(acc, wsum, vec2( 0.0, -1.0) - f, dir, invLen, lob, clip, t0m);
    sr2_tap(acc, wsum, vec2( 1.0, -1.0) - f, dir, invLen, lob, clip, t1m);
    sr2_tap(acc, wsum, vec2(-1.0,  0.0) - f, dir, invLen, lob, clip, tm0);
    sr2_tap(acc, wsum, vec2( 0.0,  0.0) - f, dir, invLen, lob, clip, c00);
    sr2_tap(acc, wsum, vec2( 1.0,  0.0) - f, dir, invLen, lob, clip, c10);
    sr2_tap(acc, wsum, vec2( 2.0,  0.0) - f, dir, invLen, lob, clip, t20);
    sr2_tap(acc, wsum, vec2(-1.0,  1.0) - f, dir, invLen, lob, clip, tm1);
    sr2_tap(acc, wsum, vec2( 0.0,  1.0) - f, dir, invLen, lob, clip, c01);
    sr2_tap(acc, wsum, vec2( 1.0,  1.0) - f, dir, invLen, lob, clip, c11);
    sr2_tap(acc, wsum, vec2( 2.0,  1.0) - f, dir, invLen, lob, clip, t21);
    sr2_tap(acc, wsum, vec2( 0.0,  2.0) - f, dir, invLen, lob, clip, t02);
    sr2_tap(acc, wsum, vec2( 1.0,  2.0) - f, dir, invLen, lob, clip, t12);

    float y_rec = wsum > 1e-4 ? clamp(acc / wsum, mn2, mx2) : y_lin;

    // Stage 2: Edge tightening + seamless per-texel RCAS controlled by sr2_sharp.
    float sharp = clamp(sr2_sharp, 0.0, 1.0);
    float y = y_rec;
    if (sharp > 0.0) {
        // Tighten edge transition within the local 2x2 range (zero overshoot).
        y = clamp(y_lin + (y_rec - y_lin) * (1.0 + 1.15 * sharp), mn2, mx2);

        // Seamless source-grid RCAS micro-contrast restoration (no sub-pixel seams).
        float d00 = sr2_rcas_delta(c00, t0m, tm0, c10, c01, sharp);
        float d10 = sr2_rcas_delta(c10, t1m, c00, t20, c11, sharp);
        float d01 = sr2_rcas_delta(c01, c00, tm1, c11, t02, sharp);
        float d11 = sr2_rcas_delta(c11, c10, c01, t21, t12, sharp);
        float detail = mix(mix(d00, d10, f.x), mix(d01, d11, f.x), f.y);
        y = clamp(y + detail, 0.0, 1.0);
    }

    float dy = y - y_lin;
    dy = abs(dy) < 0.5 ? dy : 0.0;               // false for NaN: a bad texel never reaches the colour
    return clamp(rgb + vec3(dy), vec3(0.0), vec3(1.0));
}

void main() {
    colour = vec4(sr2_resolve(uv), 1.0);
}
