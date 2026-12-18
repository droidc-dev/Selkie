/*
 * fail-log: a call that works, then one the seccomp policy refuses with
 * SIGSYS (run under "android-seccomp --io-setup-trap").  tests/run.sh
 * checks that PROOT_FAIL_LOG names the refused call and not the one before
 * it, which is the last call PRoot stopped at.  With an argument it is run
 * without the trap, for the "<log>.every" switch.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <sys/syscall.h>
#include <unistd.h>

int main(int argc, char **argv)
{
	char target[256];
	long r;

	(void) argv;

	r = readlinkat(AT_FDCWD, "/proc/self/fd/0", target, sizeof(target) - 1);
	if (r < 0) {
		perror("readlinkat");
		return 1;
	}
	r = syscall(SYS_io_setup, 0x1234, 0);
	if (argc > 1) {
		/* Without the trap: the kernel's own refusal, of a call PRoot
		 * does not translate.  */
		printf("%s io_setup fails by itself (errno %d)\n", r == -1 ? "ok  " : "FAIL", errno);
		return r != -1;
	}
	if (r != -1 || errno != ENOSYS) {
		printf("FAIL io_setup under the trap: %ld errno %d, want ENOSYS\n", r, errno);
		return 1;
	}
	printf("ok   io_setup refused with ENOSYS\n");
	return 0;
}
