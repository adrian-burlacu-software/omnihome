/* App-local TCP metadata for Android guests without /proc/net/tcp.
 * Each participating process can describe only its own active loopback
 * connections. No traffic, socket handles or externally supplied IDs. */
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <netinet/tcp.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <unistd.h>

static unsigned port(const struct sockaddr_storage *addr) {
    if (addr->ss_family == AF_INET) {
        const struct sockaddr_in *a = (const void *)addr;
        return a->sin_addr.s_addr == htonl(INADDR_LOOPBACK) ? ntohs(a->sin_port) : 0;
    }
    if (addr->ss_family == AF_INET6) {
        const struct sockaddr_in6 *a = (const void *)addr;
        if (IN6_IS_ADDR_V4MAPPED(&a->sin6_addr) &&
            !memcmp(a->sin6_addr.s6_addr + 12, "\x7f\x00\x00\x01", 4))
            return ntohs(a->sin6_port);
    }
    return 0;
}

static void describe(int out) {
    DIR *dir = opendir("/proc/self/fd");
    if (!dir)
        return;
    struct dirent *entry;
    while ((entry = readdir(dir))) {
        char *end;
        long n = strtol(entry->d_name, &end, 10);
        if (*end || n < 0 || n > INT_MAX)
            continue;
        struct sockaddr_storage hint;
        socklen_t size = sizeof(hint);
        if (getsockname((int)n, (void *)&hint, &size) || !port(&hint))
            continue;
        // Inspect a stable file description even if another thread closes the original.
        int fd = fcntl((int)n, F_DUPFD_CLOEXEC, 0);
        if (fd < 0)
            continue;
        struct sockaddr_storage local, peer;
        socklen_t a = sizeof(local), b = sizeof(peer);
        struct tcp_info tcp;
        socklen_t c = sizeof(tcp);
        if (getsockname(fd, (void *)&local, &a) == 0 && port(&local) &&
            getpeername(fd, (void *)&peer, &b) == 0 && port(&peer) &&
            getsockopt(fd, SOL_TCP, TCP_INFO, &tcp, &c) == 0 && tcp.tcpi_state == TCP_ESTABLISHED) {
            unsigned row[] = {port(&local), port(&peer)};
            if (send(out, row, sizeof(row), MSG_NOSIGNAL | MSG_DONTWAIT) != sizeof(row)) {
                close(fd);
                break;
            }
        }
        close(fd);
    }
    closedir(dir);
}

static _Atomic pid_t active;

static void *report(void *arg) {
    int server = (int)(intptr_t)arg;
    for (;;) {
        int client = accept4(server, NULL, NULL, SOCK_CLOEXEC);
        if (client < 0) {
            if (errno == EINTR)
                continue;
            break;
        }
        describe(client);
        close(client);
    }
    close(server);
    atomic_store(&active, 0);
    return NULL;
}

static int start_listener(const char *base, pid_t me) {
    struct stat st;
    if (*base != '/' || lstat(base, &st) || !S_ISDIR(st.st_mode) ||
        st.st_uid != geteuid() || (st.st_mode & 077))
        return -1;
    int server = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
    if (server < 0)
        return -1;
    // A previous exec of this PID may have left its socket in the launch directory.
    // Skip existing names. The launcher removes the entire directory at exit.
    struct sockaddr_un address = {.sun_family = AF_UNIX};
    for (unsigned i = 0; i < 32; i++) {
        int size = snprintf(address.sun_path, sizeof(address.sun_path), "%s/owner-%d-%u", base, me, i);
        if (size < 0 || (size_t)size >= sizeof(address.sun_path))
            break;
        if (bind(server, (void *)&address, sizeof(address)) != 0) {
            if (errno == EADDRINUSE)
                continue;
            break;
        }
        pthread_t thread;
        if (listen(server, 8) || pthread_create(&thread, NULL, report, (void *)(intptr_t)server))
            break;
        pthread_detach(thread);
        return 0;
    }
    close(server);
    return -1;
}

static void register_owner(const char *base) {
    pid_t me = getpid();
    pid_t prior = atomic_load(&active);
    if (prior == me || !atomic_compare_exchange_strong(&active, &prior, me))
        return;
    if (start_listener(base, me))
        atomic_store(&active, 0);
}

typedef int (*connect_fn)(int, const struct sockaddr *, socklen_t);
static connect_fn next_connect;
static pthread_once_t init_connect = PTHREAD_ONCE_INIT;
static void lookup_connect(void) {
    next_connect = (connect_fn)dlsym(RTLD_NEXT, "connect");
}
int connect(int fd, const struct sockaddr *addr, socklen_t length) {
    pthread_once(&init_connect, lookup_connect);
    if (!next_connect) {
        errno = ENOSYS;
        return -1;
    }
    int rc = next_connect(fd, addr, length);
    int saved = errno;
    if ((rc == 0 || saved == EINPROGRESS) && addr &&
        ((length >= sizeof(struct sockaddr_in) && addr->sa_family == AF_INET) ||
         (length >= sizeof(struct sockaddr_in6) && addr->sa_family == AF_INET6))) {
        const char *name = program_invocation_short_name;
        const char *base = getenv("OMDROID_STEAM_OWNERS");
        if (base && name && (!strcmp(name, "steam") || !strcmp(name, "steamwebhelper")) &&
            port((const void *)addr))
            register_owner(base);
    }
    errno = saved;
    return rc;
}
