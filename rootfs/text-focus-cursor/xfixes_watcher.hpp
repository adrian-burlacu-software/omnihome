/*
 * xfixes_watcher.hpp - Isolated async XFixes cursor-name watcher for XWayland.
 *
 * Runs its own XCB connection on a dedicated worker thread so Hyprland's main
 * Wayland thread NEVER blocks on an X11 request to XWayland (avoiding the
 * classic compositor <-> XWayland roundtrip deadlock). Communication back to
 * the compositor thread is a single atomic CursorClass plus a non-blocking
 * 1-byte write to a pipe registered on Hyprland's wl_event_loop.
 *
 * SPDX-License-Identifier: MIT
 */

#pragma once

#include "cursor_focus_core.hpp"

#include <atomic>
#include <string>
#include <thread>

namespace omdroid::cursor_focus {

class XFixesWatcher {
  public:
    XFixesWatcher() = default;
    ~XFixesWatcher();

    XFixesWatcher(const XFixesWatcher&)            = delete;
    XFixesWatcher& operator=(const XFixesWatcher&) = delete;

    /*
     * Starts watching XFixesCursorNotify on display_name (e.g. ":1").
     * notify_write_fd must be a non-blocking pipe write end owned by the caller
     * that remains open until stop() returns.
     */
    bool start(const std::string& display_name, int notify_write_fd);

    /* Signals the worker thread to exit and joins it cleanly. */
    void stop();

    bool        running() const { return running_.load(std::memory_order_acquire); }
    CursorClass latest_class() const {
        return static_cast<CursorClass>(latest_class_.load(std::memory_order_acquire));
    }

  private:
    void run(std::string display_name);

    int                  stop_pipe_[2]    = {-1, -1};
    int                  notify_write_fd_ = -1;
    std::atomic<bool>    running_{false};
    std::atomic<uint8_t> latest_class_{static_cast<uint8_t>(CursorClass::Unknown)};
    std::thread          thread_;
};

} // namespace omdroid::cursor_focus
