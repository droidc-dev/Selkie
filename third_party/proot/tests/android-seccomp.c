/*
 * android-seccomp <program> [args...]: run <program> under a seccomp
 * filter that answers creat(2) and openat2(2) with SIGSYS, the way
 * Android's seccomp policy for apps does on x86_64 (seen on the API 34
 * emulator), so proot's SIGSYS handling of them is tested on a host.
 * --statx-enosys also makes statx return ENOSYS to exercise its fallback.
 * --statx-trap makes statx raise SIGSYS too, as the app policy does on some
 * Android versions (Selkie #340), so proot's handler for it is tested.
 * --io-setup-trap raises SIGSYS for io_setup(2) instead, a call proot has no
 * answer for, so what it logs for one (PROOT_FAIL_LOG) is tested.
 */
#include <linux/audit.h>
#include <linux/filter.h>
#include <linux/netlink.h>
#include <linux/seccomp.h>
#include <errno.h>
#include <stddef.h>
#include <stdio.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifndef __NR_openat2
#define __NR_openat2 437
#endif
/* arm64 has no creat(2). */
#ifndef __NR_creat
#define __NR_creat __NR_openat2
#endif

int main(int argc, char **argv)
{
	struct sock_filter filter[] = {
		BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
		BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_statx, 0, 1),
		BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | ENOSYS),
		BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_creat, 1, 0),
		BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_openat2, 0, 1),
		BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRAP),
		BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
	};
	struct sock_fprog prog = { sizeof(filter) / sizeof(filter[0]), filter };
	/* What SELinux does on Android: no NETLINK_KOBJECT_UEVENT sockets for apps. */
	struct sock_filter no_uevent[] = {
		BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
		BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_socket, 0, 5),
		BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, args[0])),
		BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, AF_NETLINK, 0, 3),
		BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, args[2])),
		BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, NETLINK_KOBJECT_UEVENT, 0, 1),
		BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | EACCES),
		BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
	};

	if (argc > 1 && strcmp(argv[1], "--statx-enosys") == 0) {
		argc--;
		argv++;
	} else if (argc > 1 && strcmp(argv[1], "--statx-trap") == 0) {
		filter[2].k = SECCOMP_RET_TRAP;
		argc--;
		argv++;
	} else if (argc > 1 && strcmp(argv[1], "--io-setup-trap") == 0) {
		filter[1].k = __NR_io_setup;
		filter[1].jt = 3;
		filter[1].jf = 0;
		filter[2].k = SECCOMP_RET_ALLOW;
		argc--;
		argv++;
	} else if (argc > 1 && strcmp(argv[1], "--no-uevent") == 0) {
		prog.len = sizeof(no_uevent) / sizeof(no_uevent[0]);
		prog.filter = no_uevent;
		argc--;
		argv++;
	} else {
		/* Keep the original Android filter unless the fallback is being tested. */
		filter[1].jt = 1;
		filter[1].jf = 1;
	}
	if (argc < 2) {
		fprintf(stderr, "usage: %s <program> [args...]\n", argv[0]);
		return 2;
	}
	if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0
	    || prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &prog) != 0) {
		perror("seccomp");
		return 1;
	}
	execv(argv[1], argv + 1);
	perror("execv");
	return 1;
}
