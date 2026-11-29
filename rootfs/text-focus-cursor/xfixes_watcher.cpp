/*
 * xfixes_watcher.cpp - Isolated async XFixes cursor-name watcher for XWayland.
 *
 * SPDX-License-Identifier: MIT
 */

#include "xfixes_watcher.hpp"

#include <array>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <poll.h>
#include <unistd.h>
#include <xcb/xcb.h>
#include <xcb/xfixes.h>

namespace omdroid::cursor_focus {

namespace {

constexpr std::array<const char*, 8> kTextCursorAtoms = {
    "text",          "vertical-text", "xterm",
    "ibeam",         "i-beam",        "text_cursor",
    "caret",         "028006030e0e7ebffc7f7070c0600140",
};

void close_fd(int& fd) {
    if (fd >= 0) {
        close(fd);
        fd = -1;
    }
}

} // namespace

XFixesWatcher::~XFixesWatcher() {
    stop();
}

bool XFixesWatcher::start(const std::string& display_name, int notify_write_fd) {
    if (running_.load(std::memory_order_acquire) || display_name.empty() || notify_write_fd < 0)
        return false;

    if (pipe2(stop_pipe_, O_NONBLOCK | O_CLOEXEC) != 0)
        return false;

    notify_write_fd_ = notify_write_fd;
    latest_class_.store(static_cast<uint8_t>(CursorClass::Unknown), std::memory_order_release);
    running_.store(true, std::memory_order_release);

    try {
        thread_ = std::thread(&XFixesWatcher::run, this, display_name);
    } catch (...) {
        running_.store(false, std::memory_order_release);
        close_fd(stop_pipe_[0]);
        close_fd(stop_pipe_[1]);
        return false;
    }
    return true;
}

void XFixesWatcher::stop() {
    if (stop_pipe_[1] >= 0) {
        char    byte = 'q';
        ssize_t r    = write(stop_pipe_[1], &byte, 1);
        (void)r;
    }
    if (thread_.joinable())
        thread_.join();
    running_.store(false, std::memory_order_release);
    close_fd(stop_pipe_[0]);
    close_fd(stop_pipe_[1]);
    notify_write_fd_ = -1;
}

void XFixesWatcher::run(std::string display_name) {
    int               screen_num = 0;
    xcb_connection_t* conn       = xcb_connect(display_name.c_str(), &screen_num);
    if (!conn || xcb_connection_has_error(conn)) {
        if (conn)
            xcb_disconnect(conn);
        running_.store(false, std::memory_order_release);
        return;
    }

    const xcb_query_extension_reply_t* ext = xcb_get_extension_data(conn, &xcb_xfixes_id);
    if (!ext || !ext->present) {
        xcb_disconnect(conn);
        running_.store(false, std::memory_order_release);
        return;
    }
    const uint8_t xfixes_cursor_event =
        static_cast<uint8_t>(ext->first_event + XCB_XFIXES_CURSOR_NOTIFY);

    xcb_xfixes_query_version_cookie_t ver_ck = xcb_xfixes_query_version(conn, 4, 0);
    xcb_xfixes_query_version_reply_t* ver_rp = xcb_xfixes_query_version_reply(conn, ver_ck, nullptr);
    if (!ver_rp) {
        xcb_disconnect(conn);
        running_.store(false, std::memory_order_release);
        return;
    }
    std::free(ver_rp);

    const xcb_setup_t*    setup = xcb_get_setup(conn);
    xcb_screen_iterator_t it    = xcb_setup_roots_iterator(setup);
    for (int i = 0; i < screen_num && it.rem > 0; i++)
        xcb_screen_next(&it);
    if (it.rem == 0 || !it.data) {
        xcb_disconnect(conn);
        running_.store(false, std::memory_order_release);
        return;
    }
    xcb_window_t root = it.data->root;

    /* Pre-intern every canonical I-beam name once so cursor events need zero roundtrips. */
    std::array<xcb_intern_atom_cookie_t, kTextCursorAtoms.size()> cookies{};
    std::array<xcb_atom_t, kTextCursorAtoms.size()>               text_atoms{};
    for (size_t i = 0; i < kTextCursorAtoms.size(); i++) {
        cookies[i] = xcb_intern_atom(conn, 0, static_cast<uint16_t>(std::strlen(kTextCursorAtoms[i])),
                                     kTextCursorAtoms[i]);
    }
    for (size_t i = 0; i < kTextCursorAtoms.size(); i++) {
        xcb_intern_atom_reply_t* rp = xcb_intern_atom_reply(conn, cookies[i], nullptr);
        if (rp) {
            text_atoms[i] = rp->atom;
            std::free(rp);
        }
    }

    xcb_xfixes_select_cursor_input(conn, root, XCB_XFIXES_CURSOR_NOTIFY_MASK_DISPLAY_CURSOR);
    xcb_flush(conn);

    const int xcb_fd = xcb_get_file_descriptor(conn);
    if (xcb_fd < 0) {
        xcb_disconnect(conn);
        running_.store(false, std::memory_order_release);
        return;
    }

    struct pollfd fds[2];
    fds[0].fd     = xcb_fd;
    fds[0].events = POLLIN;
    fds[1].fd     = stop_pipe_[0];
    fds[1].events = POLLIN;

    while (!xcb_connection_has_error(conn)) {
        fds[0].revents = 0;
        fds[1].revents = 0;
        int rc         = poll(fds, 2, -1);
        if (rc < 0) {
            if (errno == EINTR)
                continue;
            break;
        }
        if (fds[1].revents & (POLLIN | POLLHUP | POLLERR))
            break;
        if (fds[0].revents & (POLLERR | POLLHUP | POLLNVAL))
            break;

        while (xcb_generic_event_t* ev = xcb_poll_for_event(conn)) {
            uint8_t type = static_cast<uint8_t>(ev->response_type & ~0x80u);
            if (type == xfixes_cursor_event) {
                auto*       cev = reinterpret_cast<xcb_xfixes_cursor_notify_event_t*>(ev);
                CursorClass cls = CursorClass::Unknown;
                if (cev->name != XCB_ATOM_NONE) {
                    cls = CursorClass::NonText;
                    for (xcb_atom_t a : text_atoms) {
                        if (a != XCB_ATOM_NONE && cev->name == a) {
                            cls = CursorClass::Text;
                            break;
                        }
                    }
                }
                latest_class_.store(static_cast<uint8_t>(cls), std::memory_order_release);
                if (notify_write_fd_ >= 0) {
                    char    b = 'c';
                    ssize_t w = write(notify_write_fd_, &b, 1);
                    (void)w;
                }
            }
            std::free(ev);
        }
    }

    xcb_disconnect(conn);
    running_.store(false, std::memory_order_release);
}

} // namespace omdroid::cursor_focus
