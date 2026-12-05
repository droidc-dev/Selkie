#define _GNU_SOURCE
#include <stdio.h>
#include <string.h>
#include <sys/syscall.h>
#include <sys/utsname.h>
#include <unistd.h>

int main(int argc, char **argv)
{
	struct utsname uts;
	char name[sizeof(uts.nodename)];

	if (syscall(SYS_uname, &uts) != 0 || gethostname(name, sizeof(name)) != 0) {
		perror("uname/gethostname");
		return 1;
	}
	if (strcmp(uts.nodename, name) != 0 || (argc > 1 && strcmp(name, argv[1]) != 0)) {
		fprintf(stderr, "unexpected hostname: uname=%s gethostname=%s\n", uts.nodename, name);
		return 1;
	}
	/* The script compares the fields Selkie does not change with the host. */
	printf("%s\n%s\n%s\n%s\n%s\n", uts.sysname, uts.release, uts.version, uts.machine, uts.domainname);
	return 0;
}
