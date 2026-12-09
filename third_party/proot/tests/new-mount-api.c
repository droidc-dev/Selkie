/*
 * new-mount-api: open_tree(2), move_mount(2), fspick(2) and mount_setattr(2)
 * must fail with ENOSYS under proot (patch 0008, Selkie #323).
 *
 * proot does not translate the paths these calls take, so open_tree(AT_FDCWD,
 * "/") would hand the guest a descriptor for the host's root. On x86_64 the
 * syscall numbers were missing from proot's table, so the calls reached the
 * kernel as they were. Flatpak (libglnx chase_open_tree) calls open_tree on
 * every run and falls back to openat only on ENOSYS.
 *
 * Run natively the calls do not fail this way, so there is no native mode.
 * The calls are made by number: libc headers may lack them, and the numbers
 * are the same on every architecture (they come after the unified table).
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifndef __NR_open_tree
#define __NR_open_tree 428
#endif
#ifndef __NR_move_mount
#define __NR_move_mount 429
#endif
#ifndef __NR_fspick
#define __NR_fspick 433
#endif
#ifndef __NR_mount_setattr
#define __NR_mount_setattr 442
#endif

static int failures;

static void expect_enosys(const char *what, long ret, int err)
{
	if (ret == -1 && err == ENOSYS) {
		printf("ok: %s: ENOSYS\n", what);
		return;
	}
	if (ret >= 0)
		printf("FAIL: %s returned %ld, expected ENOSYS (reached the kernel)\n", what, ret);
	else
		printf("FAIL: %s: %s, expected ENOSYS\n", what, strerror(err));
	failures++;
	if (ret >= 0)
		close((int) ret);
}

int main(void)
{
	long ret;

	/* The call from the issue, and a path the guest could not reach on the host. */
	errno = 0;
	ret = syscall(__NR_open_tree, AT_FDCWD, "/", 0);
	expect_enosys("open_tree(AT_FDCWD, \"/\", 0)", ret, errno);

	errno = 0;
	ret = syscall(__NR_open_tree, AT_FDCWD, "/no/such/guest/path", 0);
	expect_enosys("open_tree(AT_FDCWD, <missing path>, 0)", ret, errno);

	errno = 0;
	ret = syscall(__NR_move_mount, AT_FDCWD, "/", AT_FDCWD, "/tmp", 0);
	expect_enosys("move_mount(AT_FDCWD, \"/\", AT_FDCWD, \"/tmp\", 0)", ret, errno);

	errno = 0;
	ret = syscall(__NR_fspick, AT_FDCWD, "/", 0);
	expect_enosys("fspick(AT_FDCWD, \"/\", 0)", ret, errno);

	errno = 0;
	ret = syscall(__NR_mount_setattr, AT_FDCWD, "/", 0, NULL, 0);
	expect_enosys("mount_setattr(AT_FDCWD, \"/\", 0, NULL, 0)", ret, errno);

	return failures ? 1 : 0;
}
