/*
 * unix-dgram <dir>: datagrams sent to a socket's path without connect(2)
 * first, as sd_notify(3) does (Selkie #359).  <dir> is an empty directory.
 *
 * Each case sends one message with sendto(2) and one with sendmsg(2) and
 * reads both back: an absolute path, a relative one, one through a symbolic
 * link, an abstract name, and a connected socket with no address.  A missing
 * socket gives ENOENT.  The caller's address and header must come back
 * unchanged, and a file descriptor sent along must arrive.
 *
 * unix-dgram --at <path> only sends, twice, to a socket that is there already.
 * unix-dgram --host <dir> <command...> makes that socket, <dir>/notify, outside
 * the guest, runs the command and checks that every message came.  <dir> may
 * be too long for sun_path, as a guest's directories on Android can be.
 */
#include <errno.h>
#include <fcntl.h>
#include <stddef.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <unistd.h>

static int failures;

static void check(int ok, const char *name, const char *what)
{
	printf("%s %s: %s", ok ? "ok  " : "FAIL", name, what);
	if (!ok) {
		printf(" (%s)", strerror(errno));
		failures++;
	}
	printf("\n");
}

static socklen_t address_of(struct sockaddr_un *address, const char *path, size_t length)
{
	memset(address, 0, sizeof(*address));
	address->sun_family = AF_UNIX;
	memcpy(address->sun_path, path, length);
	return offsetof(struct sockaddr_un, sun_path) + length;
}

static ssize_t send_header(int fd, struct sockaddr_un *address, socklen_t length, const char *text, int pass)
{
	char control[CMSG_SPACE(sizeof(int))] = { 0 };
	struct iovec iov = { (void *) text, strlen(text) };
	struct msghdr header = { 0 }, before;
	struct sockaddr_un copy;
	ssize_t sent;

	if (address != NULL)
		copy = *address;
	header.msg_name = address;
	header.msg_namelen = length;
	header.msg_iov = &iov;
	header.msg_iovlen = 1;
	if (pass >= 0) {
		struct cmsghdr *cmsg = (struct cmsghdr *) control;
		header.msg_control = control;
		header.msg_controllen = sizeof(control);
		cmsg->cmsg_level = SOL_SOCKET;
		cmsg->cmsg_type = SCM_RIGHTS;
		cmsg->cmsg_len = CMSG_LEN(sizeof(int));
		memcpy(CMSG_DATA(cmsg), &pass, sizeof(int));
	}
	before = header;
	sent = sendmsg(fd, &header, MSG_NOSIGNAL);
	if (sent >= 0 && (memcmp(&before, &header, sizeof(header)) != 0
	    || (address != NULL && memcmp(&copy, address, sizeof(copy)) != 0))) {
		errno = EILSEQ;
		return -1;
	}
	return sent;
}

/* Reads one message and says whether it is @text, with a working descriptor when @passed.  */
static int received(int fd, const char *text, int passed)
{
	char data[64], control[CMSG_SPACE(sizeof(int))] = { 0 };
	struct iovec iov = { data, sizeof(data) };
	struct msghdr header = { 0 };
	ssize_t length;

	header.msg_iov = &iov;
	header.msg_iovlen = 1;
	header.msg_control = control;
	header.msg_controllen = sizeof(control);
	length = recvmsg(fd, &header, MSG_DONTWAIT);
	if (length != (ssize_t) strlen(text) || memcmp(data, text, length) != 0)
		return 0;
	if (passed) {
		struct cmsghdr *cmsg = CMSG_FIRSTHDR(&header);
		struct stat st;
		int got;

		if (cmsg == NULL || cmsg->cmsg_type != SCM_RIGHTS)
			return 0;
		memcpy(&got, CMSG_DATA(cmsg), sizeof(int));
		if (fstat(got, &st) < 0)
			return 0;
		close(got);
	}
	return 1;
}

static void round_trip(const char *name, int server, struct sockaddr_un *address, socklen_t length)
{
	int client = socket(AF_UNIX, SOCK_DGRAM | SOCK_CLOEXEC, 0);

	check(sendto(client, "to", 2, MSG_NOSIGNAL, (struct sockaddr *) address, length) == 2
		&& received(server, "to", 0), name, "sendto");
	check(send_header(client, address, length, "READY=1", -1) == 7
		&& received(server, "READY=1", 0), name, "sendmsg");
	check(send_header(client, address, length, "FDSTORE=1", client) == 9
		&& received(server, "FDSTORE=1", 1), name, "sendmsg with a descriptor");
	close(client);
}

static int send_at(const char *path)
{
	struct sockaddr_un address;
	socklen_t length = address_of(&address, path, strlen(path) + 1);
	int client = socket(AF_UNIX, SOCK_DGRAM, 0);
	int i;

	for (i = 0; i < 2; i++) {
		check(sendto(client, "to", 2, 0, (struct sockaddr *) &address, length) == 2, path, "sendto");
		check(send_header(client, &address, length, "READY=1", -1) == 7, path, "sendmsg");
	}
	check(connect(client, (struct sockaddr *) &address, length) == 0, path, "connect");
	check(send(client, "on", 2, 0) == 2, path, "send");
	return failures != 0;
}

static int host(const char *dir, char **command)
{
	struct sockaddr_un address;
	socklen_t length = address_of(&address, "notify", sizeof("notify"));
	int server = socket(AF_UNIX, SOCK_DGRAM | SOCK_CLOEXEC, 0);
	int here = open(".", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
	int status = 0;
	pid_t child;

	/* A relative name, since the whole path may not fit.  */
	check(chdir(dir) == 0 && bind(server, (struct sockaddr *) &address, length) == 0
		&& fchdir(here) == 0, "host", "bind");
	child = fork();
	if (child == 0) {
		execv(command[0], command);
		_exit(127);
	}
	waitpid(child, &status, 0);
	check(WIFEXITED(status) && WEXITSTATUS(status) == 0, "host", "the guest's side passed");
	check(received(server, "to", 0) && received(server, "READY=1", 0)
		&& received(server, "to", 0) && received(server, "READY=1", 0)
		&& received(server, "on", 0), "host", "every message came");
	return failures != 0;
}

int main(int argc, char **argv)
{
	struct sockaddr_un address;
	socklen_t length;
	int server, client;

	if (argc == 3 && strcmp(argv[1], "--at") == 0)
		return send_at(argv[2]);
	if (argc > 3 && strcmp(argv[1], "--host") == 0)
		return host(argv[2], argv + 3);
	if (argc != 2 || chdir(argv[1]) != 0) {
		fprintf(stderr, "usage: %s <dir> | --at <socket> | --host <dir> <command...>\n", argv[0]);
		return 2;
	}

	char path[128];
	snprintf(path, sizeof(path), "%s/notify", argv[1]);
	if (strlen(path) >= sizeof(address.sun_path))
		strcpy(path, "notify");
	server = socket(AF_UNIX, SOCK_DGRAM, 0);
	length = address_of(&address, path, strlen(path) + 1);
	check(bind(server, (struct sockaddr *) &address, length) == 0, "absolute", "bind");
	round_trip("absolute", server, &address, length);
	round_trip("absolute, no NUL in the length", server, &address, length - 1);

	length = address_of(&address, "notify", sizeof("notify"));
	round_trip("relative", server, &address, length);

	check(symlink("notify", "link") == 0, "link", "symlink");
	length = address_of(&address, "link", sizeof("link"));
	round_trip("link", server, &address, length);

	client = socket(AF_UNIX, SOCK_DGRAM, 0);
	length = address_of(&address, "missing", sizeof("missing"));
	check(sendto(client, "to", 2, 0, (struct sockaddr *) &address, length) < 0 && errno == ENOENT,
		"missing", "sendto gives ENOENT");
	check(send_header(client, &address, length, "x", -1) < 0 && errno == ENOENT,
		"missing", "sendmsg gives ENOENT");

	length = address_of(&address, "notify", sizeof("notify"));
	check(connect(client, (struct sockaddr *) &address, length) == 0, "connected", "connect");
	check(send(client, "on", 2, 0) == 2 && received(server, "on", 0), "connected", "send");
	check(send_header(client, NULL, 0, "header", -1) == 6 && received(server, "header", 0),
		"connected", "sendmsg");
	close(client);
	close(server);

	char name[64];
	int size = snprintf(name, sizeof(name), "%cselkie-dgram-%d", '\0', getpid());
	server = socket(AF_UNIX, SOCK_DGRAM, 0);
	length = address_of(&address, name, size);
	check(bind(server, (struct sockaddr *) &address, length) == 0, "abstract", "bind");
	round_trip("abstract", server, &address, length);
	close(server);

	return failures != 0;
}
