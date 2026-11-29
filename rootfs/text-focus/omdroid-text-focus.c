/*
 * omdroid-text-focus - passive text-input focus sensor for Omdroid.
 *
 * The Android keyboard has to be summoned by hand from the extra-keys bar,
 * because the host cannot see whether anything inside the guest wants text
 * input. This program answers exactly that question and nothing else: it binds
 * zwp_input_method_manager_v2 on the session compositor (Hyprland), takes the
 * default seat and writes the state of text-input focus to one small file.
 *
 * Record format (one line, replaced atomically):
 *
 *   "1 <content_hint> <content_purpose>\n"   a text field has focus
 *   "0\n"                                   nothing has text focus
 *
 * The file lives at $XDG_RUNTIME_DIR/omdroid-text-focus by default, which the
 * host app bind-mounts as <prefix>/tmp/omarchy-runtime (docs/omarchy/
 * launch-contract.md section 15, docs/omarchy/ime-text-focus.md).
 *
 * Why it cannot break typing: it never calls grab_keyboard, so Hyprland keeps
 * sending every key to the focused client (InputManager::onKeyboardKey takes the
 * HASIME = IME && IME->hasGrab() path only for a grabbed IME). It never sends
 * commit_string, set_preedit_string or delete_surrounding_text either, so the
 * only state it ever commits is empty. The one request the protocol does expect
 * after a done event is commit, and an empty commit changes nothing.
 *
 * Events, in the order Hyprland 0.56.1 sends them (CInputMethodRelay::
 * activateIME -> CTextInput::commitStateToIME -> CInputMethodV2::done):
 *
 *   activate -> surrounding_text -> text_change_cause -> content_type -> done
 *
 * The record is written on done (so it carries the content type that follows
 * activate), and on deactivate immediately.
 *
 * Exit codes, all logged to stderr by the caller (start.sh sends the session
 * log to /tmp/omarchy-session.log); omdroid-text-focus-run.sh acts on them:
 *
 *   0  asked to stop (SIGTERM/SIGINT), or the display closed while stopping
 *   1  usage error, self-test failure, or XDG_RUNTIME_DIR unset
 *   2  no Wayland display to connect to
 *   3  the compositor does not offer zwp_input_method_manager_v2 (fatal: the
 *      sensor cannot ever work on this compositor)
 *   4  the display connection was lost (retried in place, then restarted by
 *      the supervisor if this process dies)
 *   5  unavailable: another input method already holds this seat (fatal)
 *   6  no compositor in XDG_RUNTIME_DIR offers zwp_input_method_manager_v2
 *      after the discovery window (fatal; --display skips discovery)
 *
 * Display discovery: WAYLAND_DISPLAY is not trusted. start.sh exports
 * wayland-omarchy, which is not a socket at all - cage owns wayland-0 and
 * Hyprland takes the first free wayland-N from 1 upwards. With no --display the
 * sensor probes every wayland-* socket in XDG_RUNTIME_DIR, newest number first,
 * and keeps the first one that advertises zwp_input_method_manager_v2.
 *
 * Diagnostics: --self-test exercises the record writer with no compositor, and
 * --list-globals prints every global the compositor announces (`<name>
 * v<version>` per line, then `total=<n>`), binds nothing and writes no state
 * file, so it says whether an enumeration is complete on that display.
 * --identify logs what the protocol reveals about the text input behind each
 * activate; it cannot name the client (see im_done).
 *
 * Build: rootfs/build-text-focus.sh. Self-test: omdroid-text-focus --self-test.
 *
 * SPDX-License-Identifier: MIT
 */

#define _GNU_SOURCE

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <signal.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#include <wayland-client.h>

#include "input-method-unstable-v2-client-protocol.h"

#define RECORD_MAX 64

/*
 * How long discovery keeps looking for a compositor that offers the protocol
 * before giving up: start.sh starts the sensor before cage, and Hyprland comes
 * up a few seconds after cage, so the first seconds legitimately have nothing
 * to attach to (or only cage, which does not offer the protocol).
 */
#define DISCOVERY_SECONDS 60
#define DISCOVERY_LOG_EVERY 5

/* Exit codes, see the header comment. */
enum {
    EXIT_OK = 0,
    EXIT_USAGE = 1,
    EXIT_NO_DISPLAY = 2,
    EXIT_NO_PROTOCOL = 3,
    EXIT_LOST = 4,
    EXIT_UNAVAILABLE = 5,
    EXIT_NO_COMPOSITOR = 6,
};

static volatile sig_atomic_t g_stop = 0;

static void on_stop_signal(int signo)
{
    (void)signo;
    g_stop = 1;
}

static void log_line(const char *fmt, ...) __attribute__((format(printf, 1, 2)));

static void log_line(const char *fmt, ...)
{
    va_list ap;

    fputs("omdroid-text-focus: ", stderr);
    va_start(ap, fmt);
    vfprintf(stderr, fmt, ap);
    va_end(ap);
    fputc('\n', stderr);
}

/*
 * Write one record, atomically and idempotently: the file is only replaced when
 * its content differs from what is already there, and the replacement goes
 * through a temporary file plus rename, so a reader never sees a partial line.
 *
 * Returns 1 when the file changed, 0 when it already held this content, and -1
 * on error (errno set).
 */
static int record_write(const char *path, const char *content)
{
    char current[RECORD_MAX];
    size_t want = strlen(content);
    ssize_t have = -1;
    char tmp[PATH_MAX];
    size_t done = 0;
    int fd, rfd;

    rfd = open(path, O_RDONLY | O_CLOEXEC);
    if (rfd >= 0) {
        have = read(rfd, current, sizeof current);
        close(rfd);
    }

    if (have >= 0 && (size_t)have == want && memcmp(current, content, want) == 0)
        return 0;

    if (snprintf(tmp, sizeof tmp, "%s.tmp.%ld", path, (long)getpid()) >= (int)sizeof tmp) {
        errno = ENAMETOOLONG;
        return -1;
    }

    fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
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
        done += (size_t)written;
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

struct sensor {
    struct wl_display *display;
    struct wl_registry *registry;
    struct wl_seat *seat;
    struct zwp_input_method_manager_v2 *manager;
    struct zwp_input_method_v2 *im;
    const char *path;
    const char *display_name;
    uint32_t hint;
    uint32_t purpose;
    uint32_t cause;
    size_t surrounding_len;
    uint32_t surrounding_cursor;
    uint32_t surrounding_anchor;
    bool have_surrounding;
    uint32_t done_count;
    bool active;
    bool unavailable;
    bool verbose;
    bool identify;
    bool identified;
};

static void im_activate(void *data, struct zwp_input_method_v2 *im)
{
    struct sensor *s = data;

    (void)im;
    s->active = true;
    /* activate resets the double-buffered state of the object. */
    s->hint = 0;
    s->purpose = 0;
    s->cause = 0;
    s->have_surrounding = false;
    s->surrounding_len = 0;
    s->surrounding_cursor = 0;
    s->surrounding_anchor = 0;
    s->done_count = 0;
    log_line("activate");
}

static void im_deactivate(void *data, struct zwp_input_method_v2 *im)
{
    struct sensor *s = data;

    (void)im;
    s->active = false;
    s->hint = 0;
    s->purpose = 0;
    if (record_write(s->path, "0\n") < 0)
        log_line("cannot write %s: %s", s->path, strerror(errno));
    log_line("deactivate");
}

static void im_surrounding_text(void *data, struct zwp_input_method_v2 *im, const char *text,
                                uint32_t cursor, uint32_t anchor)
{
    struct sensor *s = data;

    (void)im;
    s->have_surrounding = true;
    s->surrounding_len = strlen(text);
    s->surrounding_cursor = cursor;
    s->surrounding_anchor = anchor;
    if (s->verbose)
        log_line("surrounding_text bytes=%zu cursor=%u anchor=%u", strlen(text), cursor, anchor);
}

static void im_text_change_cause(void *data, struct zwp_input_method_v2 *im, uint32_t cause)
{
    struct sensor *s = data;

    (void)im;
    s->cause = cause;
    if (s->verbose)
        log_line("text_change_cause %u", cause);
}

static void im_content_type(void *data, struct zwp_input_method_v2 *im, uint32_t hint,
                            uint32_t purpose)
{
    struct sensor *s = data;

    (void)im;
    s->hint = hint;
    s->purpose = purpose;
    if (s->verbose)
        log_line("content_type hint=0x%x purpose=%u", hint, purpose);
}

static const char *purpose_name(uint32_t purpose)
{
    switch (purpose) {
    case 0: return "normal";
    case 1: return "alpha";
    case 2: return "digits";
    case 3: return "number";
    case 4: return "phone";
    case 5: return "url";
    case 6: return "email";
    case 7: return "name";
    case 8: return "password";
    case 9: return "pin";
    case 10: return "date";
    case 11: return "time";
    case 12: return "datetime";
    case 13: return "terminal";
    default: return "unknown";
    }
}

static const char *cause_name(uint32_t cause)
{
    switch (cause) {
    case 0: return "input_method";
    case 1: return "other";
    default: return "unknown";
    }
}

static void hint_names(uint32_t hint, char *buf, size_t len)
{
    static const struct {
        uint32_t bit;
        const char *name;
    } FLAGS[] = {
        {0x1, "completion"},      {0x2, "spellcheck"},   {0x4, "auto_capitalization"},
        {0x8, "lowercase"},       {0x10, "uppercase"},   {0x20, "titlecase"},
        {0x40, "hidden_text"},    {0x80, "sensitive_data"}, {0x100, "latin"},
        {0x200, "multiline"},
    };
    size_t used = 0, i;

    buf[0] = '\0';
    for (i = 0; i < sizeof FLAGS / sizeof FLAGS[0]; i++) {
        int written;

        if (!(hint & FLAGS[i].bit))
            continue;
        written = snprintf(buf + used, len - used, "%s%s", used ? "," : "", FLAGS[i].name);
        if (written < 0 || (size_t)written >= len - used)
            break;
        used += (size_t)written;
    }
    if (!used)
        snprintf(buf, len, "none");
}

/*
 * --identify: what the protocol says about the text input behind an activate.
 * It is exactly the double-buffered state - content type, surrounding text
 * length, change cause - and nothing else: input-method-unstable-v2 has no
 * event that names the client, its surface or the seat's focus, so a shell-held
 * input (a layer surface in the Omarchy shell) and an application field are
 * indistinguishable here. The content of the surrounding text is not logged:
 * it is the user's text, and the length is the part that helps.
 */
static void identify_log(struct sensor *s)
{
    char hints[192];
    char surrounding[48];

    hint_names(s->hint, hints, sizeof hints);
    if (s->have_surrounding)
        snprintf(surrounding, sizeof surrounding, "%zu bytes", s->surrounding_len);
    else
        snprintf(surrounding, sizeof surrounding, "not-sent");

    log_line("identify: hint=0x%x (%s) purpose=%u (%s) surrounding=%s cause=%u (%s)", s->hint,
             hints, s->purpose, purpose_name(s->purpose), surrounding, s->cause,
             cause_name(s->cause));

    if (!s->identified) {
        s->identified = true;
        log_line("identify: client=unknown, and this protocol cannot say more: "
                 "input-method-unstable-v2 carries no client id, surface or seat focus, so a text "
                 "input held by the shell and one held by an application look identical here");
    }
}

static void im_done(void *data, struct zwp_input_method_v2 *im)
{
    struct sensor *s = data;
    char record[RECORD_MAX];

    s->done_count++;

    if (s->active) {
        snprintf(record, sizeof record, "1 %u %u\n", s->hint, s->purpose);
        if (record_write(s->path, record) < 0)
            log_line("cannot write %s: %s", s->path, strerror(errno));
        else if (s->verbose)
            log_line("record %s", record);
        if (s->identify)
            identify_log(s);
    }

    /*
     * The protocol expects a commit after done. This one carries no preedit, no
     * commit string and no delete, so the connected text input changes nothing
     * (docs/omarchy/ime-text-focus.md). The serial is the number of done events
     * seen on this object, as input-method-unstable-v2 defines it.
     */
    zwp_input_method_v2_commit(im, s->done_count);
}

static void im_unavailable(void *data, struct zwp_input_method_v2 *im)
{
    struct sensor *s = data;

    (void)im;
    s->unavailable = true;
    log_line("unavailable: another input method already holds this seat");
}

static const struct zwp_input_method_v2_listener im_listener = {
    .activate = im_activate,
    .deactivate = im_deactivate,
    .surrounding_text = im_surrounding_text,
    .text_change_cause = im_text_change_cause,
    .content_type = im_content_type,
    .done = im_done,
    .unavailable = im_unavailable,
};

static void registry_global(void *data, struct wl_registry *registry, uint32_t name,
                            const char *interface, uint32_t version)
{
    struct sensor *s = data;

    if (strcmp(interface, wl_seat_interface.name) == 0) {
        if (!s->seat)
            s->seat = wl_registry_bind(registry, name, &wl_seat_interface, 1);
    } else if (strcmp(interface, zwp_input_method_manager_v2_interface.name) == 0) {
        if (!s->manager)
            s->manager =
                wl_registry_bind(registry, name, &zwp_input_method_manager_v2_interface, 1);
    } else if (s->verbose) {
        log_line("global %s v%u", interface, version);
    }
}

static void registry_global_remove(void *data, struct wl_registry *registry, uint32_t name)
{
    (void)data;
    (void)registry;
    (void)name;
}

static const struct wl_registry_listener registry_listener = {
    .global = registry_global,
    .global_remove = registry_global_remove,
};

/* ------------------------------------------------------------- discovery */

/*
 * WAYLAND_DISPLAY is a fiction in this session: start.sh exports
 * wayland-omarchy and no socket by that name exists, while cage owns wayland-0
 * and Hyprland takes the first free wayland-N from 1 upwards. So the compositor
 * is found by asking: probe every wayland-* socket in XDG_RUNTIME_DIR, keep the
 * first (highest number, newest first) that advertises the input-method
 * protocol. A stale socket file, a compositor without the protocol and a
 * non-Wayland socket all lose the probe.
 */
struct probe {
    int found;
};

static void probe_global(void *data, struct wl_registry *registry, uint32_t name,
                         const char *interface, uint32_t version)
{
    struct probe *probe = data;

    (void)registry;
    (void)name;
    (void)version;
    if (strcmp(interface, zwp_input_method_manager_v2_interface.name) == 0)
        probe->found = 1;
}

static void probe_global_remove(void *data, struct wl_registry *registry, uint32_t name)
{
    (void)data;
    (void)registry;
    (void)name;
}

static const struct wl_registry_listener probe_listener = {
    .global = probe_global,
    .global_remove = probe_global_remove,
};

/* 1: offers the input-method protocol, 0: does not, -1: cannot connect. */
static int probe_display(const char *name)
{
    struct probe probe = {0};
    struct wl_display *display = wl_display_connect(name);
    struct wl_registry *registry;

    if (!display)
        return -1;
    registry = wl_display_get_registry(display);
    wl_registry_add_listener(registry, &probe_listener, &probe);
    if (wl_display_roundtrip(display) < 0) {
        wl_display_disconnect(display);
        return -1;
    }
    wl_registry_destroy(registry);
    wl_display_disconnect(display);
    return probe.found;
}

struct candidate {
    int number;
    char name[32];
};

static int compare_candidates(const void *a, const void *b)
{
    const struct candidate *ca = a;
    const struct candidate *cb = b;

    return cb->number - ca->number;
}

static void add_seen(char *seen, size_t len, const char *name)
{
    size_t used = strlen(seen);

    if (used == 0)
        snprintf(seen, len, "%s", name);
    else if (used + 2 < len)
        snprintf(seen + used, len - used, " %s", name);
}

/*
 * One pass over XDG_RUNTIME_DIR. 1: out holds a display that offers the
 * protocol; 0: there are sockets but none offers it; -1: no socket at all.
 */
static int scan_once(char *out, size_t outlen, char *seen, size_t seenlen, bool verbose)
{
    const char *runtime = getenv("XDG_RUNTIME_DIR");
    struct candidate candidates[32];
    size_t count = 0, i;
    struct dirent *entry;
    DIR *dir;

    out[0] = '\0';
    seen[0] = '\0';
    if (!runtime || !*runtime)
        return -1;

    dir = opendir(runtime);
    if (!dir)
        return -1;

    while ((entry = readdir(dir)) != NULL) {
        char path[PATH_MAX];
        char *end = NULL;
        struct stat st;
        long number;

        if (count == sizeof candidates / sizeof candidates[0])
            break;
        if (strncmp(entry->d_name, "wayland-", 8) != 0)
            continue;
        number = strtol(entry->d_name + 8, &end, 10);
        if (!end || end == entry->d_name + 8 || *end != '\0' || number < 0 || number > 999)
            continue;
        if (strlen(entry->d_name) >= sizeof candidates[count].name)
            continue;
        if (snprintf(path, sizeof path, "%s/%s", runtime, entry->d_name) >= (int)sizeof path)
            continue;
        if (stat(path, &st) != 0 || !S_ISSOCK(st.st_mode))
            continue;

        candidates[count].number = (int)number;
        memcpy(candidates[count].name, entry->d_name, strlen(entry->d_name) + 1);
        count++;
    }
    closedir(dir);

    if (count == 0)
        return -1;

    qsort(candidates, count, sizeof candidates[0], compare_candidates);

    for (i = 0; i < count; i++) {
        int found = probe_display(candidates[i].name);

        add_seen(seen, seenlen, candidates[i].name);
        if (verbose)
            log_line("probe %s: %s", candidates[i].name,
                     found == 1 ? "offers zwp_input_method_manager_v2"
                                : found == 0 ? "no input-method protocol" : "not reachable");
        if (found == 1) {
            size_t name_len = strlen(candidates[i].name);

            if (name_len >= outlen)
                continue;
            memcpy(out, candidates[i].name, name_len + 1);
            return 1;
        }
    }
    return 0;
}

static int discover_display(char *out, size_t outlen, char *seen, size_t seenlen, int seconds,
                            bool verbose)
{
    time_t deadline = time(NULL) + seconds;
    time_t next_log = 0;
    int status;

    for (;;) {
        if (g_stop)
            return -2; /* asked to stop while looking: not a failure */

        status = scan_once(out, outlen, seen, seenlen, verbose);
        if (status == 1)
            return status;

        if (time(NULL) >= next_log) {
            if (status < 0)
                log_line("no wayland-* socket in %s yet; waiting up to %d s",
                         getenv("XDG_RUNTIME_DIR") ? getenv("XDG_RUNTIME_DIR")
                                                  : "(no XDG_RUNTIME_DIR)",
                         seconds);
            else
                log_line("no compositor offering %s among: %s; waiting up to %d s",
                         zwp_input_method_manager_v2_interface.name, seen, seconds);
            next_log = time(NULL) + DISCOVERY_LOG_EVERY;
        }
        if (time(NULL) >= deadline)
            return status;
        sleep(1);
    }
}

/* One connection: connect, bind, watch until the display is gone. */
static int run_once(struct sensor *s)
{
    int rc;

    s->display = wl_display_connect(s->display_name);
    if (!s->display) {
        log_line("cannot connect to Wayland display %s",
                 s->display_name ? s->display_name : "(default)");
        return EXIT_NO_DISPLAY;
    }

    s->registry = wl_display_get_registry(s->display);
    wl_registry_add_listener(s->registry, &registry_listener, s);

    if (wl_display_roundtrip(s->display) < 0) {
        log_line("registry roundtrip failed");
        wl_display_disconnect(s->display);
        return EXIT_LOST;
    }

    if (!s->manager) {
        log_line("compositor does not offer zwp_input_method_manager_v2");
        wl_display_disconnect(s->display);
        return EXIT_NO_PROTOCOL;
    }
    if (!s->seat) {
        log_line("compositor has no wl_seat");
        wl_display_disconnect(s->display);
        return EXIT_NO_PROTOCOL;
    }

    s->im = zwp_input_method_manager_v2_get_input_method(s->manager, s->seat);
    zwp_input_method_v2_add_listener(s->im, &im_listener, s);

    /* Nothing has text focus yet; a host that reads the file before the first
     * text field must see 0 rather than a missing file. */
    if (record_write(s->path, "0\n") < 0)
        log_line("cannot write %s: %s", s->path, strerror(errno));

    log_line("watching %s", s->path);

    while (!g_stop) {
        if (wl_display_dispatch(s->display) < 0) {
            if (errno == EINTR)
                break;
            rc = EXIT_LOST;
            log_line("display connection lost: %s", strerror(errno));
            goto out;
        }
        if (s->unavailable) {
            rc = EXIT_UNAVAILABLE;
            goto out;
        }
    }
    rc = EXIT_OK;

out:
    /* A sensor that stops knows nothing about focus any more. */
    if (record_write(s->path, "0\n") < 0)
        log_line("cannot write %s: %s", s->path, strerror(errno));
    if (s->im)
        zwp_input_method_v2_destroy(s->im);
    if (s->manager)
        zwp_input_method_manager_v2_destroy(s->manager);
    if (s->seat)
        wl_seat_destroy(s->seat);
    wl_registry_destroy(s->registry);
    wl_display_disconnect(s->display);
    s->im = NULL;
    s->manager = NULL;
    s->seat = NULL;
    s->registry = NULL;
    s->display = NULL;
    return rc;
}

struct global_list {
    int count;
};

static void list_global(void *data, struct wl_registry *registry, uint32_t name,
                        const char *interface, uint32_t version)
{
    struct global_list *list = data;

    (void)registry;
    (void)name;
    printf("%s v%u\n", interface, version);
    list->count++;
}

static void list_global_remove(void *data, struct wl_registry *registry, uint32_t name)
{
    (void)data;
    (void)registry;
    (void)name;
}

static const struct wl_registry_listener list_listener = {
    .global = list_global,
    .global_remove = list_global_remove,
};

/*
 * Diagnostic: print every global the compositor announces, bind nothing, write
 * no state file. Two roundtrips: the first delivers the globals, the second
 * confirms the announcement is over, so total= is the whole list for that
 * display (a compositor offers no input-method global on the wrong socket,
 * which is what makes this the probe for a mismatched WAYLAND_DISPLAY).
 */
static int list_globals(const char *display_name)
{
    struct global_list list = {0};
    struct wl_display *display = wl_display_connect(display_name);
    struct wl_registry *registry;

    if (!display) {
        log_line("cannot connect to Wayland display %s",
                 display_name ? display_name : "(default)");
        return EXIT_NO_DISPLAY;
    }
    log_line("listing globals on display %s", display_name ? display_name : "(default)");

    registry = wl_display_get_registry(display);
    wl_registry_add_listener(registry, &list_listener, &list);
    if (wl_display_roundtrip(display) < 0 || wl_display_roundtrip(display) < 0) {
        log_line("registry roundtrip failed");
        wl_display_disconnect(display);
        return EXIT_LOST;
    }

    printf("total=%d\n", list.count);
    fflush(stdout);

    wl_registry_destroy(registry);
    wl_display_disconnect(display);
    return EXIT_OK;
}

/*
 * Self-test: exercises the record writer with no compositor at all, which is
 * what the build gate runs (rootfs/build-text-focus.sh).
 */
static int self_test(void)
{
    const char *tmpdir = getenv("TMPDIR");
    char dir[PATH_MAX];
    char path[PATH_MAX];
    char content[RECORD_MAX];
    struct stat before, after;
    int failures = 0;

    if (!tmpdir || !*tmpdir)
        tmpdir = "/tmp";
    if (snprintf(dir, sizeof dir, "%s/omdroid-text-focus-selftest.XXXXXX", tmpdir) >=
        (int)sizeof dir) {
        log_line("self-test: temp path too long");
        return 1;
    }
    if (!mkdtemp(dir)) {
        log_line("self-test: mkdtemp: %s", strerror(errno));
        return 1;
    }
    if (snprintf(path, sizeof path, "%s/omdroid-text-focus", dir) >= (int)sizeof path) {
        log_line("self-test: record path too long");
        rmdir(dir);
        return 1;
    }

    if (record_write(path, "1 4 0\n") != 1) {
        log_line("self-test: first write did not create the record");
        failures++;
    }
    if (record_write(path, "1 4 0\n") != 0) {
        log_line("self-test: identical content was rewritten");
        failures++;
    }

    memset(&before, 0, sizeof before);
    if (stat(path, &before) != 0) {
        log_line("self-test: stat after write: %s", strerror(errno));
        failures++;
    }
    if (record_write(path, "1 4 0\n") != 0) {
        log_line("self-test: identical content was rewritten (second repeat)");
        failures++;
    }
    memset(&after, 0, sizeof after);
    if (stat(path, &after) != 0) {
        log_line("self-test: stat after repeat: %s", strerror(errno));
        failures++;
    } else if (before.st_ino != after.st_ino || before.st_mtim.tv_sec != after.st_mtim.tv_sec ||
               before.st_mtim.tv_nsec != after.st_mtim.tv_nsec) {
        log_line("self-test: a repeat replaced the file");
        failures++;
    }

    memset(content, 0, sizeof content);
    {
        int fd = open(path, O_RDONLY | O_CLOEXEC);
        ssize_t n = fd >= 0 ? read(fd, content, sizeof content - 1) : -1;

        if (fd >= 0)
            close(fd);
        if (n != 6 || memcmp(content, "1 4 0\n", 6) != 0) {
            log_line("self-test: record content is not \"1 4 0\"");
            failures++;
        }
    }

    if (record_write(path, "0\n") != 1) {
        log_line("self-test: deactivate record was not written");
        failures++;
    }
    memset(&after, 0, sizeof after);
    if (stat(path, &after) != 0) {
        log_line("self-test: stat after deactivate: %s", strerror(errno));
        failures++;
    } else if (after.st_ino == before.st_ino) {
        log_line("self-test: the record was edited in place, not renamed");
        failures++;
    }
    if (record_write(path, "0\n") != 0) {
        log_line("self-test: identical deactivate record was rewritten");
        failures++;
    }

    memset(content, 0, sizeof content);
    {
        int fd = open(path, O_RDONLY | O_CLOEXEC);
        ssize_t n = fd >= 0 ? read(fd, content, sizeof content - 1) : -1;

        if (fd >= 0)
            close(fd);
        if (n != 2 || memcmp(content, "0\n", 2) != 0) {
            log_line("self-test: deactivate record content is not \"0\"");
            failures++;
        }
    }

    /* No temporary file may be left behind. */
    {
        char tmppath[PATH_MAX];
        int found = 0;

        if (snprintf(tmppath, sizeof tmppath, "%s.tmp.%ld", path, (long)getpid()) <
            (int)sizeof tmppath)
            found = access(tmppath, F_OK) == 0;
        if (found) {
            log_line("self-test: a temporary file was left behind");
            failures++;
        }
    }

    unlink(path);
    rmdir(dir);

    if (failures) {
        log_line("self-test: FAIL (%d)", failures);
        return 1;
    }
    printf("self-test: PASS (record writer: create, idempotent repeat, atomic replace, "
           "deactivate, no temp file left)\n");
    return 0;
}

static void usage(const char *argv0)
{
    fprintf(stderr,
            "usage: %s [--self-test] [--list-globals] [--path FILE] [--display NAME]\n"
            "          [--identify] [--verbose]\n"
            "\n"
            "  --self-test       exercise the record writer, no compositor needed\n"
            "  --list-globals    print every global the compositor announces, then total=<n>;\n"
            "                    binds nothing and writes no state file -- uses --display or\n"
            "                    $WAYLAND_DISPLAY (the sensor itself discovers the compositor)\n"
            "  --identify        log what the protocol reveals about the text input behind each\n"
            "                    activate; it cannot name the client\n"
            "  --path FILE       state file (default $XDG_RUNTIME_DIR/omdroid-text-focus)\n"
            "  --display NAME    use this Wayland display instead of discovering one\n"
            "  --verbose         log every input-method event and every discovery probe\n",
            argv0);
}

int main(int argc, char **argv)
{
    static char default_path[PATH_MAX];
    static char discovered[64];
    struct sensor sensor;
    const char *path = NULL;
    const char *display_name = NULL;
    const char *env_display = getenv("WAYLAND_DISPLAY");
    char seen[256];
    bool self = false;
    bool list = false;
    struct sigaction sa;
    int i, rc;

    memset(&sensor, 0, sizeof sensor);

    for (i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--self-test") == 0) {
            self = true;
        } else if (strcmp(argv[i], "--list-globals") == 0) {
            list = true;
        } else if (strcmp(argv[i], "--identify") == 0) {
            sensor.identify = true;
        } else if (strcmp(argv[i], "--verbose") == 0 || strcmp(argv[i], "-v") == 0) {
            sensor.verbose = true;
        } else if (strcmp(argv[i], "--path") == 0 && i + 1 < argc) {
            path = argv[++i];
        } else if (strcmp(argv[i], "--display") == 0 && i + 1 < argc) {
            display_name = argv[++i];
        } else if (strcmp(argv[i], "--help") == 0 || strcmp(argv[i], "-h") == 0) {
            usage(argv[0]);
            return EXIT_OK;
        } else {
            log_line("unknown argument: %s", argv[i]);
            usage(argv[0]);
            return EXIT_USAGE;
        }
    }

    if (list)
        return list_globals(display_name ? display_name : env_display);
    if (self)
        return self_test();

    if (!path) {
        const char *runtime = getenv("XDG_RUNTIME_DIR");

        if (!runtime || !*runtime) {
            log_line("XDG_RUNTIME_DIR is not set and --path was not given");
            return EXIT_USAGE;
        }
        if (snprintf(default_path, sizeof default_path, "%s/omdroid-text-focus", runtime) >=
            (int)sizeof default_path) {
            log_line("XDG_RUNTIME_DIR is too long");
            return EXIT_USAGE;
        }
        path = default_path;
    }

    /* Signals first: discovery can wait up to DISCOVERY_SECONDS, and a session
     * shutdown must end it at once rather than leaving it to the deadline. */
    memset(&sa, 0, sizeof sa);
    sa.sa_handler = on_stop_signal;
    sigemptyset(&sa.sa_mask);
    sigaction(SIGINT, &sa, NULL);
    sigaction(SIGTERM, &sa, NULL);
    signal(SIGPIPE, SIG_IGN);

    /*
     * Find the compositor: WAYLAND_DISPLAY is not consulted, because in this
     * session it names a socket that does not exist (see the discovery block).
     */
    if (!display_name) {
        int found = discover_display(discovered, sizeof discovered, seen, sizeof seen,
                                     DISCOVERY_SECONDS, sensor.verbose);

        if (found != 1) {
            if (found == -2)
                return EXIT_OK;
            if (seen[0])
                log_line("no compositor offering %s among: %s",
                         zwp_input_method_manager_v2_interface.name, seen);
            else
                log_line("no compositor offering %s: no wayland-* socket in %s",
                         zwp_input_method_manager_v2_interface.name,
                         getenv("XDG_RUNTIME_DIR") ? getenv("XDG_RUNTIME_DIR")
                                                   : "(no XDG_RUNTIME_DIR)");
            return EXIT_NO_COMPOSITOR;
        }
        display_name = discovered;
        log_line("using display %s (offers %s)", display_name,
                 zwp_input_method_manager_v2_interface.name);
    } else {
        log_line("using display %s (given)", display_name);
    }

    sensor.path = path;
    sensor.display_name = display_name;

    /*
     * Keep one process across a compositor restart: a lost display is retried in
     * place. Every other outcome is final for this process; the supervisor in the
     * guest restarts it (omdroid-text-focus-run.sh waits for the socket first, so
     * a missing display here is a short race, not the normal startup path).
     */
    for (;;) {
        rc = run_once(&sensor);
        if (rc != EXIT_LOST)
            return rc;

        log_line("reconnecting in 1 s");
        for (i = 0; i < 10 && !g_stop; i++)
            usleep(100 * 1000);
        if (g_stop)
            return EXIT_OK;
    }
}
