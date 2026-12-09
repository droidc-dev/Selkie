/*
 * statx-fd <dir>: statx(2) on file descriptors must describe the descriptor
 * asked for (Selkie #340). On ARM, a statx that seccomp trapped used to be
 * answered with the status of file descriptor 0, whatever fd was given, and
 * still succeed. Each file in <dir> has its own inode and size, so a wrong
 * descriptor shows up as a wrong inode or size. Run natively, under proot, and
 * under proot with `android-seccomp --statx-trap` (statx answered with SIGSYS,
 * which proot's handler must answer).
 *
 * The bug lives in a register that only ARM shares between the first argument
 * and the result, so this passes on x86_64 even without the fix; it is the
 * regression test for the trap path there, and the check that catches the bug
 * on an ARM host.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>
#include <linux/stat.h>

#define NFILES 5

static int failures;

static void fail(const char *what, const char *detail)
{
	printf("FAIL: %s: %s\n", what, detail);
	failures++;
}

static int do_statx(int dirfd, const char *path, int flags, struct statx *x)
{
	memset(x, 0xAA, sizeof(*x));
	return syscall(SYS_statx, dirfd, path, flags, STATX_BASIC_STATS, x) == 0 ? 0 : -errno;
}

static void same(const char *what, const struct stat *st, const struct statx *x)
{
	char buf[200];

	if (!(x->stx_mask & STATX_INO) || (unsigned long long) st->st_ino != x->stx_ino) {
		snprintf(buf, sizeof(buf), "inode %llu, expected %llu", (unsigned long long) x->stx_ino,
			 (unsigned long long) st->st_ino);
		fail(what, buf);
	} else if ((long long) st->st_size != (long long) x->stx_size) {
		snprintf(buf, sizeof(buf), "size %llu, expected %lld", (unsigned long long) x->stx_size,
			 (long long) st->st_size);
		fail(what, buf);
	} else if ((st->st_mode & S_IFMT) != (x->stx_mode & S_IFMT)) {
		fail(what, "file type differs");
	} else {
		printf("ok: %s\n", what);
	}
}

int main(int argc, char **argv)
{
	int fds[NFILES];
	char name[NFILES][16], path[4096], what[4400];
	struct statx x;
	struct stat st;
	int dirfd, r;

	if (argc != 2) {
		fprintf(stderr, "usage: %s <dir>\n", argv[0]);
		return 2;
	}
	/* The files get descriptors above 2, so file descriptor 0, which the bug
	 * reads, is none of them. */
	for (int i = 0; i < NFILES; i++) {
		snprintf(name[i], sizeof(name[i]), "f%d", i);
		snprintf(path, sizeof(path), "%s/%s", argv[1], name[i]);
		fds[i] = open(path, O_RDWR | O_CREAT | O_TRUNC, 0644);
		if (fds[i] < 0 || ftruncate(fds[i], 100 * (i + 1)) != 0) {
			perror(path);
			return 1;
		}
	}
	dirfd = open(argv[1], O_RDONLY | O_DIRECTORY);
	if (dirfd < 0) {
		perror(argv[1]);
		return 1;
	}

	for (int i = 0; i < NFILES; i++) {
		snprintf(what, sizeof(what), "statx(fd %d, \"\", AT_EMPTY_PATH) of %s", fds[i], name[i]);
		if (fstat(fds[i], &st) != 0) {
			perror("fstat");
			return 1;
		}
		r = do_statx(fds[i], "", AT_EMPTY_PATH, &x);
		if (r != 0)
			fail(what, strerror(-r));
		else
			same(what, &st, &x);
	}
	/* The same files by path, relative to a directory descriptor and to the cwd. */
	for (int i = 0; i < NFILES; i++) {
		snprintf(path, sizeof(path), "%s/%s", argv[1], name[i]);
		if (fstat(fds[i], &st) != 0)
			return 1;
		snprintf(what, sizeof(what), "statx(dirfd %d, \"%s\", 0)", dirfd, name[i]);
		r = do_statx(dirfd, name[i], 0, &x);
		if (r != 0)
			fail(what, strerror(-r));
		else
			same(what, &st, &x);
		snprintf(what, sizeof(what), "statx(AT_FDCWD, \"%s\", 0)", path);
		r = do_statx(AT_FDCWD, path, 0, &x);
		if (r != 0)
			fail(what, strerror(-r));
		else
			same(what, &st, &x);
	}

	/* The directory descriptor itself. */
	if (fstat(dirfd, &st) != 0)
		return 1;
	snprintf(what, sizeof(what), "statx(dirfd %d, \"\", AT_EMPTY_PATH) of the directory", dirfd);
	r = do_statx(dirfd, "", AT_EMPTY_PATH, &x);
	if (r != 0)
		fail(what, strerror(-r));
	else
		same(what, &st, &x);
	printf("statx-fd: %d failure(s)\n", failures);
	return failures ? 1 : 0;
}
