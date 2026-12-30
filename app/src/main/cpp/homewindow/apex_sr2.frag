#version 310 es
// ApexGP game/shaders/apex_sr2.gdshaderinc at 22e69cfad22ddbf9fbcdfc8cf94da4489cd529af.
// Spatial path only, without scene-specific focus weighting or temporal history.
// The source is an opaque RGBA8 Wayland layer with linear, clamp-to-edge sampling.
precision highp float;
uniform highp sampler2D scene_tex;
uniform float sr2_sharp;
in vec2 uv;
out vec4 colour;

vec3 sr2_safe(vec3 c) {
    // some mobile drivers hand back NaN / inf texels in the 3D image
    bvec3 bad = bvec3(isnan(c.r) || isinf(c.r), isnan(c.g) || isinf(c.g), isnan(c.b) || isinf(c.b));
    c = vec3(bad.r ? 0.0 : c.r, bad.g ? 0.0 : c.g, bad.b ? 0.0 : c.b);
    return clamp(c, vec3(0.0), vec3(16.0));
}

// one line of four luma taps: Catmull-Rom weights `w`, the outer two counting less across a luma step
float sr2_line(vec4 l, vec4 w, float t) {
    mediump float lin = mix(l.y, l.z, t);
    mediump vec2 k = 1.0 / (1.0 + 6.0 * abs(vec2(l.x, l.w) - lin));
    mediump vec4 ww = vec4(w.x * k.x, w.y, w.z, w.w * k.y);
    return dot(l, ww) / (ww.x + ww.y + ww.z + ww.w);     // the sum stays in [1, 1.125]
}

vec3 sr2_resolve(vec2 uv) {
    vec2 size = vec2(textureSize(scene_tex, 0));
    vec2 inv = 1.0 / size;
    mediump vec3 rgb = sr2_safe(textureLod(scene_tex, uv, 0.0).rgb);
    vec2 p = uv * size - 0.5;
    vec2 base = floor(p);
    mediump vec2 f = p - base;
    vec2 c = (base + 1.0) * inv;                 // the corner the 2x2 centre texels share
    // gather order: w = (0,0)  z = (1,0)  x = (0,1)  y = (1,1), in texels from `base`
    mediump vec4 g0 = textureGather(scene_tex, c, 1);
    mediump float gx = abs((g0.z + g0.y) - (g0.w + g0.x));
    mediump float gy = abs((g0.x + g0.y) - (g0.w + g0.z));
    bool horiz = gx >= gy;                       // luma changes faster along x: reconstruct across x
    vec2 axis = horiz ? vec2(2.0 * inv.x, 0.0) : vec2(0.0, 2.0 * inv.y);
    mediump vec4 ga = textureGather(scene_tex, c - axis, 1);
    mediump vec4 gb = textureGather(scene_tex, c + axis, 1);
    // taps -1, 0, 1, 2 of the line through texel (0,0) and of the line beside it
    mediump vec4 l0 = horiz ? vec4(ga.z, g0.w, g0.z, gb.w) : vec4(ga.x, g0.w, g0.x, gb.w);
    mediump vec4 l1 = horiz ? vec4(ga.y, g0.x, g0.y, gb.x) : vec4(ga.y, g0.z, g0.y, gb.z);
    mediump float t = horiz ? f.x : f.y;         // along the lines
    mediump float u = horiz ? f.y : f.x;         // between them
    mediump float t2 = t * t;
    mediump float t3 = t2 * t;
    mediump vec4 w = vec4(-0.5 * t3 + t2 - 0.5 * t, 1.5 * t3 - 2.5 * t2 + 1.0, -1.5 * t3 + 2.0 * t2 + 0.5 * t, 0.5 * t3 - 0.5 * t2);
    mediump float y_rec = mix(sr2_line(l0, w, t), sr2_line(l1, w, t), u);
    mediump float y_lin = mix(mix(l0.y, l0.z, t), mix(l1.y, l1.z, t), u);    // the green the bilinear tap carries
    mediump float mn = min(min(g0.x, g0.y), min(g0.z, g0.w));
    mediump float mx = max(max(g0.x, g0.y), max(g0.z, g0.w));
    mediump float gain = sr2_sharp * 2.0 * (1.0 - smoothstep(0.10, 0.50, mx - mn));
    mediump float y = clamp(y_lin + (y_rec - y_lin) * (1.0 + gain), mn, mx);
    mediump float dy = y - y_lin;
    dy = abs(dy) < 0.5 ? dy : 0.0;               // false for NaN: a bad texel never reaches the colour
    return max(rgb + vec3(dy), vec3(0.0));
}

void main() {
    colour = vec4(sr2_resolve(uv), 1.0);
}
