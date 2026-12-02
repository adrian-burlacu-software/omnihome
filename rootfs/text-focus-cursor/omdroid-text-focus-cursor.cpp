/*
 * omdroid-text-focus-cursor.cpp - Hyprland 0.56.1 cursor-shape text-focus plugin.
 *
 * Publishes text-input focus inferred from the focused surface's cursor shape
 * to $XDG_RUNTIME_DIR/omdroid-text-focus-cursor in the same record format as
 * omdroid-text-focus and omdroid-text-focus-a11y ("1 0 0\n" or "0\n").
 *
 * Three observation channels, zero CFunctionHook binary trampolines (which are
 * stubbed out on aarch64 in Hyprland 0.56.1):
 *   1. PROTO::cursorShape->m_events.setShape  (Wayland wp_cursor_shape_v1)
 *   2. g_pSeatManager->m_events.setCursor + cursor surface commit
 *      (XWayland + legacy Wayland SHM cursor pixel hash vs installed themes)
 *   3. Optional async XFixesCursorNotify watcher on XWayland's X11 display
 *      (named X11 cursors when pixels differ from the stock theme)
 *
 * Hard disable switch: OMDROID_TEXT_FOCUS_CURSOR=0 in the environment.
 *
 * SPDX-License-Identifier: MIT
 */

#include "cursor_focus_core.hpp"
#include "cursor_buffer_access.hpp"
#include "xfixes_watcher.hpp"

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <libdrm/drm_fourcc.h>
#include <memory>
#include <unistd.h>
#include <wayland-server-core.h>

#include <src/Compositor.hpp>
#include <src/event/EventBus.hpp>
#include <src/managers/SeatManager.hpp>
#include <src/plugins/PluginAPI.hpp>
#include <src/protocols/CursorShape.hpp>
#include <src/protocols/core/Compositor.hpp>
#include <src/protocols/core/Shm.hpp>
#include <src/xwayland/XWayland.hpp>

static_assert(WP_CURSOR_SHAPE_DEVICE_V1_SHAPE_TEXT == omdroid::cursor_focus::kWpShapeText,
              "wp_cursor_shape_v1 TEXT enum mismatch");
static_assert(WP_CURSOR_SHAPE_DEVICE_V1_SHAPE_VERTICAL_TEXT ==
                  omdroid::cursor_focus::kWpShapeVerticalText,
              "wp_cursor_shape_v1 VERTICAL_TEXT enum mismatch");

using namespace omdroid::cursor_focus;

namespace {

/* Ensure GCC never strips the inline ABI hash symbol Hyprland checks via dlsym. */
extern "C" EXPORT const char* (*const omdroid_keep_client_hash_sym)() =
    &__hyprland_api_get_client_hash;

struct PluginState {
    HANDLE             handle = nullptr;
    CursorFocusTracker tracker;
    XFixesWatcher      xfixes;
    int                xfixes_pipe[2] = {-1, -1};
    wl_event_source*   xfixes_source  = nullptr;
    bool               xfixes_tried   = false;

    CHyprSignalListener on_set_shape;
    CHyprSignalListener on_set_cursor;
    CHyprSignalListener on_kb_focus;
    CHyprSignalListener on_exit;

    WP<CWLSurfaceResource> watched_cursor_surf;
    CHyprSignalListener    on_cursor_commit;
    CHyprSignalListener    on_cursor_destroy;
};

std::unique_ptr<PluginState> g_state;

wl_client* current_xwayland_client() {
#ifndef NO_XWAYLAND
    if (g_pXWayland && g_pXWayland->m_server)
        return g_pXWayland->m_server->m_xwaylandClient;
#endif
    return nullptr;
}

wl_client* current_kb_focus_client() {
    if (!g_pSeatManager)
        return nullptr;
    if (auto surf = g_pSeatManager->m_state.keyboardFocus.lock())
        return surf->client();
    return nullptr;
}

wl_client* current_ptr_focus_client() {
    if (!g_pSeatManager)
        return nullptr;
    if (auto surf = g_pSeatManager->m_state.pointerFocus.lock())
        return surf->client();
    return nullptr;
}

int on_xfixes_pipe_readable(int fd, uint32_t mask, void* data) {
    (void)mask;
    auto* st = static_cast<PluginState*>(data);
    if (!st)
        return 0;

    char buf[64];
    while (read(fd, buf, sizeof buf) > 0) {
    }

    try {
        wl_client* xw = current_xwayland_client();
        if (xw) {
            st->tracker.on_xfixes_class(st->xfixes.latest_class(), xw, current_kb_focus_client(),
                                        current_ptr_focus_client());
        }
    } catch (...) {
    }
    return 0;
}

void maybe_start_xfixes(PluginState* st) {
    if (!st || st->xfixes_tried || st->xfixes.running())
        return;
    if (!g_pCompositor || !g_pCompositor->m_wlEventLoop)
        return;
    if (!current_xwayland_client())
        return;

    const char* dpy      = std::getenv("DISPLAY");
    const char* host_dpy = std::getenv("PHOSHDROID_XDISPLAY");
    if (!dpy || !*dpy)
        return;
    /* Never attach to the host Xlorie display (:0) that cage sits on. */
    if (host_dpy && *host_dpy && std::strcmp(dpy, host_dpy) == 0)
        return;

    st->xfixes_tried = true;
    if (pipe2(st->xfixes_pipe, O_NONBLOCK | O_CLOEXEC) != 0)
        return;

    st->xfixes_source = wl_event_loop_add_fd(g_pCompositor->m_wlEventLoop, st->xfixes_pipe[0],
                                             WL_EVENT_READABLE, on_xfixes_pipe_readable, st);
    if (!st->xfixes_source) {
        close(st->xfixes_pipe[0]);
        close(st->xfixes_pipe[1]);
        st->xfixes_pipe[0] = -1;
        st->xfixes_pipe[1] = -1;
        return;
    }

    if (!st->xfixes.start(dpy, st->xfixes_pipe[1])) {
        wl_event_source_remove(st->xfixes_source);
        st->xfixes_source = nullptr;
        close(st->xfixes_pipe[0]);
        close(st->xfixes_pipe[1]);
        st->xfixes_pipe[0] = -1;
        st->xfixes_pipe[1] = -1;
    } else {
        std::fprintf(stderr, "omdroid-text-focus-cursor: watching XWayland XFixes on %s\n", dpy);
    }
}

void inspect_cursor_surface(PluginState* st, const SP<CWLSurfaceResource>& surf) {
    if (!st || !surf)
        return;

    wl_client* client = surf->client();
    if (!client)
        return;

    wl_client* xw          = current_xwayland_client();
    bool       is_xwayland = (xw != nullptr && client == xw);
    if (is_xwayland)
        maybe_start_xfixes(st);

    if (!surf->m_current.buffer)
        return;

    auto buf = surf->m_current.buffer.m_buffer;
    if (!buf || !buf->good())
        return;

    if (buf->type() != Aquamarine::BUFFER_TYPE_SHM)
        return;
    if ((buf->caps() & Aquamarine::BUFFER_CAPABILITY_DATAPTR) == 0)
        return;

    int w = static_cast<int>(buf->size.x);
    int h = static_cast<int>(buf->size.y);
    if (w <= 0 || h <= 0 || w > static_cast<int>(kMaxCursorEdge) ||
        h > static_cast<int>(kMaxCursorEdge)) {
        return;
    }

    visit_shm_cursor_pixels(*buf, static_cast<uint32_t>(w), static_cast<uint32_t>(h),
                            [&](const uint8_t* ptr, uint32_t fmt, size_t stride) {
        if (fmt == DRM_FORMAT_ARGB8888 || fmt == 0u /* WL_SHM_FORMAT_ARGB8888 */) {
            st->tracker.on_surface_buffer(static_cast<uint32_t>(w), static_cast<uint32_t>(h),
                                          stride, ptr, client, is_xwayland,
                                          current_kb_focus_client(), current_ptr_focus_client());
        }
    });
}

void detach_cursor_surface(PluginState* st) {
    if (!st)
        return;
    st->on_cursor_commit.reset();
    st->on_cursor_destroy.reset();
    st->watched_cursor_surf.reset();
}

void shutdown_state() {
    if (!g_state)
        return;
    PluginState* st = g_state.get();
    detach_cursor_surface(st);
    st->on_set_shape.reset();
    st->on_set_cursor.reset();
    st->on_kb_focus.reset();
    st->on_exit.reset();

    if (st->xfixes_source) {
        wl_event_source_remove(st->xfixes_source);
        st->xfixes_source = nullptr;
    }
    st->xfixes.stop();
    if (st->xfixes_pipe[0] >= 0) {
        close(st->xfixes_pipe[0]);
        st->xfixes_pipe[0] = -1;
    }
    if (st->xfixes_pipe[1] >= 0) {
        close(st->xfixes_pipe[1]);
        st->xfixes_pipe[1] = -1;
    }

    st->tracker.stop();
    g_state.reset();
}

} // namespace

APICALL EXPORT std::string PLUGIN_API_VERSION() {
    (void)omdroid_keep_client_hash_sym;
    return HYPRLAND_API_VERSION;
}

APICALL EXPORT PLUGIN_DESCRIPTION_INFO PLUGIN_INIT(HANDLE handle) {
    PLUGIN_DESCRIPTION_INFO info = {
        .name        = "omdroid-text-focus-cursor",
        .description = "Publishes cursor-shape text focus for X11 and Wayland clients",
        .author      = "Omdroid",
        .version     = "0.1",
    };

    if (is_disabled_by_env(std::getenv("OMDROID_TEXT_FOCUS_CURSOR"))) {
        std::fprintf(stderr,
                     "omdroid-text-focus-cursor: disabled by OMDROID_TEXT_FOCUS_CURSOR=0\n");
        return info;
    }

    std::string state_path = resolve_state_path(std::getenv("OMDROID_TEXT_FOCUS_CURSOR_PATH"),
                                                std::getenv("XDG_RUNTIME_DIR"));
    if (state_path.empty()) {
        std::fprintf(stderr, "omdroid-text-focus-cursor: XDG_RUNTIME_DIR unset; staying idle\n");
        return info;
    }

    try {
        auto st    = std::make_unique<PluginState>();
        st->handle = handle;
        st->tracker.set_verbose(std::getenv("OMDROID_TEXT_FOCUS_CURSOR_VERBOSE") != nullptr);
        size_t loaded = st->tracker.hashes().load_default_themes();
        if (!st->tracker.start(state_path)) {
            std::fprintf(stderr, "omdroid-text-focus-cursor: failed to initialize %s\n",
                         state_path.c_str());
            return info;
        }

        PluginState* raw = st.get();

        if (PROTO::cursorShape) {
            st->on_set_shape = PROTO::cursorShape->m_events.setShape.listen(
                [raw](const CCursorShapeProtocol::SSetShapeEvent& ev) {
                    try {
                        wl_client* client = ev.pMgr ? ev.pMgr->client() : nullptr;
                        raw->tracker.on_shape(static_cast<uint32_t>(ev.shape), client,
                                              current_kb_focus_client(),
                                              current_ptr_focus_client());
                    } catch (...) {
                    }
                });
        }

        if (g_pSeatManager) {
            st->on_set_cursor = g_pSeatManager->m_events.setCursor.listen(
                [raw](const CSeatManager::SSetCursorEvent& ev) {
                    try {
                        if (!ev.surf) {
                            detach_cursor_surface(raw);
                            raw->tracker.on_surface_cleared(current_ptr_focus_client());
                            return;
                        }
                        if (raw->watched_cursor_surf.lock() != ev.surf) {
                            detach_cursor_surface(raw);
                            raw->watched_cursor_surf = ev.surf;
                            WP<CWLSurfaceResource> weak_surf = ev.surf;
                            raw->on_cursor_commit = ev.surf->m_events.commit.listen(
                                [raw, weak_surf]() {
                                    try {
                                        if (auto s = weak_surf.lock())
                                            inspect_cursor_surface(raw, s);
                                    } catch (...) {
                                    }
                                });
                            raw->on_cursor_destroy = ev.surf->m_events.destroy.listen([raw]() {
                                try {
                                    detach_cursor_surface(raw);
                                } catch (...) {
                                }
                            });
                        }
                        inspect_cursor_surface(raw, ev.surf);
                    } catch (...) {
                    }
                });
        }

        if (Event::bus()) {
            st->on_kb_focus = Event::bus()->m_events.input.keyboard.focus.listen(
                [raw](const SP<CWLSurfaceResource>& surf) {
                    try {
                        wl_client* kb_client = surf ? surf->client() : nullptr;
                        wl_client* xw        = current_xwayland_client();
                        bool       is_xw     = (kb_client != nullptr && xw != nullptr &&
                                                kb_client == xw);
                        if (is_xw)
                            maybe_start_xfixes(raw);
                        raw->tracker.on_keyboard_focus_changed(kb_client,
                                                               current_ptr_focus_client(), is_xw);
                    } catch (...) {
                    }
                });
            st->on_exit = Event::bus()->m_events.exit.listen([]() {
                try {
                    if (g_state)
                        g_state->tracker.stop();
                } catch (...) {
                }
            });
        }

        maybe_start_xfixes(raw);
        g_state = std::move(st);

        std::fprintf(stderr,
                     "omdroid-text-focus-cursor: loaded (%zu theme hashes) -> %s\n", loaded,
                     state_path.c_str());
    } catch (const std::exception& e) {
        std::fprintf(stderr, "omdroid-text-focus-cursor: init failed: %s\n", e.what());
        shutdown_state();
    } catch (...) {
        std::fprintf(stderr, "omdroid-text-focus-cursor: init failed (unknown exception)\n");
        shutdown_state();
    }

    return info;
}

APICALL EXPORT void PLUGIN_EXIT() {
    try {
        shutdown_state();
        std::fprintf(stderr, "omdroid-text-focus-cursor: unloaded\n");
    } catch (...) {
    }
}
