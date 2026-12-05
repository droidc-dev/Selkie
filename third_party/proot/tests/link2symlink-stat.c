/* Run natively and under proot, with and without --link2symlink. */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <linux/stat.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/sysmacros.h>
#include <unistd.h>

static int failures;
static struct stat identity;

static void check_stat(const char *label, int rc, const struct stat *st, unsigned int links)
{
	if (rc || !S_ISREG(st->st_mode) || st->st_nlink != links ||
	    st->st_ino != identity.st_ino || st->st_dev != identity.st_dev) {
		fprintf(stderr, "%s: rc=%d errno=%d mode=%o links=%lu dev=%lu ino=%lu (expected %u, %lu:%lu)\n",
			label, rc, errno, st->st_mode, (unsigned long) st->st_nlink,
			(unsigned long) st->st_dev, (unsigned long) st->st_ino, links,
			(unsigned long) identity.st_dev, (unsigned long) identity.st_ino);
		failures++;
	}
}

static void check_statx(const char *label, int dirfd, const char *path, int flags,
			unsigned int mask, unsigned int links)
{
	struct statx st = {};
	int rc = syscall(SYS_statx, dirfd, path, flags, mask, &st);
	if (rc || !(st.stx_mask & STATX_NLINK) || st.stx_nlink != links ||
	    ((mask & STATX_INO) && (!(st.stx_mask & STATX_INO) ||
	     st.stx_ino != identity.st_ino || makedev(st.stx_dev_major, st.stx_dev_minor) != identity.st_dev)) ||
	    ((mask & STATX_TYPE) && (!(st.stx_mask & STATX_TYPE) || !S_ISREG(st.stx_mode)))) {
		fprintf(stderr, "%s: rc=%d errno=%d mask=%x mode=%o links=%u dev=%u:%u ino=%llu (expected %u, %lu:%lu)\n",
			label, rc, errno, st.stx_mask, st.stx_mode, st.stx_nlink,
			st.stx_dev_major, st.stx_dev_minor, (unsigned long long) st.stx_ino,
			links, (unsigned long) identity.st_dev, (unsigned long) identity.st_ino);
		failures++;
	}
}

static void check_all(int dirfd, int fd, const char *path, unsigned int links)
{
	struct stat st = {};
	int rc = stat(path, &st);
	check_stat("stat", rc, &st, links);
	st = (struct stat) {};
	rc = lstat(path, &st);
	check_stat("lstat", rc, &st, links);
	st = (struct stat) {};
	rc = fstatat(dirfd, path, &st, AT_SYMLINK_NOFOLLOW);
	check_stat("fstatat nofollow", rc, &st, links);
	st = (struct stat) {};
	rc = fstat(fd, &st);
	check_stat("fstat", rc, &st, links);
#ifdef SYS_stat
	st = (struct stat) {};
	rc = syscall(SYS_stat, path, &st);
	check_stat("raw stat", rc, &st, links);
#endif
#ifdef SYS_lstat
	st = (struct stat) {};
	rc = syscall(SYS_lstat, path, &st);
	check_stat("raw lstat", rc, &st, links);
#endif
	check_statx("statx", dirfd, path, 0, STATX_BASIC_STATS, links);
	check_statx("statx nofollow", dirfd, path, AT_SYMLINK_NOFOLLOW, STATX_BASIC_STATS, links);
	check_statx("statx nlink only", dirfd, path, 0, STATX_NLINK, links);
	check_statx("statx fd", fd, "", AT_EMPTY_PATH, STATX_BASIC_STATS, links);
	if (getenv("SELKIE_STATX_NULL_SUPPORTED"))
		check_statx("statx null fd path", fd, NULL, AT_EMPTY_PATH, STATX_BASIC_STATS, links);
}

int main(int argc, char **argv)
{
	struct stat st;
	struct statx sx;
	int dirfd, fd;
	if (argc == 2 && !strcmp(argv[1], "--null-probe"))
		return syscall(SYS_statx, AT_FDCWD, NULL, AT_EMPTY_PATH, STATX_BASIC_STATS, &sx) != 0;
	if (argc != 2 || chdir(argv[1]) || (dirfd = open(".", O_RDONLY | O_DIRECTORY)) < 0 ||
	    (fd = open("a", O_CREAT | O_EXCL | O_RDWR, 0600)) < 0 || fstat(fd, &identity)) {
		perror("setup");
		return 1;
	}
	check_all(dirfd, fd, "a", 1);
	if (link("a", "b")) { perror("link b"); return 1; }
	check_all(dirfd, fd, "a", 2);
	check_all(dirfd, fd, "b", 2);
	if (symlink("a", "sym") || lstat("sym", &st) || !S_ISLNK(st.st_mode) ||
	    syscall(SYS_statx, dirfd, "sym", AT_SYMLINK_NOFOLLOW, STATX_BASIC_STATS, &sx) ||
	    !S_ISLNK(sx.stx_mode)) {
		fprintf(stderr, "ordinary symlink nofollow failed\n");
		failures++;
	}
	check_statx("ordinary symlink followed", dirfd, "sym", 0, STATX_BASIC_STATS, 2);
	if (link("b", "c")) { perror("link c"); return 1; }
	check_all(dirfd, fd, "c", 3);
	if (unlink("b")) { perror("unlink b"); return 1; }
	check_all(dirfd, fd, "a", 2);
	if (unlink("c")) { perror("unlink c"); return 1; }
	check_all(dirfd, fd, "a", 1);
	if (syscall(SYS_statx, AT_FDCWD, "", AT_EMPTY_PATH, STATX_BASIC_STATS, &sx) ||
	    !S_ISDIR(sx.stx_mode)) {
		fprintf(stderr, "statx empty cwd failed\n");
		failures++;
	}
	errno = 0;
	if (syscall(SYS_statx, dirfd, "a", 0x80000000U, STATX_BASIC_STATS, &sx) != -1 || errno != EINVAL) {
		fprintf(stderr, "statx invalid flags did not return EINVAL\n");
		failures++;
	}
	errno = 0;
	if (syscall(SYS_statx, dirfd, "a", 0x6000, STATX_BASIC_STATS, &sx) != -1 || errno != EINVAL) {
		fprintf(stderr, "statx conflicting sync flags did not return EINVAL\n");
		failures++;
	}
	errno = 0;
	if (syscall(SYS_statx, dirfd, "a", 0, 0x80000000U, &sx) != -1 || errno != EINVAL) {
		fprintf(stderr, "statx reserved mask did not return EINVAL\n");
		failures++;
	}
	errno = 0;
	if (syscall(SYS_statx, dirfd, "missing", 0, STATX_BASIC_STATS, &sx) != -1 || errno != ENOENT) {
		fprintf(stderr, "missing statx did not return ENOENT\n");
		failures++;
	}
	close(fd);
	close(dirfd);
	printf("link2symlink stat: %d failure(s)\n", failures);
	return failures ? 1 : 0;
}
