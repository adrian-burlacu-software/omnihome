/*
 * cursor_focus_core.hpp - Pure core for Omdroid's cursor-shape text-focus sensor.
 *
 * Kept free of Hyprland headers so the exact same code compiles into both the
 * Hyprland plugin (.so) and the standalone in-image self-test harness.
 *
 * Record format matches omdroid-text-focus and omdroid-text-focus-a11y byte
 * for byte:
 *
 *   "1 0 0\n"   the focused client presents a text / I-beam cursor
 *   "0\n"       no text cursor, focus changed, or plugin stopped
 *
 * SPDX-License-Identifier: MIT
 */

#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <vector>

namespace omdroid::cursor_focus {

/* wp_cursor_shape_device_v1::shape values for text cursors (cursor-shape-v1.xml). */
inline constexpr uint32_t kWpShapeDefault      = 1;
inline constexpr uint32_t kWpShapePointer      = 4;
inline constexpr uint32_t kWpShapeText         = 9;
inline constexpr uint32_t kWpShapeVerticalText = 10;

/* Maximum cursor image edge we hash (defensive cap on SHM buffers). */
inline constexpr uint32_t kMaxCursorEdge = 256;

enum class CursorClass : uint8_t {
    Unknown = 0,
    Hidden  = 1,
    Text    = 2,
    NonText = 3,
};

/*
 * Atomic, idempotent state-file writer. Identical semantics to record_write()
 * in rootfs/text-focus/omdroid-text-focus.c and
 * rootfs/text-focus-a11y/omdroid-text-focus-a11y.c:
 *
 * Returns  1 if the file was created or replaced,
 *          0 if the file already held identical bytes (not touched),
 *         -1 on error (errno set).
 */
int record_write(const char* path, const char* content);

/* Returns true if OMDROID_TEXT_FOCUS_CURSOR disables the sensor ("0"). */
bool is_disabled_by_env(const char* env_val);

/*
 * Resolves the state file path: OMDROID_TEXT_FOCUS_CURSOR_PATH when non-empty,
 * otherwise "$XDG_RUNTIME_DIR/omdroid-text-focus-cursor". Returns empty string
 * if neither is set.
 */
std::string resolve_state_path(const char* env_override, const char* xdg_runtime_dir);

/* Classifies a wp_cursor_shape_v1 numeric shape enum. */
CursorClass classify_wp_shape(uint32_t wp_shape);

/* Classifies an Xcursor / XFixes cursor name (e.g. "text", "xterm", "left_ptr"). */
CursorClass classify_cursor_name(std::string_view name);

/*
 * Computes a 64-bit FNV-1a hash of an ARGB8888 pixel image (handling padded
 * row strides) and reports whether every pixel has zero alpha.
 * The caller must provide readable pixels through the last row; SHM mappings
 * are validated by visit_shm_cursor_pixels() before reaching this core.
 */
uint64_t hash_argb8888_buffer(uint32_t w, uint32_t h, size_t stride, const uint8_t* pixels,
                              bool* all_transparent_out);

/*
 * Pre-loaded set of 64-bit hashes for all text/I-beam cursor sizes from the
 * guest's installed Xcursor themes. Built once at startup; lookup is lock-free,
 * allocation-free binary search.
 */
class CursorHashTable {
  public:
    /* Loads all image sizes from one Xcursor file (e.g. .../cursors/text). */
    size_t load_xcursor_file(const std::string& path);

    /* Loads standard text cursor names from one ".../cursors" directory. */
    size_t load_cursor_dir(const std::string& cursors_dir);

    /*
     * Discovers installed cursor themes ($XCURSOR_THEME, default + Inherits=,
     * Adwaita, AdwaitaLegacy) under user and system icon roots and loads all
     * text cursor image sizes.
     */
    size_t load_default_themes();

    /* Sorts and deduplicates the hash list; called automatically by loaders. */
    void finalize();

    size_t size() const { return hashes_.size(); }
    bool   empty() const { return hashes_.empty(); }

    /* Classifies a 32-bit ARGB8888 cursor buffer with zero heap allocations. */
    CursorClass classify_buffer(uint32_t w, uint32_t h, size_t stride, const uint8_t* pixels) const;

    /* Helper for self-test: reads the first image chunk of an Xcursor file. */
    static bool read_first_xcursor_image(const std::string& path, uint32_t* out_w, uint32_t* out_h,
                                         std::vector<uint8_t>* out_pixels);

  private:
    void load_theme_recursive(const std::string& theme, const std::vector<std::string>& icon_roots,
                              std::vector<std::string>& visited, int depth);

    std::vector<uint64_t> hashes_;
};

/*
 * State machine translating cursor-shape, cursor-surface SHM, XFixes cursor
 * name, and keyboard-focus events into atomic record writes.
 */
class CursorFocusTracker {
  public:
    CursorHashTable&       hashes() { return hashes_; }
    const CursorHashTable& hashes() const { return hashes_; }

    void set_verbose(bool v) { verbose_ = v; }
    bool active() const { return active_; }
    bool started() const { return started_; }

    /* Starts tracking and writes the initial "0\n" record. */
    bool start(const std::string& state_path);

    /* Stops tracking and writes the final "0\n" record. */
    void stop();

    /* Channel 1: Wayland wp_cursor_shape_v1 set_shape event. */
    void on_shape(uint32_t wp_shape, const void* client, const void* kb_focus_client,
                  const void* ptr_focus_client);

    /* Channel 2: Wayland wl_pointer::set_cursor SHM pixel buffer. */
    void on_surface_buffer(uint32_t w, uint32_t h, size_t stride, const uint8_t* pixels,
                           const void* client, bool is_xwayland, const void* kb_focus_client,
                           const void* ptr_focus_client);

    /* Client cleared cursor surface (e.g. hiding cursor while typing): holds state. */
    void on_surface_cleared(const void* client);

    /* Channel 3: XWayland XFixesCursorNotify verdict (from async XCB watcher). */
    void on_xfixes_class(CursorClass cls, const void* xwayland_client, const void* kb_focus_client,
                         const void* ptr_focus_client);

    /* Convenience wrapper taking an XFixes cursor name string. */
    void on_xfixes_cursor_name(std::string_view name, const void* xwayland_client,
                               const void* kb_focus_client, const void* ptr_focus_client);

    /* Keyboard focus changed to a new surface/client (or nullptr). */
    void on_keyboard_focus_changed(const void* new_kb_client, const void* ptr_focus_client,
                                   bool new_is_xwayland);

  private:
    static bool client_may_drive_focus(const void* client, const void* kb_focus_client,
                                       const void* ptr_focus_client);
    void        apply_class(CursorClass cls, const char* source);
    void        set_active(bool next_active, const char* source);

    CursorHashTable hashes_;
    std::string     state_path_;
    bool            started_            = false;
    bool            active_             = false;
    bool            verbose_            = false;
    bool            reentrant_          = false;
    const void*     last_cursor_client_ = nullptr;
    CursorClass     last_cursor_class_  = CursorClass::Unknown;
    CursorClass     xfixes_class_       = CursorClass::Unknown;
};

} // namespace omdroid::cursor_focus
