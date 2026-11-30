/* /proc/PID/root regression test for Selkie #176.
 * Run natively, then under proot with a rootfs other than "/".
 *
 * SPDX-License-Identifier: GPL-2.0-or-later
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>

static int failures;

static void must(int result, const char *what)
{
	if (result < 0) { perror(what); exit(2); }
}

static void check_root(const char *path, const char *target)
{
	const int flags[] = { O_RDONLY | O_DIRECTORY, O_PATH };
	struct stat expected, actual;
	char link[4096];
	ssize_t size;
	int fd;

	must(stat(target, &expected), "stat target");
	for (size_t i = 0; i < sizeof(flags) / sizeof(flags[0]); i++) {
		fd = open(path, flags[i]);
		if (fd < 0 || fstat(fd, &actual) < 0 ||
		    actual.st_dev != expected.st_dev || actual.st_ino != expected.st_ino) {
			printf("FAIL open %s flags=%#x: wrong root or %s\n", path, flags[i], strerror(errno));
			failures++;
		} else {
			printf("ok   open %s flags=%#x -> %s\n", path, flags[i], target);
		}
		if (fd >= 0) close(fd);
	}

	size = readlink(path, link, sizeof(link) - 1);
	if (size >= 0) link[size] = '\0';
	if (size < 0 || strcmp(link, target) != 0) {
		printf("FAIL readlink %s: got %s, want %s\n", path, size < 0 ? strerror(errno) : link, target);
		failures++;
	} else {
		printf("ok   readlink %s -> %s\n", path, target);
	}

	fd = open(path, O_PATH | O_NOFOLLOW);
	if (fd < 0 || fstat(fd, &actual) < 0 || !S_ISLNK(actual.st_mode)) {
		printf("FAIL no-follow %s: not a symlink\n", path);
		failures++;
	}
	if (fd >= 0) close(fd);

	fd = open(path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW);
	if (fd >= 0 || errno != ENOTDIR) {
		printf("FAIL O_DIRECTORY|O_NOFOLLOW %s: want ENOTDIR\n", path);
		failures++;
	}
	if (fd >= 0) close(fd);

	/* Following a non-final root link must use the same guest root too. */
	snprintf(link, sizeof(link), "%s/.", path);
	if (stat(link, &actual) < 0 ||
	    actual.st_dev != expected.st_dev || actual.st_ino != expected.st_ino) {
		printf("FAIL stat %s: wrong root\n", link);
		failures++;
	}
}

static void check_child(void)
{
	int ready[2], done[2], status;
	char path[64], byte;
	pid_t pid;

	fflush(stdout);
	must(pipe(ready), "pipe ready");
	must(pipe(done), "pipe done");
	pid = fork();
	must(pid, "fork");
	if (pid == 0) {
		close(ready[0]);
		close(done[1]);
		check_root("/proc/self/root", "/");
		must(write(ready[1], "1", 1), "signal ready");
		must(read(done[0], &byte, 1), "wait done");
		exit(failures ? 1 : 0);
	}
	close(ready[1]);
	close(done[0]);
	if (read(ready[0], &byte, 1) != 1) {
		fprintf(stderr, "child failed before checking its root\n");
		failures++;
	} else {
		snprintf(path, sizeof(path), "/proc/%d/root", pid);
		check_root(path, "/");
		must(write(done[1], "1", 1), "signal done");
	}
	close(ready[0]);
	close(done[1]);
	must(waitpid(pid, &status, 0), "waitpid");
	if (!WIFEXITED(status) || WEXITSTATUS(status) != 0) failures++;
}

int main(void)
{
	char path[64];
	int fd;

	check_root("/proc/self/root", "/");
	snprintf(path, sizeof(path), "/proc/%d/root", getpid());
	check_root(path, "/");
	check_root("/proc/thread-self/root", "/");
	check_child();
	/* The parent is outside the traced guest (the proot process itself). */
	snprintf(path, sizeof(path), "/proc/%d/root", getppid());
	check_root(path, "/");

	fd = open("/proc/2147483647/root", O_PATH);
	if (fd >= 0 || errno != ENOENT) {
		printf("FAIL missing PID: want ENOENT\n");
		failures++;
	}
	if (fd >= 0) close(fd);
	printf("proc-root: %d failure(s)\n", failures);
	return failures ? 1 : 0;
}
