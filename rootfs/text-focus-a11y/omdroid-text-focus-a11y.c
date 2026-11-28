/*
 * omdroid-text-focus-a11y - OS-wide text-focus watcher for Omdroid.
 *
 * The Wayland sensor (omdroid-text-focus) only sees clients that speak
 * zwp_text_input_v3, so XWayland applications and anything else that ignores
 * the Wayland text-input protocol are invisible to it. On Linux the toolkit
 * level answer is the accessibility bus: GTK3/GTK4, Qt5/6, Chromium, Firefox,
 * Electron and LibreOffice all publish "this accessible object took focus" as
 * org.a11y.atspi.Event.Object StateChanged with the focused detail on D-Bus,
 * and that path never touches the compositor.
 *
 * This program subscribes to that event, filters it to editable text objects,
 * and writes a SECOND record file next to the sensor's, in the same format:
 *
 *   "1 <content_hint> <content_purpose>\n"   a text object has keyboard focus
 *   "0\n"                                   nothing does
 *
 * The host reads both files and treats text focus as active when either says
 * so (app/src/main/kotlin/com/phoshdroid/app/ime/TextFocusState.kt), so this
 * file is a separate path with an unchanged shape:
 *
 *   $XDG_RUNTIME_DIR/omdroid-text-focus-a11y
 *
 * The hint/purpose pair is derived from the accessible role, because AT-SPI
 * carries no content-type bitfield:
 *
 *   entry, text, document text   -> "1 0 0"     (normal)
 *   terminal                     -> "1 0 13"    (purpose terminal)
 *   password text                -> "1 192 8"   (hidden_text|sensitive_data, password)
 *
 * Only objects that are both a text role and ATSPI_STATE_EDITABLE count, so a
 * read-only entry or a label that happens to take focus never raises the
 * keyboard. Focus moving from one field to the next bounces through a defocus
 * event, so the "0" write is deferred by DEFOCUS_SETTLE_MS and cancelled by a
 * new focus inside that window: the record never flashes 0 between two fields.
 *
 * The writer is the sensor's, unchanged in behaviour: a temporary file plus
 * rename, and identical content is never rewritten, so a reader sees one event
 * per real change. "0" is written on start and on exit, and one instance per
 * session is enforced with a non-blocking flock on
 * $XDG_RUNTIME_DIR/omdroid-text-focus-a11y.lock.
 *
 * The bus: the session bus is dynamic in this guest (start.sh runs the session
 * under dbus-run-session, and its address is not a well-known socket), so the
 * accessibility bus is found the way every toolkit finds it: org.a11y.Bus on
 * the session bus returns its address, D-Bus-activating at-spi-bus-launcher if
 * it is not running. start.sh makes that service activatable (the session bus
 * config curates its service directory) and starts the launcher with
 * --a11y=1, and this program logs the address it resolved.
 *
 * Exit codes, all logged to stderr (start.sh sends the session log to
 * /tmp/omarchy-session.log); omdroid-text-focus-a11y-run.sh acts on them:
 *
 *   0  asked to stop (SIGTERM/SIGINT)
 *   1  usage error, self-test failure, or XDG_RUNTIME_DIR unset
 *   2  no accessibility bus: no session bus, or atspi_init failed
 *   3  the accessibility registry refused the event listener (fatal)
 *   4  the accessibility bus went away (at-spi-bus-launcher exited)
 *   7  another instance already holds this session's lock (fatal)
 *
 * Build: rootfs/build-text-focus-a11y.sh. Self-test:
 * omdroid-text-focus-a11y --self-test (record writer and role mapping, no bus).
 *
 * SPDX-License-Identifier: MIT
 */

#define _GNU_SOURCE

#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <signal.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#include <atspi/atspi.h>
#include <gio/gio.h>
#include <glib-unix.h>
#include <glib.h>

#define RECORD_MAX 64

/* How long a "0" waits for the focus to land in the next field first. */
#define DEFOCUS_SETTLE_MS 200

/*
 * A toolkit can emit the focus event before its accessible object is exported
 * on the bus (GTK4 does exactly that on a window's first focus), and then
 * AtspiAccessibleGetRole answers "Object does not exist at path ...". The event
 * is real, so the role lookup is retried a few times before the event is
 * dropped, which costs a few hundred milliseconds and keeps the first focus of
 * a freshly mapped window.
 */
#define ROLE_RETRY_MS 200
#define ROLE_RETRIES 4

/* Exit codes, see the header comment. */
enum {
    EXIT_OK = 0,
    EXIT_USAGE = 1,
    EXIT_NO_BUS = 2,
    EXIT_NO_REGISTRY = 3,
    EXIT_BUS_GONE = 4,
    EXIT_LOCKED = 7,
};

static void log_line(const char *fmt, ...) __attribute__((format(printf, 1, 2)));

/*
 * Every line carries the wall clock it was written at: the host's device pass
 * pairs these with the application's own timestamps to measure the latency from
 * "the field took focus" to "the record was replaced".
 */
static void log_line(const char *fmt, ...)
{
    va_list ap;
    struct timespec now;

    clock_gettime(CLOCK_REALTIME, &now);
    fprintf(stderr, "omdroid-text-focus-a11y: %ld.%06ld ", (long)now.tv_sec,
            (long)(now.tv_nsec / 1000));
    va_start(ap, fmt);
    vfprintf(stderr, fmt, ap);
    va_end(ap);
    fputc('\n', stderr);
}

/*
 * Write one record, atomically and idempotently. The same function as the
 * Wayland sensor's, so both files behave identically for the host reader:
 * only a changed record replaces the file, and the replacement goes through a
 * temporary file plus rename, so a reader never sees a partial line.
 *
 * Returns 1 when the file changed, 0 when it already held this content, -1 on
 * error (errno set).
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

/*
 * The roles that count as a text field, and the record each one writes. The
 * values mirror what a zwp_text_input_v3 client sends for the same kind of
 * field (docs/omarchy/ime-text-focus.md), so the host sees one vocabulary.
 *
 * AT-SPI has no content-hint bitfield: the hint is 0 (nothing known) except
 * for a password field, where hidden_text|sensitive_data (0xc0) is the
 * protocol's own way to say "do not show what is typed".
 */
static const char *record_for_role(AtspiRole role)
{
    switch (role) {
    case ATSPI_ROLE_ENTRY:
    case ATSPI_ROLE_TEXT:
    case ATSPI_ROLE_DOCUMENT_TEXT:
        return "1 0 0\n";
    case ATSPI_ROLE_TERMINAL:
        return "1 0 13\n";
    case ATSPI_ROLE_PASSWORD_TEXT:
        return "1 192 8\n";
    default:
        return NULL;
    }
}

struct watcher {
    const char *path;
    GMainLoop *loop;
    guint defocus_source;
    bool record_active;
    bool verbose;
    int rc;
};

/*
 * The "0" a defocus asks for, written once the focus has had time to land in
 * the next field. A focus event inside the window cancels it (see on_focused),
 * which is what keeps tabbing from field to field from flashing the record.
 */
static gboolean write_zero_cb(gpointer data)
{
    struct watcher *w = data;

    w->defocus_source = 0;
    w->record_active = false;
    if (record_write(w->path, "0\n") < 0)
        log_line("cannot write %s: %s", w->path, strerror(errno));
    else if (w->verbose)
        log_line("record 0 (focus left the text object)");
    return G_SOURCE_REMOVE;
}

static void describe_object(struct watcher *w, AtspiAccessible *source, const char *label)
{
    GError *error = NULL;
    char *role_name = atspi_accessible_get_role_name(source, &error);
    char *name = atspi_accessible_get_name(source, NULL);

    if (error) {
        if (w->verbose)
            log_line("%s: role unavailable: %s", label, error->message);
        g_clear_error(&error);
    } else if (w->verbose) {
        log_line("%s: role=%s name=%s", label, role_name ? role_name : "(none)",
                 name ? name : "");
    }
    g_free(role_name);
    g_free(name);
}

/*
 * One org.a11y.atspi.Event.Object StateChanged with detail1 = focused.
 *
 * detail1 is 1 when the object took focus and 0 when it lost it. A focus event
 * only matters if the object is a text role AND editable; a defocus only
 * matters if a record is active and the object was one of those roles (or its
 * role cannot be read any more, which is what a window closing mid-focus looks
 * like).
 */
/*
 * A focus event whose role could not be read yet: retry it, holding a reference
 * to the accessible across the timeout. Toolkit event delivery and the export
 * of the object it names are not ordered, and the first focus of a newly mapped
 * GTK4 window arrives before its accessible exists on the bus.
 */
struct role_retry {
    struct watcher *w;
    AtspiAccessible *source;
    int attempt;
};

static void apply_focus(struct watcher *w, AtspiAccessible *source, int attempt);

static gboolean retry_role_cb(gpointer data)
{
    struct role_retry *retry = data;

    apply_focus(retry->w, retry->source, retry->attempt + 1);
    g_object_unref(retry->source);
    g_free(retry);
    return G_SOURCE_REMOVE;
}

/*
 * A text object took focus. Only a text role that is also ATSPI_STATE_EDITABLE
 * counts, so a read-only entry or a label that happens to take focus never
 * raises the keyboard.
 */
static void apply_focus(struct watcher *w, AtspiAccessible *source, int attempt)
{
    AtspiStateSet *states;
    AtspiRole role;
    GError *error = NULL;
    const char *record;
    bool editable;

    role = atspi_accessible_get_role(source, &error);
    if (error) {
        if (attempt < ROLE_RETRIES) {
            struct role_retry *retry = g_new0(struct role_retry, 1);

            if (w->verbose)
                log_line("focus event: role unavailable (%s); retry %d in %d ms",
                         error->message, attempt + 1, ROLE_RETRY_MS);
            g_clear_error(&error);
            retry->w = w;
            retry->source = g_object_ref(source);
            retry->attempt = attempt;
            g_timeout_add(ROLE_RETRY_MS, retry_role_cb, retry);
            return;
        }
        if (w->verbose)
            log_line("focus event: role still unavailable after %d retries: %s", attempt,
                     error->message);
        g_clear_error(&error);
        return;
    }

    record = record_for_role(role);
    if (!record) {
        if (w->verbose)
            describe_object(w, source, "focus");
        return;
    }

    states = atspi_accessible_get_state_set(source);
    editable = states && atspi_state_set_contains(states, ATSPI_STATE_EDITABLE);
    if (states)
        g_object_unref(states);
    if (!editable) {
        if (w->verbose)
            log_line("focus event: text role without STATE_EDITABLE ignored");
        return;
    }

    /* The focus arrived: drop a pending "0" for the field it came from. */
    if (w->defocus_source) {
        g_source_remove(w->defocus_source);
        w->defocus_source = 0;
    }
    {
        int changed = record_write(w->path, record);

        if (changed < 0)
            log_line("cannot write %s: %s", w->path, strerror(errno));
        else if (w->verbose) {
            describe_object(w, source, "focus");
            log_line("record %s", changed ? record : "(unchanged)");
        }
    }
    w->record_active = true;
}

/*
 * One org.a11y.atspi.Event.Object StateChanged with detail1 = focused.
 *
 * detail1 is 1 when the object took focus and 0 when it lost it. A defocus only
 * matters if a record is active and the object was a text field, and its "0" is
 * written after a short settle so focus moving between two fields does not pass
 * through 0.
 */
static void on_focused(AtspiEvent *event, void *user_data)
{
    struct watcher *w = user_data;
    AtspiRole role;
    GError *error = NULL;

    if (!event || !event->source)
        return;

    if (event->detail1) {
        apply_focus(w, event->source, 0);
        return;
    }

    role = atspi_accessible_get_role(event->source, &error);
    if (error) {
        if (w->verbose)
            log_line("defocus event: role unavailable: %s", error->message);
        g_clear_error(&error);
        return;
    }
    if (!record_for_role(role))
        return;
    if (!w->record_active || w->defocus_source)
        return;
    if (w->verbose)
        describe_object(w, event->source, "defocus");
    w->defocus_source = g_timeout_add(DEFOCUS_SETTLE_MS, write_zero_cb, w);
}

static void on_bus_vanished(GDBusConnection *connection, const gchar *name, gpointer user_data)
{
    struct watcher *w = user_data;

    (void)connection;
    log_line("%s went away; the accessibility bus is gone", name);
    w->rc = EXIT_BUS_GONE;
    g_main_loop_quit(w->loop);
}

static gboolean on_stop_signal(gpointer user_data)
{
    struct watcher *w = user_data;

    w->rc = EXIT_OK;
    g_main_loop_quit(w->loop);
    return G_SOURCE_CONTINUE;
}

/*
 * Ask the session bus where the accessibility bus is, and log it. This is the
 * same call libatspi makes internally (org.a11y.Bus GetAddress, which activates
 * at-spi-bus-launcher); the address is worth one line because the session bus
 * here is dynamic and the a11y bus inherits that property.
 */
static void log_bus_address(void)
{
    GError *error = NULL;
    GDBusConnection *session = g_bus_get_sync(G_BUS_TYPE_SESSION, NULL, &error);
    GVariant *reply;

    if (!session) {
        log_line("no session bus: %s", error ? error->message : "unknown error");
        g_clear_error(&error);
        return;
    }

    reply = g_dbus_connection_call_sync(
        session, "org.a11y.Bus", "/org/a11y/bus", "org.a11y.Bus", "GetAddress", NULL,
        G_VARIANT_TYPE("(s)"), G_DBUS_CALL_FLAGS_NONE, 5000, NULL, &error);
    if (!reply) {
        log_line("cannot resolve the accessibility bus address: %s",
                 error ? error->message : "unknown error");
        g_clear_error(&error);
    } else {
        const char *address = NULL;

        g_variant_get(reply, "(&s)", &address);
        log_line("accessibility bus %s", address ? address : "(empty)");
        g_variant_unref(reply);
    }
    g_object_unref(session);
}

/*
 * Self-test: the record writer (same cases as the sensor's) and the role
 * mapping. No bus, no display, no accessibility tree; this is the build gate.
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
    if (snprintf(dir, sizeof dir, "%s/omdroid-text-focus-a11y-selftest.XXXXXX", tmpdir) >=
        (int)sizeof dir) {
        log_line("self-test: temp path too long");
        return 1;
    }
    if (!mkdtemp(dir)) {
        log_line("self-test: mkdtemp: %s", strerror(errno));
        return 1;
    }
    if (snprintf(path, sizeof path, "%s/omdroid-text-focus-a11y", dir) >= (int)sizeof path) {
        log_line("self-test: record path too long");
        rmdir(dir);
        return 1;
    }

    if (record_write(path, "1 0 0\n") != 1) {
        log_line("self-test: first write did not create the record");
        failures++;
    }
    if (record_write(path, "1 0 0\n") != 0) {
        log_line("self-test: identical content was rewritten");
        failures++;
    }

    memset(&before, 0, sizeof before);
    if (stat(path, &before) != 0) {
        log_line("self-test: stat after write: %s", strerror(errno));
        failures++;
    }
    if (record_write(path, "1 0 0\n") != 0) {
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
        if (n != 6 || memcmp(content, "1 0 0\n", 6) != 0) {
            log_line("self-test: record content is not \"1 0 0\"");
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

    /* The role mapping: one row per role the watcher accepts, plus two it must
     * not. These are the records the host parser reads, so they are checked
     * byte for byte. */
    {
        static const struct {
            AtspiRole role;
            const char *expected;
        } ROLES[] = {
            {ATSPI_ROLE_ENTRY, "1 0 0\n"},
            {ATSPI_ROLE_TEXT, "1 0 0\n"},
            {ATSPI_ROLE_DOCUMENT_TEXT, "1 0 0\n"},
            {ATSPI_ROLE_TERMINAL, "1 0 13\n"},
            {ATSPI_ROLE_PASSWORD_TEXT, "1 192 8\n"},
            {ATSPI_ROLE_PUSH_BUTTON, NULL},
            {ATSPI_ROLE_FRAME, NULL},
        };
        size_t i;

        for (i = 0; i < sizeof ROLES / sizeof ROLES[0]; i++) {
            const char *got = record_for_role(ROLES[i].role);

            if (ROLES[i].expected == NULL) {
                if (got != NULL) {
                    log_line("self-test: role %d should not be a text field", (int)ROLES[i].role);
                    failures++;
                }
            } else if (got == NULL || strcmp(got, ROLES[i].expected) != 0) {
                log_line("self-test: role %d mapped to \"%s\", wanted \"%s\"", (int)ROLES[i].role,
                         got ? got : "(nothing)", ROLES[i].expected);
                failures++;
            }
        }
    }

    unlink(path);
    rmdir(dir);

    if (failures) {
        log_line("self-test: FAIL (%d)", failures);
        return 1;
    }
    printf("self-test: PASS (record writer: create, idempotent repeat, atomic replace, "
           "deactivate, no temp file left; role mapping: entry/text/document, terminal, "
           "password, refusals)\n");
    return 0;
}

static void usage(const char *argv0)
{
    fprintf(stderr,
            "usage: %s [--self-test] [--path FILE] [--verbose]\n"
            "\n"
            "  --self-test   exercise the record writer and the role mapping, no bus needed\n"
            "  --path FILE   state file (default $XDG_RUNTIME_DIR/omdroid-text-focus-a11y)\n"
            "  --verbose     log every focus event, its role and the record written\n",
            argv0);
}

int main(int argc, char **argv)
{
    static char default_path[PATH_MAX];
    static char lock_path[PATH_MAX];
    struct watcher watcher;
    AtspiEventListener *listener;
    guint signal_term, signal_int, bus_watch;
    const char *path = NULL;
    const char *runtime;
    GError *error = NULL;
    bool self = false;
    int lock_fd = -1;
    int i;

    memset(&watcher, 0, sizeof watcher);

    for (i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--self-test") == 0) {
            self = true;
        } else if (strcmp(argv[i], "--verbose") == 0 || strcmp(argv[i], "-v") == 0) {
            watcher.verbose = true;
        } else if (strcmp(argv[i], "--path") == 0 && i + 1 < argc) {
            path = argv[++i];
        } else if (strcmp(argv[i], "--help") == 0 || strcmp(argv[i], "-h") == 0) {
            usage(argv[0]);
            return EXIT_OK;
        } else {
            log_line("unknown argument: %s", argv[i]);
            usage(argv[0]);
            return EXIT_USAGE;
        }
    }

    if (self)
        return self_test();

    runtime = getenv("XDG_RUNTIME_DIR");
    if (!path) {
        if (!runtime || !*runtime) {
            log_line("XDG_RUNTIME_DIR is not set and --path was not given");
            return EXIT_USAGE;
        }
        if (snprintf(default_path, sizeof default_path, "%s/omdroid-text-focus-a11y", runtime) >=
            (int)sizeof default_path) {
            log_line("XDG_RUNTIME_DIR is too long");
            return EXIT_USAGE;
        }
        path = default_path;
    }
    watcher.path = path;

    /*
     * One instance per session: a second copy would double every record write
     * (harmless for the host, confusing for the log) and would hold a second
     * event listener. The lock is in XDG_RUNTIME_DIR, which the host wipes
     * before every session, so a stale file never blocks a start.
     */
    if (runtime && *runtime) {
        if (snprintf(lock_path, sizeof lock_path, "%s/omdroid-text-focus-a11y.lock", runtime) >=
            (int)sizeof lock_path) {
            log_line("XDG_RUNTIME_DIR is too long");
            return EXIT_USAGE;
        }
    } else if (snprintf(lock_path, sizeof lock_path, "%s.lock", path) >= (int)sizeof lock_path) {
        log_line("record path is too long");
        return EXIT_USAGE;
    }
    lock_fd = open(lock_path, O_RDWR | O_CREAT | O_CLOEXEC, 0644);
    if (lock_fd < 0) {
        log_line("cannot open %s: %s", lock_path, strerror(errno));
        return EXIT_LOCKED;
    }
    if (flock(lock_fd, LOCK_EX | LOCK_NB) != 0) {
        log_line("another instance holds %s: %s", lock_path,
                 errno == EWOULDBLOCK ? "already running" : strerror(errno));
        close(lock_fd);
        return EXIT_LOCKED;
    }

    /* Signals first: the bus connection can take a moment and a session stop
     * must end this at once. */
    signal(SIGPIPE, SIG_IGN);

    if (atspi_init() == 2) {
        log_line("cannot initialise AT-SPI: no session bus, or no accessibility bus");
        return EXIT_NO_BUS;
    }
    log_bus_address();

    listener = atspi_event_listener_new(on_focused, &watcher, NULL);
    if (!listener) {
        log_line("cannot create the AT-SPI event listener");
        return EXIT_USAGE;
    }
    if (!atspi_event_listener_register(listener, "object:state-changed:focused", &error)) {
        log_line("cannot register object:state-changed:focused: %s",
                 error ? error->message : "unknown error");
        g_clear_error(&error);
        return EXIT_NO_REGISTRY;
    }

    watcher.loop = g_main_loop_new(NULL, FALSE);

    /* The a11y bus is a private bus owned by at-spi-bus-launcher; if it exits,
     * this connection is dead and the supervisor has to start over. */
    bus_watch = g_bus_watch_name(G_BUS_TYPE_SESSION, "org.a11y.Bus",
                                 G_BUS_NAME_WATCHER_FLAGS_NONE, NULL, on_bus_vanished, &watcher,
                                 NULL);
    signal_term = g_unix_signal_add(SIGTERM, on_stop_signal, &watcher);
    signal_int = g_unix_signal_add(SIGINT, on_stop_signal, &watcher);

    /* Nothing has text focus yet; a host that reads the file before the first
     * text object must see 0 rather than a missing file. */
    if (record_write(watcher.path, "0\n") < 0)
        log_line("cannot write %s: %s", watcher.path, strerror(errno));
    log_line("watching object:state-changed:focused -> %s", watcher.path);

    g_main_loop_run(watcher.loop);

    /* A watcher that stops knows nothing about focus any more. */
    if (watcher.defocus_source)
        g_source_remove(watcher.defocus_source);
    if (record_write(watcher.path, "0\n") < 0)
        log_line("cannot write %s: %s", watcher.path, strerror(errno));

    g_source_remove(signal_term);
    g_source_remove(signal_int);
    g_bus_unwatch_name(bus_watch);
    atspi_event_listener_deregister(listener, "object:state-changed:focused", NULL);
    g_object_unref(listener);
    g_main_loop_unref(watcher.loop);
    close(lock_fd);
    return watcher.rc;
}
