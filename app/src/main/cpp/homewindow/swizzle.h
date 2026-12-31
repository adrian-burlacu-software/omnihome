#pragma once

#include <stdint.h>
#include <string.h>
#if defined(__aarch64__)
#include <arm_neon.h>
#endif

// wl_shm ARGB8888 and XRGB8888 arrive as B,G,R,A. Convert to RGBA and
// check opacity during that same read. Never read past a damaged row.
static inline uint32_t swizzle_row(uint32_t *restrict d, const uint8_t *restrict s, int n, uint32_t alpha) {
    int x = 0;
    uint32_t all = 0xff000000u;
#if defined(__aarch64__)
    // Swap red and blue with one table lookup per four pixels. The source
    // offset and stride are supplied in bytes and can be unaligned.
    const uint8x16_t swap = {2, 1, 0, 3, 6, 5, 4, 7, 10, 9, 8, 11, 14, 13, 12, 15};
    uint32x4_t mask = vdupq_n_u32(alpha);
    uint32x4_t opaque = vdupq_n_u32(all);
    for (; x + 8 <= n; x += 8) {
        uint8x16_t first = vld1q_u8(s + 4 * x);
        uint8x16_t second = vld1q_u8(s + 4 * x + 16);
        uint32x4_t a = vorrq_u32(vreinterpretq_u32_u8(vqtbl1q_u8(first, swap)), mask);
        uint32x4_t b = vorrq_u32(vreinterpretq_u32_u8(vqtbl1q_u8(second, swap)), mask);
        opaque = vandq_u32(opaque, vandq_u32(a, b));
        vst1q_u32(d + x, a);
        vst1q_u32(d + x + 4, b);
    }
    all = vminvq_u32(opaque);
#endif
    for (; x < n; x++) {
        uint32_t p;
        memcpy(&p, s + 4 * x, sizeof(p));
        p |= alpha;
        all &= p;
        d[x] = (p & 0xff00ff00u) | ((p & 0xffu) << 16) | ((p >> 16) & 0xffu);
    }
    return all & 0xff000000u;
}
