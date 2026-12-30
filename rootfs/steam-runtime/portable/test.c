/* Exercise the packaged helper in ARM64 glibc using a disposable file.
 * The caller DSO puts the return address inside the tested module. */
#define _GNU_SOURCE
#include <assert.h>
#include <dlfcn.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

#ifdef TEST_CALLER
void *section(void *address, size_t size, int prot, int flags, int fd, off_t offset) {
    return mmap(address, size, prot, flags, fd, offset);
}
#else
typedef void *(*mapper)(void *, size_t, int, int, int, off_t);
static const int rw = PROT_READ | PROT_WRITE;
static const int fixed = MAP_PRIVATE | MAP_FIXED;

static void check(mapper map, size_t length, int fd, int prot, int flags, int portable) {
    unsigned char *p = mmap(NULL, length, rw, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    assert(p != MAP_FAILED);
    p[0] = 'X';
    assert(lseek(fd, 17, SEEK_SET) == 17);
    errno = EBUSY;
    // The section is on page two. MZ is at file offset zero.
    void *result = map(p, length, prot, flags, fd, length);
    if (portable) {
        assert(result == MAP_FAILED && errno == ENODEV && p[0] == 'X');
    } else {
        assert(result == p && errno == EBUSY && p[0] == 'B');
    }
    assert(lseek(fd, 0, SEEK_CUR) == 17);
    assert(munmap(p, length) == 0);
}

int main(int argc, char **argv) {
    assert(argc == 3);
    const char *preload = getenv("LD_PRELOAD");
    if (preload) {
        // The loader normally only warns about a missing dependency.
        char *list = strdup(preload);
        assert(list);
        for (char *name = strtok(list, ":"); name; name = strtok(NULL, ":"))
            assert(dlopen(name, RTLD_NOLOAD | RTLD_NOW));
        free(list);
    }
    void *lib = dlopen(argv[1], RTLD_NOW);
    assert(lib);
    mapper map = (mapper)dlsym(lib, "section");
    assert(map);
    size_t page = sysconf(_SC_PAGESIZE);
    int fd = memfd_create("image", MFD_CLOEXEC);
    assert(fd >= 0 && ftruncate(fd, page * 2) == 0);
    assert(pwrite(fd, "MZ", 2, 0) == 2 && pwrite(fd, "B", 1, page) == 1);

    assert(unsetenv("OMDROID_WINE_PORTABLE") == 0);
    check(map, page, fd, rw, fixed, 0);
    assert(setenv("OMDROID_WINE_PORTABLE", "10", 1) == 0);
    check(map, page, fd, rw, fixed, 0);
    assert(setenv("OMDROID_WINE_PORTABLE", "1", 1) == 0);
    check(map, page, fd, rw, fixed, atoi(argv[2]));
    check(mmap, page, fd, rw, fixed, 0);
    check(map, page, fd, PROT_READ, fixed, 0);
    check(map, page, fd, rw, MAP_SHARED | MAP_FIXED, 0);
    void *any = map(NULL, page, rw, MAP_PRIVATE, fd, 0);
    assert(any != MAP_FAILED && !memcmp(any, "MZ", 2));
    assert(munmap(any, page) == 0);
    assert(pwrite(fd, "MY", 2, 0) == 2);
    check(map, page, fd, rw, fixed, 0);
    assert(close(fd) == 0);
    void *slot = mmap(NULL, page, PROT_NONE, MAP_ANONYMOUS | MAP_PRIVATE, -1, 0);
    assert(slot != MAP_FAILED);
    assert(map(slot, page, rw, fixed, fd, 0) == MAP_FAILED && errno == EBADF);
    assert(munmap(slot, page) == 0);
    assert(dlclose(lib) == 0);
    printf("PASS %s portable=%s\n", argv[1], argv[2]);
}
#endif
