/* Unit test of openat2_check_how() (src/syscall/openat2.h, from
 * patches/0001-openat2-resolve-flags.patch): the openat2(2) argument
 * checks proot makes before it walks the path.  Built against the
 * patched source tree by run.sh.
 *
 * SPDX-License-Identifier: GPL-2.0-or-later
 */
#define _GNU_SOURCE
#include <stdio.h>
#include <string.h>

#include "syscall/openat2.h"

static int failures;

static void check(const char *name, uint64_t flags, uint64_t mode, uint64_t resolve,
		  uint64_t size, bool tail_is_zero, int want)
{
	struct openat2_how how = { flags, mode, resolve };
	int got = openat2_check_how(&how, size, tail_is_zero);

	if (got != want) {
		printf("FAIL %-36s got %d, want %d\n", name, got, want);
		failures++;
	} else
		printf("ok   %-36s %d\n", name, got);
}

int main(void)
{
	const uint64_t S = OPENAT2_HOW_SIZE_VER0;

	/* struct size, as copy_struct_from_user() */
	check("size 0", 0, 0, 0, 0, true, -EINVAL);
	check("size 23", 0, 0, 0, 23, true, -EINVAL);
	check("size 24", 0, 0, 0, S, true, 0);
	check("size 32, zero tail", 0, 0, 0, 32, true, 0);
	check("size 32, non-zero tail", 0, 0, 0, 32, false, -E2BIG);
	check("size 4096", 0, 0, 0, 4096, true, 0);
	check("size 4097", 0, 0, 0, 4097, true, -E2BIG);
	check("size checked before flags", 1ULL << 40, 0, 0x40, 16, true, -EINVAL);

	/* flags, mode, resolve, as build_open_flags() */
	check("flags above 32 bits", 1ULL << 32, 0, 0, S, true, -EINVAL);
	check("unknown resolve bit 0x40", 0, 0, 0x40, S, true, -EINVAL);
	check("unknown resolve bit 63", 0, 0, 1ULL << 63, S, true, -EINVAL);
	check("BENEATH|IN_ROOT", 0, 0, OPENAT2_RESOLVE_BENEATH | OPENAT2_RESOLVE_IN_ROOT, S, true, -EINVAL);
	check("mode without O_CREAT", O_RDONLY, 0644, 0, S, true, -EINVAL);
	check("mode with O_CREAT", O_CREAT | O_WRONLY, 0644, 0, S, true, 0);
	check("mode 07777 with O_CREAT", O_CREAT | O_WRONLY, 07777, 0, S, true, 0);
	check("mode above 07777", O_CREAT | O_WRONLY, 010000, 0, S, true, -EINVAL);
	check("mode with O_TMPFILE", __O_TMPFILE | O_DIRECTORY | O_RDWR, 0600, 0, S, true, 0);
	check("EINVAL before EAGAIN", O_RDONLY, 0644, OPENAT2_RESOLVE_CACHED, S, true, -EINVAL);

	/* what proot honours, refuses, or walks */
	check("no resolve: openat", O_RDONLY, 0, 0, S, true, 0);
	check("CACHED: EAGAIN", O_RDONLY, 0, OPENAT2_RESOLVE_CACHED, S, true, -EAGAIN);
	check("CACHED|BENEATH: EAGAIN", O_RDONLY, 0, OPENAT2_RESOLVE_CACHED | OPENAT2_RESOLVE_BENEATH, S, true, -EAGAIN);
	check("IN_ROOT: walked", O_RDONLY, 0, OPENAT2_RESOLVE_IN_ROOT, S, true, 1);
	check("NO_XDEV|IN_ROOT: ENOSYS", O_RDONLY, 0, OPENAT2_RESOLVE_NO_XDEV | OPENAT2_RESOLVE_IN_ROOT, S, true, -ENOSYS);
	check("NO_XDEV: ENOSYS", O_RDONLY, 0, OPENAT2_RESOLVE_NO_XDEV, S, true, -ENOSYS);
	check("NO_XDEV|BENEATH: ENOSYS", O_RDONLY, 0, OPENAT2_RESOLVE_NO_XDEV | OPENAT2_RESOLVE_BENEATH, S, true, -ENOSYS);
	check("BENEATH: walk", O_RDONLY, 0, OPENAT2_RESOLVE_BENEATH, S, true, 1);
	check("NO_SYMLINKS: walk", O_RDONLY, 0, OPENAT2_RESOLVE_NO_SYMLINKS, S, true, 1);
	check("NO_MAGICLINKS: walk", O_RDONLY, 0, OPENAT2_RESOLVE_NO_MAGICLINKS, S, true, 1);
	check("BENEATH|NO_SYMLINKS|NO_MAGICLINKS", O_RDONLY, 0, OPENAT2_RESOLVE_BENEATH | OPENAT2_RESOLVE_NO_SYMLINKS | OPENAT2_RESOLVE_NO_MAGICLINKS, S, true, 1);
	check("tar's call", O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC, 0, OPENAT2_RESOLVE_BENEATH, S, true, 1);

	printf("%d failure(s)\n", failures);
	return failures ? 1 : 0;
}
