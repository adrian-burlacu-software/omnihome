/* Test entry point for a disposable diskless ARM64 QEMU ramdisk only. */
#define _GNU_SOURCE
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/mount.h>
#include <sys/reboot.h>
#include <sys/utsname.h>
#include <sys/wait.h>
#include <sys/stat.h>
#include <string.h>
#include <unistd.h>

static void run(int preload, char *const cmd[]) {
    printf("%s", preload ? "With helper" : "Control");
    for (size_t i = 0; cmd[i]; ++i)
        printf(" %s", cmd[i]);
    putchar('\n');
    pid_t pid = fork();
    assert(pid >= 0);
    if (!pid) {
        if (preload)
            assert(!setenv("LD_PRELOAD", "/lib/box64-pthread.so:/lib/steam-ipc-arm64.so", 1));
        execv(cmd[0], cmd);
        perror(cmd[0]);
        _exit(127);
    }
    int status;
    assert(waitpid(pid, &status, 0) == pid);
    assert(WIFEXITED(status) && !WEXITSTATUS(status));
}

int main(void) {
    if (getpid() != 1 || !getenv("OMDROID_TEST_RAMDISK"))
        return 2;
    setbuf(stdout, NULL);
    assert(!mount("proc", "/proc", "proc", 0, NULL));
    assert(!mount("sysfs", "/sys", "sysfs", 0, NULL));
    assert(!mount("devtmpfs", "/dev", "devtmpfs", 0, NULL));
    assert(!setenv("PATH", "/bin", 1) && !setenv("HOME", "/home", 1));
    assert(!setenv("BOX64_LOG", "0", 1) && !setenv("BOX64_NOBANNER", "1", 1));
    struct utsname info;
    assert(!uname(&info));
    printf("Kernel %s %s\n", info.release, info.machine);
    run(1, (char *[]){"/native/box64", "0", NULL});
    run(1, (char *[]){"/native/box64", "1", NULL});
    run(1, (char *[]){"/native/unrelated", "38", NULL});
    run(0, (char *[]){"/bin/restrict", "38", "/bin/box64", "/query", "38", NULL});
    run(1, (char *[]){"/bin/box64", "/query", "0", NULL});
    run(1, (char *[]){"/bin/restrict", "38", "/bin/box64", "/query", "0", NULL});
    run(1, (char *[]){"/bin/restrict", "1", "/bin/box64", "/query", "1", NULL});
    puts("ALL-ROBUST-PASS");
    reboot(RB_POWER_OFF);
    return 1;
}
