#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>
#include <linux/stat.h>
static void show(const char *what, int dirfd, const char *path, int flags) {
    struct statx x; memset(&x, 0xAA, sizeof x);
    errno = 0;
    long r = syscall(__NR_statx, dirfd, path, flags, 0x7ff, &x);
    if (r) printf("%s: ret=%ld %s\n", what, r, strerror(errno));
    else printf("%s: ok mask=%x ino=%llu size=%llu\n", what, x.stx_mask, (unsigned long long)x.stx_ino, (unsigned long long)x.stx_size);
}
int main(int argc, char **argv) {
    for (int i = 1; i < argc; i++) {
        int fd = open(argv[i], O_RDONLY);
        struct stat st; fstat(fd, &st);
        printf("%s fd=%d fstat ino=%llu\n", argv[i], fd, (unsigned long long)st.st_ino);
        show("  statx(fd,\"\")", fd, "", AT_EMPTY_PATH);
        show("  statx(path)", AT_FDCWD, argv[i], 0);
    }
    return 0;
}
