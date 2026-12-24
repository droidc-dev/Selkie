/* openat2(2) behaviour test for Selkie's proot (see ../README.md).
 *
 *   openat2-resolve <scratch-dir> [--proot]
 *
 * Builds a small tree in <scratch-dir> and checks what openat2 answers
 * for each case.  Run natively first: the host kernel is the reference
 * for every case.  Run under proot with --proot, where the cases proot
 * deliberately refuses (RESOLVE_NO_XDEV: ENOSYS; RESOLVE_CACHED: EAGAIN)
 * must answer exactly that.  Exits 1 when a
 * case fails.  The raw syscall is used: glibc < 2.43 has no wrapper.
 *
 * SPDX-License-Identifier: GPL-2.0-or-later
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifndef SYS_openat2
#define SYS_openat2 437
#endif
#define R_NO_XDEV	0x01
#define R_NO_MAGIC	0x02
#define R_NO_SYM	0x04
#define R_BENEATH	0x08
#define R_IN_ROOT	0x10
#define R_CACHED	0x20

struct how { uint64_t flags, mode, resolve; };

static int failures;
static int proot;

/* expect: 0 = success, else the errno; refused: what proot answers instead
 * of the kernel (0 = same as the kernel).  same: when succeeding, the file
 * the fd must refer to (relative to the scratch dir), or NULL. */
static void check(const char *name, int dirfd, const char *path, uint64_t flags, uint64_t mode,
		  uint64_t resolve, size_t size, const void *buf, int expect, int refused, const char *same)
{
	struct how how = { flags, mode, resolve };
	long fd;
	int err, want = (proot && refused) ? refused : expect;

	errno = 0;
	fd = syscall(SYS_openat2, dirfd, path, buf ? buf : &how, size ? size : sizeof(how));
	err = fd < 0 ? errno : 0;
	/* RESOLVE_CACHED may fail with EAGAIN at any time, even natively. */
	if (!proot && (resolve & R_CACHED) && err == EAGAIN)
		err = want;

	if (err == want && fd >= 0 && same != NULL) {
		struct stat a, b;
		if (fstat(fd, &a) < 0 || stat(same, &b) < 0 || a.st_ino != b.st_ino || a.st_dev != b.st_dev) {
			printf("FAIL %-40s opened the wrong file (wanted %s)\n", name, same);
			failures++;
			close(fd);
			return;
		}
	}
	if (fd >= 0)
		close(fd);
	if (err != want) {
		printf("FAIL %-40s got %s, want %s\n", name, err ? strerror(err) : "success",
		       want ? strerror(want) : "success");
		failures++;
		return;
	}
	printf("ok   %-40s %s\n", name, want ? strerror(want) : "success");
}

static void must(int r, const char *what)
{
	if (r < 0) { perror(what); exit(2); }
}

int main(int argc, char **argv)
{
	char magic[64], big[64], top[4096], target[4200];
	int d, procself;

	if (argc < 2) { fprintf(stderr, "usage: %s <scratch-dir> [--proot]\n", argv[0]); return 2; }
	proot = argc > 2 && strcmp(argv[2], "--proot") == 0;

	/* <scratch>/outside, <scratch>/d/{f, sub/, up -> ../outside, abs -> /,
	 * rel -> sub, subup -> sub/.., loop -> loop, esc -> ../nope, deep -> sub/../../d/f} */
	must(chdir(argv[1]), "chdir scratch");
	must(mkdir("d", 0755), "mkdir d");
	must(mkdir("d/sub", 0755), "mkdir d/sub");
	must(close(open("outside", O_CREAT | O_WRONLY, 0644)), "create outside");
	must(close(open("d/f", O_CREAT | O_WRONLY, 0644)), "create d/f");
	must(symlink("../outside", "d/up"), "symlink up");
	must(symlink("/", "d/abs"), "symlink abs");
	must(symlink("sub", "d/rel"), "symlink rel");
	must(symlink("sub/..", "d/subup"), "symlink subup");
	must(symlink("loop", "d/loop"), "symlink loop");
	must(symlink("../nope", "d/esc"), "symlink esc");
	must(symlink("sub/../../d/f", "d/deep"), "symlink deep");
	must(symlink("/f", "d/rootf"), "symlink rootf");
	must(symlink("/sub/../../f", "d/rootup"), "symlink rootup");
	/* Absolute paths and links name the scratch dir as the caller sees it
	 * (the guest path under proot), so they only resolve when proot
	 * translates them. */
	if (getcwd(top, sizeof(top)) == NULL) { perror("getcwd"); return 2; }
	snprintf(target, sizeof(target), "%s/d/f", top);
	must(symlink(target, "d/gabs"), "symlink gabs");
	/* Hard links: proot --link2symlink fakes them with symlinks, which
	 * must not count as symlinks (one of them points outside d/). */
	must(link("d/f", "d/hard"), "link hard");
	must(link("outside", "d/hard2"), "link hard2");
	d = open("d", O_DIRECTORY | O_RDONLY);
	must(d, "open d");

	/* struct and flag checks */
	check("size 16", d, "f", O_RDONLY, 0, 0, 16, NULL, EINVAL, 0, NULL);
	check("size 4097", d, "f", O_RDONLY, 0, 0, 4097, NULL, E2BIG, 0, NULL);
	{
		uint64_t buf[4] = { O_RDONLY, 0, 0, 0 };
		check("size 32, zero tail", d, "f", 0, 0, 0, sizeof(buf), buf, 0, 0, "d/f");
		buf[3] = 1;
		check("size 32, non-zero tail", d, "f", 0, 0, 0, sizeof(buf), buf, E2BIG, 0, NULL);
	}
	check("flags above 32 bits", d, "f", 1ULL << 40, 0, 0, 0, NULL, EINVAL, 0, NULL);
	check("unknown resolve bit", d, "f", O_RDONLY, 0, 0x40, 0, NULL, EINVAL, 0, NULL);
	check("BENEATH|IN_ROOT", d, "f", O_RDONLY, 0, R_BENEATH | R_IN_ROOT, 0, NULL, EINVAL, 0, NULL);
	check("mode without O_CREAT", d, "f", O_RDONLY, 0644, 0, 0, NULL, EINVAL, 0, NULL);
	check("mode above 07777", d, "new0", O_CREAT | O_WRONLY, 010644, 0, 0, NULL, EINVAL, 0, NULL);
	check("plain openat2", d, "f", O_RDONLY, 0, 0, 0, NULL, 0, 0, "d/f");
	check("plain absolute path", AT_FDCWD, target, O_RDONLY, 0, 0, 0, NULL, 0, 0, "d/f");
	check("O_CREAT with mode", d, "new1", O_CREAT | O_WRONLY, 0600, 0, 0, NULL, 0, 0, NULL);

	/* RESOLVE_BENEATH */
	check("BENEATH f", d, "f", O_RDONLY, 0, R_BENEATH, 0, NULL, 0, 0, "d/f");
	check("BENEATH ./sub/../f", d, "./sub/../f", O_RDONLY, 0, R_BENEATH, 0, NULL, 0, 0, "d/f");
	check("BENEATH . (directory)", d, ".", O_RDONLY | O_DIRECTORY, 0, R_BENEATH, 0, NULL, 0, 0, "d");
	check("BENEATH absolute path", d, "/", O_RDONLY, 0, R_BENEATH, 0, NULL, EXDEV, 0, NULL);
	check("BENEATH ..", d, "..", O_RDONLY, 0, R_BENEATH, 0, NULL, EXDEV, 0, NULL);
	check("BENEATH ../d/f (leaves and returns)", d, "../d/f", O_RDONLY, 0, R_BENEATH, 0, NULL, EXDEV, 0, NULL);
	check("BENEATH sub/../.. ", d, "sub/../..", O_RDONLY, 0, R_BENEATH, 0, NULL, EXDEV, 0, NULL);
	check("BENEATH symlink to ../outside", d, "up", O_RDONLY, 0, R_BENEATH, 0, NULL, EXDEV, 0, NULL);
	check("BENEATH absolute symlink", d, "abs", O_RDONLY, 0, R_BENEATH, 0, NULL, EXDEV, 0, NULL);
	check("BENEATH absolute symlink, O_PATH|NOFOLLOW", d, "abs", O_PATH | O_NOFOLLOW, 0, R_BENEATH, 0, NULL, 0, 0, NULL);
	check("BENEATH symlink through ../", d, "deep", O_RDONLY, 0, R_BENEATH, 0, NULL, EXDEV, 0, NULL);
	check("BENEATH inner symlink rel/", d, "rel/", O_RDONLY | O_DIRECTORY, 0, R_BENEATH, 0, NULL, 0, 0, "d/sub");
	check("BENEATH subup/f", d, "subup/f", O_RDONLY, 0, R_BENEATH, 0, NULL, 0, 0, "d/f");
	check("BENEATH symlink loop", d, "loop", O_RDONLY, 0, R_BENEATH, 0, NULL, ELOOP, 0, NULL);
	check("BENEATH O_CREAT through escaping link", d, "esc", O_CREAT | O_WRONLY, 0644, R_BENEATH, 0, NULL, EXDEV, 0, NULL);
	check("BENEATH O_CREAT new file", d, "sub/new2", O_CREAT | O_WRONLY, 0644, R_BENEATH, 0, NULL, 0, 0, NULL);
	check("BENEATH O_CREAT|O_EXCL on escaping link", d, "esc", O_CREAT | O_EXCL | O_WRONLY, 0644, R_BENEATH, 0, NULL, EEXIST, 0, NULL);
	check("BENEATH missing/../f", d, "missing/../f", O_RDONLY, 0, R_BENEATH, 0, NULL, ENOENT, 0, NULL);
	check("BENEATH f/x", d, "f/x", O_RDONLY, 0, R_BENEATH, 0, NULL, ENOTDIR, 0, NULL);
	check("BENEATH O_DIRECTORY sub", d, "sub", O_RDONLY | O_DIRECTORY, 0, R_BENEATH, 0, NULL, 0, 0, "d/sub");
	check("BENEATH hard link", d, "hard", O_RDONLY, 0, R_BENEATH, 0, NULL, 0, 0, "d/f");
	check("BENEATH hard link to a file outside", d, "hard2", O_RDONLY, 0, R_BENEATH, 0, NULL, 0, 0, "outside");
	check("BENEATH hard link as a directory", d, "hard/x", O_RDONLY, 0, R_BENEATH, 0, NULL, ENOTDIR, 0, NULL);
	must(chdir("d"), "chdir d");
	check("BENEATH AT_FDCWD f", AT_FDCWD, "f", O_RDONLY, 0, R_BENEATH, 0, NULL, 0, 0, "f");
	check("BENEATH AT_FDCWD ../outside", AT_FDCWD, "../outside", O_RDONLY, 0, R_BENEATH, 0, NULL, EXDEV, 0, NULL);
	must(chdir(".."), "chdir ..");

	/* RESOLVE_NO_SYMLINKS, RESOLVE_NO_MAGICLINKS */
	check("NO_SYMLINKS f", d, "f", O_RDONLY, 0, R_NO_SYM, 0, NULL, 0, 0, "d/f");
	check("NO_SYMLINKS rel", d, "rel", O_RDONLY | O_DIRECTORY, 0, R_NO_SYM, 0, NULL, ELOOP, 0, NULL);
	check("NO_SYMLINKS subup/f", d, "subup/f", O_RDONLY, 0, R_NO_SYM, 0, NULL, ELOOP, 0, NULL);
	check("NO_SYMLINKS rel, O_PATH|NOFOLLOW", d, "rel", O_PATH | O_NOFOLLOW, 0, R_NO_SYM, 0, NULL, 0, 0, NULL);
	check("NO_SYMLINKS|BENEATH abs", d, "abs", O_RDONLY, 0, R_NO_SYM | R_BENEATH, 0, NULL, ELOOP, 0, NULL);
	check("NO_SYMLINKS hard link", d, "hard", O_RDONLY, 0, R_NO_SYM, 0, NULL, 0, 0, "d/f");
	check("NO_SYMLINKS absolute path", AT_FDCWD, target, O_RDONLY, 0, R_NO_SYM, 0, NULL, 0, 0, "d/f");
	check("NO_MAGICLINKS absolute symlink", d, "gabs", O_RDONLY, 0, R_NO_MAGIC, 0, NULL, 0, 0, "d/f");
	snprintf(magic, sizeof(magic), "/proc/self/fd/%d", d);
	check("NO_MAGICLINKS /proc/self/fd/N", AT_FDCWD, magic, O_RDONLY, 0, R_NO_MAGIC, 0, NULL, ELOOP, 0, NULL);
	check("NO_MAGICLINKS /proc/self/status", AT_FDCWD, "/proc/self/status", O_RDONLY, 0, R_NO_MAGIC, 0, NULL, 0, 0, NULL);
	check("NO_MAGICLINKS d/f", d, "f", O_RDONLY, 0, R_NO_MAGIC, 0, NULL, 0, 0, "d/f");
	check("plain /proc/self/fd/N", AT_FDCWD, magic, O_RDONLY | O_DIRECTORY, 0, 0, 0, NULL, 0, 0, "d");
	procself = open("/proc/self", O_DIRECTORY | O_RDONLY);
	must(procself, "open /proc/self");
	snprintf(big, sizeof(big), "fd/%d", d);
	check("BENEATH magic link from /proc/self", procself, big, O_RDONLY, 0, R_BENEATH, 0, NULL, EXDEV, 0, NULL);
	check("BENEATH /proc/self status", procself, "status", O_RDONLY, 0, R_BENEATH, 0, NULL, 0, 0, NULL);

	/* RESOLVE_IN_ROOT: d/ is the root of the walk (what FEX does with
	 * its x86 root file system) */
	check("IN_ROOT f", d, "f", O_RDONLY, 0, R_IN_ROOT, 0, NULL, 0, 0, "d/f");
	check("IN_ROOT /f", d, "/f", O_RDONLY, 0, R_IN_ROOT, 0, NULL, 0, 0, "d/f");
	check("IN_ROOT / (directory)", d, "/", O_RDONLY | O_DIRECTORY, 0, R_IN_ROOT, 0, NULL, 0, 0, "d");
	check("IN_ROOT ../f", d, "../f", O_RDONLY, 0, R_IN_ROOT, 0, NULL, 0, 0, "d/f");
	check("IN_ROOT ../../outside", d, "../../outside", O_RDONLY, 0, R_IN_ROOT, 0, NULL, ENOENT, 0, NULL);
	check("IN_ROOT /sub/../../sub", d, "/sub/../../sub", O_RDONLY | O_DIRECTORY, 0, R_IN_ROOT, 0, NULL, 0, 0, "d/sub");
	check("IN_ROOT symlink to ../outside", d, "up", O_RDONLY, 0, R_IN_ROOT, 0, NULL, ENOENT, 0, NULL);
	check("IN_ROOT symlink to /", d, "abs", O_RDONLY | O_DIRECTORY, 0, R_IN_ROOT, 0, NULL, 0, 0, "d");
	check("IN_ROOT abs/f", d, "abs/f", O_RDONLY, 0, R_IN_ROOT, 0, NULL, 0, 0, "d/f");
	check("IN_ROOT abs/sub/", d, "abs/sub/", O_RDONLY | O_DIRECTORY, 0, R_IN_ROOT, 0, NULL, 0, 0, "d/sub");
	check("IN_ROOT symlink to /f", d, "rootf", O_RDONLY, 0, R_IN_ROOT, 0, NULL, 0, 0, "d/f");
	check("IN_ROOT symlink to /sub/../../f", d, "rootup", O_RDONLY, 0, R_IN_ROOT, 0, NULL, 0, 0, "d/f");
	check("IN_ROOT symlink to the caller's path", d, "gabs", O_RDONLY, 0, R_IN_ROOT, 0, NULL, ENOENT, 0, NULL);
	check("IN_ROOT symlink through ../", d, "deep", O_RDONLY, 0, R_IN_ROOT, 0, NULL, ENOENT, 0, NULL);
	check("IN_ROOT inner symlink rel/", d, "rel/", O_RDONLY | O_DIRECTORY, 0, R_IN_ROOT, 0, NULL, 0, 0, "d/sub");
	check("IN_ROOT subup/f", d, "subup/f", O_RDONLY, 0, R_IN_ROOT, 0, NULL, 0, 0, "d/f");
	check("IN_ROOT symlink loop", d, "loop", O_RDONLY, 0, R_IN_ROOT, 0, NULL, ELOOP, 0, NULL);
	check("IN_ROOT abs, O_PATH|NOFOLLOW", d, "abs", O_PATH | O_NOFOLLOW, 0, R_IN_ROOT, 0, NULL, 0, 0, NULL);
	check("IN_ROOT rootf, O_NOFOLLOW", d, "rootf", O_RDONLY | O_NOFOLLOW, 0, R_IN_ROOT, 0, NULL, ELOOP, 0, NULL);
	check("IN_ROOT|NO_SYMLINKS rootf", d, "rootf", O_RDONLY, 0, R_IN_ROOT | R_NO_SYM, 0, NULL, ELOOP, 0, NULL);
	check("IN_ROOT f/ ", d, "f/", O_RDONLY, 0, R_IN_ROOT, 0, NULL, ENOTDIR, 0, NULL);
	check("IN_ROOT f/x", d, "f/x", O_RDONLY, 0, R_IN_ROOT, 0, NULL, ENOTDIR, 0, NULL);
	check("IN_ROOT missing/../f", d, "missing/../f", O_RDONLY, 0, R_IN_ROOT, 0, NULL, ENOENT, 0, NULL);
	check("IN_ROOT /missing", d, "/missing", O_RDONLY, 0, R_IN_ROOT, 0, NULL, ENOENT, 0, NULL);
	check("IN_ROOT hard link", d, "hard", O_RDONLY, 0, R_IN_ROOT, 0, NULL, 0, 0, "d/f");
	check("IN_ROOT hard link to a file outside", d, "/hard2", O_RDONLY, 0, R_IN_ROOT, 0, NULL, 0, 0, "outside");
	check("IN_ROOT O_CREAT /sub/new4", d, "/sub/new4", O_CREAT | O_WRONLY, 0644, R_IN_ROOT, 0, NULL, 0, 0, "d/sub/new4");
	check("IN_ROOT O_CREAT through ../nope link", d, "esc", O_CREAT | O_WRONLY, 0644, R_IN_ROOT, 0, NULL, 0, 0, "d/nope");
	check("IN_ROOT O_CREAT|O_EXCL on a link", d, "rootf", O_CREAT | O_EXCL | O_WRONLY, 0644, R_IN_ROOT, 0, NULL, EEXIST, 0, NULL);
	check("IN_ROOT magic link from /proc/self", procself, big, O_RDONLY, 0, R_IN_ROOT, 0, NULL, EXDEV, 0, NULL);
	must(chdir("d"), "chdir d");
	check("IN_ROOT AT_FDCWD /f", AT_FDCWD, "/f", O_RDONLY, 0, R_IN_ROOT, 0, NULL, 0, 0, "f");
	check("IN_ROOT AT_FDCWD ../sub", AT_FDCWD, "../sub", O_RDONLY | O_DIRECTORY, 0, R_IN_ROOT, 0, NULL, 0, 0, "sub");
	must(chdir(".."), "chdir ..");

	/* refused by proot */
	check("NO_XDEV|IN_ROOT f", d, "f", O_RDONLY, 0, R_NO_XDEV | R_IN_ROOT, 0, NULL, 0, ENOSYS, "d/f");
	check("NO_XDEV f", d, "f", O_RDONLY, 0, R_NO_XDEV, 0, NULL, 0, ENOSYS, "d/f");
	check("CACHED f", d, "f", O_RDONLY, 0, R_CACHED, 0, NULL, 0, EAGAIN, "d/f");
	check("CACHED|O_CREAT", d, "new3", O_CREAT | O_WRONLY, 0644, R_CACHED, 0, NULL, EAGAIN, EAGAIN, NULL);

	printf("%s: %d failure(s)\n", proot ? "proot" : "native", failures);
	return failures ? 1 : 0;
}
