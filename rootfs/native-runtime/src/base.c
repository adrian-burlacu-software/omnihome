#include "native.h"

struct config cfg;

void *memcpy(void *to, const void *from, size_t n) {
    for (size_t i = 0; i < n; i++)
        ((char *)to)[i] = ((const char *)from)[i];
    return to;
}
void *memset(void *to, int c, size_t n) {
    for (size_t i = 0; i < n; i++)
        ((char *)to)[i] = c;
    return to;
}
size_t len(const char *s) {
    size_t i = 0;
    while (s[i])
        i++;
    return i;
}
bool equal(const char *a, const char *b) {
    while (*a && *a == *b) {
        a++;
        b++;
    }
    return *a == *b;
}
const char *under(const char *s, const char *prefix) {
    while (*prefix)
        if (*prefix++ != *s++) return NULL;
    return !*s || *s == '/' ? s : NULL;
}
int join(char *out, const char *a, const char *b) {
    size_t n = 0;
    for (; *a; a++) {
        if (n == PATH - 1) return -ENAMETOOLONG;
        out[n++] = *a;
    }
    for (; *b; b++) {
        if (n == PATH - 1) return -ENAMETOOLONG;
        out[n++] = *b;
    }
    out[n] = 0;
    return 0;
}
char *decimal(char *end, unsigned n) {
    *--end = 0;
    do {
        *--end = '0' + n % 10;
        n /= 10;
    } while (n);
    return end;
}
_Noreturn void fail(const char *msg, long code) {
    char buf[24], *p = decimal(buf + sizeof(buf), code < 0 ? -code : code);
    call(write, 2, "omdroid-native: ", 16, 0, 0);
    call(write, 2, msg, len(msg), 0, 0);
    call(write, 2, " ", 1, 0, 0);
    call(write, 2, p, len(p), 0, 0);
    call(write, 2, "\n", 1, 0, 0);
    call(exit_group, 126, 0, 0, 0, 0);
    __builtin_unreachable();
}
