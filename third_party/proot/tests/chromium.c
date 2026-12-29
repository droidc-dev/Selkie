/* What Chromium's sandboxed processes do (see ../README.md, 0023 to 0025).
 *
 *   chromium <dir>
 *
 * Works in <dir>, an empty directory it can write.  The kernel is the
 * reference: every check passes natively too.
 *  1. The dumpable flag is what the program set, in a child as well, and
 *     starts over with a new program.  Chromium's zygote clears it, reads it
 *     back and stops itself when either fails.
 *  2. A program that has hard links and executes itself through
 *     /proc/self/exe keeps its name, so that $ORIGIN still finds its
 *     libraries.
 *  3. stat through /proc/self/fd works for a file that has hard links.
 *     Chromium stats each descriptor that way before it seals itself.
 *
 * SPDX-License-Identifier: GPL-2.0-or-later
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>

static int failures;

static void check(const char *what, int ok)
{
	printf("%s %s\n", ok ? "ok  " : "FAIL", what);
	fflush(stdout);
	if (!ok)
		failures++;
}

/* The exit status of a child that runs @run, or -1. */
static int in_child(int (*run)(void))
{
	int status;
	pid_t pid = fork();

	if (pid == 0)
		_exit(run());
	if (pid < 0 || waitpid(pid, &status, 0) != pid || !WIFEXITED(status))
		return -1;
	return WEXITSTATUS(status);
}

static int dumpable(void)
{
	return prctl(PR_GET_DUMPABLE, 0, 0, 0, 0);
}

static int set_in_child(void)
{
	/* Its own flag: the parent's stays as it was. */
	return prctl(PR_SET_DUMPABLE, 1, 0, 0, 0) == 0 ? dumpable() : 9;
}

static void copy(const char *from, const char *to)
{
	char buffer[65536];
	ssize_t n;
	int in = open(from, O_RDONLY), out = open(to, O_WRONLY | O_CREAT | O_EXCL, 0755);

	while ((n = read(in, buffer, sizeof(buffer))) > 0)
		if (write(out, buffer, n) != n)
			n = -1;
	if (in < 0 || out < 0 || n < 0) {
		perror(to);
		exit(2);
	}
	close(in);
	close(out);
}

static int name_is(const char *expected)
{
	char exe[4096];
	ssize_t n = readlink("/proc/self/exe", exe, sizeof(exe) - 1);

	exe[n < 0 ? 0 : n] = '\0';
	if (strcmp(exe, expected) == 0)
		return 1;
	printf("     /proc/self/exe is %s, not %s\n", exe, expected);
	return 0;
}

static void stat_fd(const char *what, int fd, nlink_t links)
{
	char path[64], name[128];
	struct stat a = {0}, b = {0}, c = {0};
	int dir = open("/proc/self/fd", O_RDONLY | O_DIRECTORY);

	snprintf(path, sizeof(path), "/proc/self/fd/%d", fd);
	fstat(fd, &a);
	snprintf(name, sizeof(name), "%s, fstatat below /proc/self/fd", what);
	check(name, fstatat(dir, path + strlen("/proc/self/fd/"), &b, 0) == 0
	      && b.st_ino == a.st_ino && b.st_size == a.st_size && b.st_nlink == links);
	snprintf(name, sizeof(name), "%s, stat of /proc/self/fd/N", what);
	check(name, stat(path, &c) == 0
	      && c.st_ino == a.st_ino && c.st_size == a.st_size && c.st_nlink == links);
	close(dir);
}

int main(int argc, char *argv[])
{
	char program[4096], self[4096];
	int fd;

	/* The program again, by its second name, and then through /proc/self/exe. */
	if (argc == 3) {
		int again = strcmp(argv[2], "again") == 0;

		check(again ? "the same name when it executes itself" : "a hard-linked program's name", name_is(argv[1]));
		check("a new program is dumpable", dumpable() == 1);
		if (again)
			return failures != 0;
		prctl(PR_SET_DUMPABLE, 0, 0, 0, 0);
		execl("/proc/self/exe", argv[0], argv[1], "again", (char *) NULL);
		perror("execl /proc/self/exe");
		return 1;
	}
	if (argc != 2 || chdir(argv[1]) != 0 || getcwd(program, sizeof(program) - 16) == NULL) {
		fprintf(stderr, "usage: %s <dir>\n", argv[0]);
		return 2;
	}
	strcpy(self, program);
	strcat(program, "/program");

	check("dumpable at first", dumpable() == 1);
	check("PR_SET_DUMPABLE 0", prctl(PR_SET_DUMPABLE, 0, 0, 0, 0) == 0);
	check("PR_GET_DUMPABLE says 0", dumpable() == 0);
	check("so it does in a child", in_child(dumpable) == 0);
	check("a child sets its own", in_child(set_in_child) == 1);
	check("which is not the parent's", dumpable() == 0);
	errno = 0;
	check("PR_SET_DUMPABLE 2 is refused", prctl(PR_SET_DUMPABLE, 2, 0, 0, 0) == -1 && errno == EINVAL);
	check("and changes nothing", dumpable() == 0);
	check("PR_SET_DUMPABLE 1", prctl(PR_SET_DUMPABLE, 1, 0, 0, 0) == 0 && dumpable() == 1);
	check("another prctl works", prctl(PR_SET_NAME, "chromium-test", 0, 0, 0) == 0);

	copy("/proc/self/exe", "original");
	if (link("original", "program") != 0) {
		perror("link");
		return 2;
	}
	fflush(stdout);
	fd = fork();
	if (fd == 0) {
		execl(program, "program", program, "first", (char *) NULL);
		_exit(9);
	}
	waitpid(fd, &fd, 0);
	check("both ran", fd == 0);

	fd = open("program", O_RDONLY);
	stat_fd("a file with two links", fd, 2);
	close(fd);
	fd = open("plain", O_RDWR | O_CREAT | O_EXCL, 0600);
	stat_fd("a file with one", fd, 1);
	unlink("plain");
	stat_fd("a deleted one", fd, 0);
	return failures != 0;
}
