/*
 * cursor_focus_core.cpp - Pure core for Omdroid's cursor-shape text-focus sensor.
 *
 * SPDX-License-Identifier: MIT
 */

#include "cursor_focus_core.hpp"

#include <algorithm>
#include <cctype>
#include <cerrno>
#include <climits>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <fstream>
#include <sys/stat.h>
#include <unistd.h>

namespace omdroid::cursor_focus {

namespace {

constexpr size_t   kRecordMax         = 64;
constexpr uint32_t kXcursorImageType  = 0xfffd0002u;
constexpr uint32_t kMaxXcursorToc     = 4096;
constexpr size_t   kMaxXcursorFileLen = 16u * 1024u * 1024u;
constexpr int      kMaxThemeDepth     = 4;

struct ReentrancyGuard {
    bool& flag;
    bool  acquired = false;
    explicit ReentrancyGuard(bool& f) : flag(f) {
        if (!flag) {
            flag     = true;
            acquired = true;
        }
    }
    ~ReentrancyGuard() {
        if (acquired)
            flag = false;
    }
};

uint32_t read_u32_le(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}

bool read_file_bounded(const std::string& path, std::vector<uint8_t>* out) {
    int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0)
        return false;

    struct stat st {};
    if (fstat(fd, &st) != 0 || !S_ISREG(st.st_mode) || st.st_size <= 0 ||
        static_cast<size_t>(st.st_size) > kMaxXcursorFileLen) {
        close(fd);
        return false;
    }

    out->resize(static_cast<size_t>(st.st_size));
    size_t done = 0;
    while (done < out->size()) {
        ssize_t n = read(fd, out->data() + done, out->size() - done);
        if (n < 0) {
            if (errno == EINTR)
                continue;
            close(fd);
            out->clear();
            return false;
        }
        if (n == 0)
            break;
        done += static_cast<size_t>(n);
    }
    close(fd);
    out->resize(done);
    return done >= 16;
}

std::vector<std::string> parse_theme_inherits(const std::string& index_theme_path) {
    std::vector<std::string> inherited;
    std::ifstream            in(index_theme_path);
    if (!in)
        return inherited;

    std::string line;
    while (std::getline(in, line)) {
        if (line.rfind("Inherits=", 0) != 0)
            continue;
        std::string rest = line.substr(9);
        size_t      pos  = 0;
        while (pos < rest.size()) {
            size_t next = rest.find_first_of(",;:", pos);
            if (next == std::string::npos)
                next = rest.size();
            size_t a = pos;
            while (a < next && std::isspace(static_cast<unsigned char>(rest[a])))
                a++;
            size_t b = next;
            while (b > a && std::isspace(static_cast<unsigned char>(rest[b - 1])))
                b--;
            if (b > a)
                inherited.emplace_back(rest.substr(a, b - a));
            pos = next + 1;
        }
    }
    return inherited;
}

} // namespace

int record_write(const char* path, const char* content) {
    char    current[kRecordMax];
    size_t  want = std::strlen(content);
    ssize_t have = -1;
    char    tmp[PATH_MAX];
    size_t  done = 0;

    if (!path || !*path || want >= kRecordMax) {
        errno = EINVAL;
        return -1;
    }

    int rfd = open(path, O_RDONLY | O_CLOEXEC);
    if (rfd >= 0) {
        have = read(rfd, current, sizeof current);
        close(rfd);
    }

    if (have >= 0 && static_cast<size_t>(have) == want && std::memcmp(current, content, want) == 0)
        return 0;

    if (std::snprintf(tmp, sizeof tmp, "%s.tmp.%ld", path, static_cast<long>(getpid())) >=
        static_cast<int>(sizeof tmp)) {
        errno = ENAMETOOLONG;
        return -1;
    }

    int fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    if (fd < 0)
        return -1;

    while (done < want) {
        ssize_t written = write(fd, content + done, want - done);
        if (written < 0) {
            if (errno == EINTR)
                continue;
            close(fd);
            unlink(tmp);
            return -1;
        }
        done += static_cast<size_t>(written);
    }

    if (close(fd) != 0) {
        unlink(tmp);
        return -1;
    }
    if (rename(tmp, path) != 0) {
        unlink(tmp);
        return -1;
    }
    return 1;
}

bool is_disabled_by_env(const char* env_val) {
    return env_val != nullptr && std::strcmp(env_val, "0") == 0;
}

std::string resolve_state_path(const char* env_override, const char* xdg_runtime_dir) {
    if (env_override && *env_override)
        return std::string(env_override);
    if (xdg_runtime_dir && *xdg_runtime_dir)
        return std::string(xdg_runtime_dir) + "/omdroid-text-focus-cursor";
    return {};
}

CursorClass classify_wp_shape(uint32_t wp_shape) {
    if (wp_shape == kWpShapeText || wp_shape == kWpShapeVerticalText)
        return CursorClass::Text;
    return CursorClass::NonText;
}

CursorClass classify_cursor_name(std::string_view name) {
    if (name.empty())
        return CursorClass::Unknown;

    char   lower[64];
    size_t len = name.size();
    if (len >= sizeof lower)
        return CursorClass::NonText;

    for (size_t i = 0; i < len; i++)
        lower[i] = static_cast<char>(std::tolower(static_cast<unsigned char>(name[i])));
    lower[len] = '\0';

    std::string_view sv(lower, len);
    if (sv == "text" || sv == "vertical-text" || sv == "xterm" || sv == "ibeam" ||
        sv == "i-beam" || sv == "text_cursor" || sv == "caret" ||
        sv == "028006030e0e7ebffc7f7070c0600140") {
        return CursorClass::Text;
    }
    return CursorClass::NonText;
}

uint64_t hash_argb8888_buffer(uint32_t w, uint32_t h, size_t stride, const uint8_t* pixels,
                              bool* all_transparent_out) {
    if (all_transparent_out)
        *all_transparent_out = true;

    if (!pixels || w == 0 || h == 0 || w > kMaxCursorEdge || h > kMaxCursorEdge ||
        stride < static_cast<size_t>(w) * 4u) {
        return 0;
    }

    uint64_t hval = 0xcbf29ce484222325ULL;
    auto     mix  = [&hval](uint8_t b) {
        hval ^= static_cast<uint64_t>(b);
        hval *= 0x100000001b3ULL;
    };

    for (uint32_t v : {w, h}) {
        mix(static_cast<uint8_t>(v & 0xffu));
        mix(static_cast<uint8_t>((v >> 8) & 0xffu));
        mix(static_cast<uint8_t>((v >> 16) & 0xffu));
        mix(static_cast<uint8_t>((v >> 24) & 0xffu));
    }

    bool all_transparent = true;
    const size_t row_bytes = static_cast<size_t>(w) * 4u;
    for (uint32_t y = 0; y < h; y++) {
        const uint8_t* row = pixels + static_cast<size_t>(y) * stride;
        for (size_t x = 0; x < row_bytes; x += 4u) {
            if (row[x + 3] != 0)
                all_transparent = false;
            mix(row[x + 0]);
            mix(row[x + 1]);
            mix(row[x + 2]);
            mix(row[x + 3]);
        }
    }

    if (all_transparent_out)
        *all_transparent_out = all_transparent;
    return hval;
}

size_t CursorHashTable::load_xcursor_file(const std::string& path) {
    std::vector<uint8_t> data;
    if (!read_file_bounded(path, &data))
        return 0;
    if (std::memcmp(data.data(), "Xcur", 4) != 0)
        return 0;

    uint32_t header = read_u32_le(data.data() + 4);
    uint32_t ntoc   = read_u32_le(data.data() + 12);
    if (header < 16 || ntoc == 0 || ntoc > kMaxXcursorToc)
        return 0;
    if (static_cast<size_t>(header) + static_cast<size_t>(ntoc) * 12u > data.size())
        return 0;

    size_t added = 0;
    for (uint32_t i = 0; i < ntoc; i++) {
        const uint8_t* entry = data.data() + header + static_cast<size_t>(i) * 12u;
        uint32_t       type  = read_u32_le(entry + 0);
        uint32_t       pos   = read_u32_le(entry + 8);
        if (type != kXcursorImageType)
            continue;
        if (static_cast<size_t>(pos) + 36u > data.size())
            continue;

        const uint8_t* chunk    = data.data() + pos;
        uint32_t       ch_hdr   = read_u32_le(chunk + 0);
        uint32_t       w        = read_u32_le(chunk + 16);
        uint32_t       h        = read_u32_le(chunk + 20);
        if (ch_hdr < 36 || w == 0 || h == 0 || w > kMaxCursorEdge || h > kMaxCursorEdge)
            continue;

        size_t pix_bytes = static_cast<size_t>(w) * static_cast<size_t>(h) * 4u;
        if (static_cast<size_t>(pos) + static_cast<size_t>(ch_hdr) + pix_bytes > data.size())
            continue;

        bool     all_transparent = true;
        uint64_t hv              = hash_argb8888_buffer(w, h, static_cast<size_t>(w) * 4u,
                                                        chunk + ch_hdr, &all_transparent);
        if (!all_transparent) {
            hashes_.push_back(hv);
            added++;
        }
    }

    finalize();
    return added;
}

size_t CursorHashTable::load_cursor_dir(const std::string& cursors_dir) {
    static constexpr const char* kTextNames[] = {
        "text", "vertical-text", "xterm", "ibeam", "text_cursor",
    };
    size_t added = 0;
    for (const char* name : kTextNames)
        added += load_xcursor_file(cursors_dir + "/" + name);
    return added;
}

void CursorHashTable::load_theme_recursive(const std::string&              theme,
                                           const std::vector<std::string>& icon_roots,
                                           std::vector<std::string>& visited, int depth) {
    if (theme.empty() || depth > kMaxThemeDepth)
        return;
    if (std::find(visited.begin(), visited.end(), theme) != visited.end())
        return;
    visited.push_back(theme);

    for (const auto& root : icon_roots) {
        std::string base = root + "/" + theme;
        load_cursor_dir(base + "/cursors");
        auto inherits = parse_theme_inherits(base + "/index.theme");
        for (const auto& parent : inherits)
            load_theme_recursive(parent, icon_roots, visited, depth + 1);
    }
}

size_t CursorHashTable::load_default_themes() {
    std::vector<std::string> icon_roots;
    if (const char* xdg = std::getenv("XDG_DATA_HOME"); xdg && *xdg)
        icon_roots.emplace_back(std::string(xdg) + "/icons");
    if (const char* home = std::getenv("HOME"); home && *home) {
        icon_roots.emplace_back(std::string(home) + "/.local/share/icons");
        icon_roots.emplace_back(std::string(home) + "/.icons");
    }
    icon_roots.emplace_back("/usr/share/icons");

    std::vector<std::string> visited;
    if (const char* theme = std::getenv("XCURSOR_THEME"); theme && *theme)
        load_theme_recursive(theme, icon_roots, visited, 0);
    load_theme_recursive("default", icon_roots, visited, 0);
    load_theme_recursive("Adwaita", icon_roots, visited, 0);
    load_theme_recursive("AdwaitaLegacy", icon_roots, visited, 0);

    finalize();
    return hashes_.size();
}

void CursorHashTable::finalize() {
    std::sort(hashes_.begin(), hashes_.end());
    hashes_.erase(std::unique(hashes_.begin(), hashes_.end()), hashes_.end());
}

CursorClass CursorHashTable::classify_buffer(uint32_t w, uint32_t h, size_t stride,
                                             const uint8_t* pixels) const {
    bool     all_transparent = true;
    uint64_t hv              = hash_argb8888_buffer(w, h, stride, pixels, &all_transparent);
    if (all_transparent)
        return CursorClass::Hidden;
    if (std::binary_search(hashes_.begin(), hashes_.end(), hv))
        return CursorClass::Text;
    return CursorClass::NonText;
}

bool CursorHashTable::read_first_xcursor_image(const std::string& path, uint32_t* out_w,
                                               uint32_t*             out_h,
                                               std::vector<uint8_t>* out_pixels) {
    std::vector<uint8_t> data;
    if (!read_file_bounded(path, &data))
        return false;
    if (std::memcmp(data.data(), "Xcur", 4) != 0)
        return false;

    uint32_t header = read_u32_le(data.data() + 4);
    uint32_t ntoc   = read_u32_le(data.data() + 12);
    if (header < 16 || ntoc == 0 || ntoc > kMaxXcursorToc)
        return false;
    if (static_cast<size_t>(header) + static_cast<size_t>(ntoc) * 12u > data.size())
        return false;

    for (uint32_t i = 0; i < ntoc; i++) {
        const uint8_t* entry = data.data() + header + static_cast<size_t>(i) * 12u;
        uint32_t       type  = read_u32_le(entry + 0);
        uint32_t       pos   = read_u32_le(entry + 8);
        if (type != kXcursorImageType || static_cast<size_t>(pos) + 36u > data.size())
            continue;

        const uint8_t* chunk  = data.data() + pos;
        uint32_t       ch_hdr = read_u32_le(chunk + 0);
        uint32_t       w      = read_u32_le(chunk + 16);
        uint32_t       h      = read_u32_le(chunk + 20);
        if (ch_hdr < 36 || w == 0 || h == 0 || w > kMaxCursorEdge || h > kMaxCursorEdge)
            continue;

        size_t pix_bytes = static_cast<size_t>(w) * static_cast<size_t>(h) * 4u;
        if (static_cast<size_t>(pos) + static_cast<size_t>(ch_hdr) + pix_bytes > data.size())
            continue;

        if (out_w)
            *out_w = w;
        if (out_h)
            *out_h = h;
        if (out_pixels) {
            out_pixels->assign(chunk + ch_hdr, chunk + ch_hdr + pix_bytes);
        }
        return true;
    }
    return false;
}

bool CursorFocusTracker::start(const std::string& state_path) {
    if (state_path.empty())
        return false;
    state_path_         = state_path;
    started_            = true;
    active_             = false;
    last_cursor_client_ = nullptr;
    last_cursor_class_  = CursorClass::Unknown;
    xfixes_class_       = CursorClass::Unknown;
    return record_write(state_path_.c_str(), "0\n") >= 0;
}

void CursorFocusTracker::stop() {
    if (!started_)
        return;
    started_            = false;
    active_             = false;
    last_cursor_client_ = nullptr;
    last_cursor_class_  = CursorClass::Unknown;
    xfixes_class_       = CursorClass::Unknown;
    if (!state_path_.empty())
        record_write(state_path_.c_str(), "0\n");
}

bool CursorFocusTracker::client_may_drive_focus(const void* client, const void* kb_focus_client,
                                                const void* ptr_focus_client) {
    if (!client)
        return false;
    if (kb_focus_client)
        return client == kb_focus_client;
    return ptr_focus_client == nullptr || client == ptr_focus_client;
}

void CursorFocusTracker::set_active(bool next_active, const char* source) {
    if (!started_ || state_path_.empty())
        return;
    const char* rec     = next_active ? "1 0 0\n" : "0\n";
    int         changed = record_write(state_path_.c_str(), rec);
    active_             = next_active;
    if (changed < 0) {
        std::fprintf(stderr, "omdroid-text-focus-cursor: cannot write %s: %s\n",
                     state_path_.c_str(), std::strerror(errno));
    } else if (verbose_ && changed > 0) {
        std::fprintf(stderr, "omdroid-text-focus-cursor: %s -> %s", source, rec);
    }
}

void CursorFocusTracker::apply_class(CursorClass cls, const char* source) {
    if (cls == CursorClass::Text)
        set_active(true, source);
    else if (cls == CursorClass::NonText)
        set_active(false, source);
}

void CursorFocusTracker::on_shape(uint32_t wp_shape, const void* client,
                                  const void* kb_focus_client, const void* ptr_focus_client) {
    ReentrancyGuard guard(reentrant_);
    if (!guard.acquired || !started_)
        return;

    CursorClass cls     = classify_wp_shape(wp_shape);
    last_cursor_client_ = client;
    last_cursor_class_  = cls;
    if (client_may_drive_focus(client, kb_focus_client, ptr_focus_client))
        apply_class(cls, "cursor-shape");
}

void CursorFocusTracker::on_surface_buffer(uint32_t w, uint32_t h, size_t stride,
                                           const uint8_t* pixels, const void* client,
                                           bool is_xwayland, const void* kb_focus_client,
                                           const void* ptr_focus_client) {
    ReentrancyGuard guard(reentrant_);
    if (!guard.acquired || !started_)
        return;

    CursorClass cls = hashes_.classify_buffer(w, h, stride, pixels);
    if (cls == CursorClass::Hidden)
        return;

    const char* source = "cursor-shm";
    if (cls == CursorClass::NonText && is_xwayland && xfixes_class_ == CursorClass::Text) {
        cls    = CursorClass::Text;
        source = "cursor-xfixes-fallback";
    }

    last_cursor_client_ = client;
    last_cursor_class_  = cls;
    if (client_may_drive_focus(client, kb_focus_client, ptr_focus_client))
        apply_class(cls, source);
}

void CursorFocusTracker::on_surface_cleared(const void* client) {
    (void)client;
    /*
     * Hiding the cursor (wl_pointer.set_cursor with a NULL surface) happens on
     * keypress in many apps and browsers; holding the current state avoids
     * dismissing the Android keyboard on the first character typed.
     */
}

void CursorFocusTracker::on_xfixes_class(CursorClass cls, const void* xwayland_client,
                                         const void* kb_focus_client,
                                         const void* ptr_focus_client) {
    ReentrancyGuard guard(reentrant_);
    if (!guard.acquired || !started_)
        return;

    xfixes_class_ = cls;
    if (cls == CursorClass::Unknown || !xwayland_client)
        return;

    last_cursor_client_ = xwayland_client;
    last_cursor_class_  = cls;
    if (client_may_drive_focus(xwayland_client, kb_focus_client, ptr_focus_client))
        apply_class(cls, "cursor-xfixes");
}

void CursorFocusTracker::on_xfixes_cursor_name(std::string_view name, const void* xwayland_client,
                                               const void* kb_focus_client,
                                               const void* ptr_focus_client) {
    on_xfixes_class(classify_cursor_name(name), xwayland_client, kb_focus_client, ptr_focus_client);
}

void CursorFocusTracker::on_keyboard_focus_changed(const void* new_kb_client,
                                                   const void* ptr_focus_client,
                                                   bool        new_is_xwayland) {
    ReentrancyGuard guard(reentrant_);
    if (!guard.acquired || !started_)
        return;

    if (!new_is_xwayland)
        xfixes_class_ = CursorClass::Unknown;

    if (!new_kb_client) {
        set_active(false, "focus-none");
        return;
    }

    if (new_kb_client == last_cursor_client_ && ptr_focus_client == new_kb_client &&
        last_cursor_class_ == CursorClass::Text) {
        set_active(true, "focus-promote");
        return;
    }

    set_active(false, "focus-change");
}

} // namespace omdroid::cursor_focus
