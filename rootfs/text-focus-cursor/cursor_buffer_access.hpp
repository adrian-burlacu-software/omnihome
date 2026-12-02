/*
 * Bounds-checked access to a Hyprland/Aquamarine SHM cursor mapping.
 * Kept independent of Hyprland headers for the standalone regression tests.
 * SPDX-License-Identifier: MIT
 */
#pragma once

#include "cursor_focus_core.hpp"

namespace omdroid::cursor_focus {

template <typename Buffer, typename Consumer>
void visit_shm_cursor_pixels(Buffer& buffer, uint32_t w, uint32_t h, Consumer consume) {
    if (!w || !h || w > kMaxCursorEdge || h > kMaxCursorEdge)
        return;

    const auto attrs = buffer.shm();
    if (!attrs.success || attrs.stride <= 0)
        return;
    const size_t stride = static_cast<size_t>(attrs.stride);
    const size_t row_bytes = static_cast<size_t>(w) * 4u;
    if (stride < row_bytes)
        return;

    // beginDataPtr() returns the mapped byte length; shm() supplies the row stride.
    auto [pixels, format, length] = buffer.beginDataPtr(0);
    struct EndAccess {
        Buffer& buffer;
        ~EndAccess() { buffer.endDataPtr(); }
    } end_access{buffer};

    // Check (h - 1) * stride + row_bytes <= length without integer overflow.
    // Padding after the final row is never read and need not be mapped.
    if (!pixels || length < row_bytes || (h - 1u) > (length - row_bytes) / stride)
        return;
    consume(pixels, format, stride);
}

} // namespace omdroid::cursor_focus
