#define _GNU_SOURCE
#include <stdio.h>

#include <dlfcn.h>
#include <sys/stat.h>
#include <unistd.h>
static long sx, st, ls, rl, ac;
void reset_counts(void) { sx = st = ls = rl = ac = 0; }
void show_counts(void) {
	printf("statx=%ld stat64=%ld lstat64=%ld readlink=%ld access=%ld\n", sx, st, ls, rl, ac);
}
int statx(int fd, const char* p, int f, unsigned m, struct statx* b) {
	++sx;
	return ((int (*)(int, const char*, int, unsigned, struct statx*))
	            dlsym(RTLD_NEXT, "statx"))(fd, p, f, m, b);
}
int stat64(const char* p, struct stat64* b) {
	++st;
	return ((int (*)(const char*, struct stat64*)) dlsym(RTLD_NEXT, "stat64"))(p, b);
}
int lstat64(const char* p, struct stat64* b) {
	++ls;
	return ((int (*)(const char*, struct stat64*)) dlsym(RTLD_NEXT, "lstat64"))(p, b);
}
ssize_t readlink(const char* p, char* b, size_t z) {
	++rl;
	return ((ssize_t (*)(const char*, char*, size_t)) dlsym(RTLD_NEXT, "readlink"))(p, b, z);
}
int access(const char* p, int m) {
	++ac;
	return ((int (*)(const char*, int)) dlsym(RTLD_NEXT, "access"))(p, m);
}
