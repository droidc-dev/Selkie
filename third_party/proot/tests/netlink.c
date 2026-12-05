/* NETLINK_ROUTE interface dumps, for Selkie #14.  Run natively (the
 * kernel is the reference), then under proot with
 * PROOT_NETLINK=emulate; run.sh compares the sorted outputs.  Prints
 * what glibc's getifaddrs(3) and if_nameindex(3) see, then talks
 * netlink directly the ways musl, iproute2 and Go do.
 *
 * SPDX-License-Identifier: GPL-2.0-or-later
 */
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <errno.h>
#include <ifaddrs.h>
#include <net/if.h>
#include <netpacket/packet.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/uio.h>
#include <sys/wait.h>
#include <unistd.h>
#include <linux/netlink.h>
#include <linux/rtnetlink.h>

static int failures;

static void fail(const char *what)
{
	printf("FAIL %s: %s\n", what, strerror(errno));
	failures++;
}

static void print_address(const char *prefix, const struct sockaddr *address)
{
	char text[INET6_ADDRSTRLEN] = "-";

	if (address == NULL) {
		printf(" %s=none", prefix);
		return;
	}

	if (address->sa_family == AF_INET)
		inet_ntop(AF_INET, &((const struct sockaddr_in *) address)->sin_addr, text, sizeof(text));
	else if (address->sa_family == AF_INET6)
		inet_ntop(AF_INET6, &((const struct sockaddr_in6 *) address)->sin6_addr, text, sizeof(text));
	else if (address->sa_family == AF_PACKET) {
		const struct sockaddr_ll *ll = (const struct sockaddr_ll *) address;
		char *cursor = text;
		for (int i = 0; i < ll->sll_halen && i < 8; i++)
			cursor += sprintf(cursor, i == 0 ? "%02x" : ":%02x", ll->sll_addr[i]);
	}
	printf(" %s=%s", prefix, text);
}

static void glibc(void)
{
	struct if_nameindex *names;
	struct ifaddrs *list, *ifa;

	if (getifaddrs(&list) < 0) {
		fail("getifaddrs");
		return;
	}
	for (ifa = list; ifa != NULL; ifa = ifa->ifa_next) {
		int family = ifa->ifa_addr != NULL ? ifa->ifa_addr->sa_family : -1;
		printf("getifaddrs %s family=%d flags=%#x", ifa->ifa_name, family, ifa->ifa_flags & 0xffff);
		print_address("addr", ifa->ifa_addr);
		if (family == AF_INET || family == AF_INET6)
			print_address("mask", ifa->ifa_netmask);
		if (family == AF_INET && (ifa->ifa_flags & IFF_BROADCAST) != 0)
			print_address("brd", ifa->ifa_broadaddr);
		printf("\n");
	}
	freeifaddrs(list);

	names = if_nameindex();
	if (names == NULL) {
		fail("if_nameindex");
		return;
	}
	for (size_t i = 0; names[i].if_index != 0; i++) {
		printf("if_nameindex %u %s\n", names[i].if_index, names[i].if_name);
		if (if_nametoindex(names[i].if_name) != names[i].if_index)
			fail("if_nametoindex");
	}
	if_freenameindex(names);
}

struct dump {
	struct nlmsghdr header;
	struct rtgenmsg message;
};

/* Read the answer to @seq: print a summary of each message.  musl
 * reads with MSG_DONTWAIT right after send(2), so the answer must be
 * queued by then.  */
static void receive(int fd, const char *how, uint32_t seq, uint32_t portid, int check_sender)
{
	static char buffer[65536];
	size_t links = 0, addresses = 0;
	int done = 0;

	while (!done) {
		struct sockaddr_nl sender;
		struct iovec iov = { buffer, sizeof(buffer) };
		struct msghdr message = { &sender, sizeof(sender), &iov, 1, NULL, 0, 0 };
		struct nlmsghdr *h;
		ssize_t length;

		memset(&sender, 0xa5, sizeof(sender));
		length = recvmsg(fd, &message, MSG_DONTWAIT);
		if (length < 0) {
			fail(how);
			return;
		}
		if ((message.msg_flags & MSG_TRUNC) != 0) {
			errno = EMSGSIZE;
			fail(how);
			return;
		}

		/* iproute2 and glibc drop answers that are not from
		 * the kernel.  */
		if (check_sender && (message.msg_namelen != sizeof(sender) || sender.nl_pid != 0)) {
			printf("FAIL %s: sender namelen=%u pid=%u\n", how, message.msg_namelen, sender.nl_pid);
			failures++;
		}

		for (h = (struct nlmsghdr *) buffer; NLMSG_OK(h, (size_t) length); h = NLMSG_NEXT(h, length)) {
			if (h->nlmsg_seq != seq || (portid != 0 && h->nlmsg_pid != portid)) {
				printf("FAIL %s: seq=%u pid=%u\n", how, h->nlmsg_seq, h->nlmsg_pid);
				failures++;
			}
			if (h->nlmsg_type == NLMSG_DONE || h->nlmsg_type == NLMSG_ERROR) {
				if (h->nlmsg_type == NLMSG_ERROR)
					printf("%s error=%d\n", how, ((struct nlmsgerr *) NLMSG_DATA(h))->error);
				done = 1;
				break;
			}
			if (h->nlmsg_type == RTM_NEWLINK)
				links++;
			else if (h->nlmsg_type == RTM_NEWADDR)
				addresses++;
		}
	}

	if (links != 0 || addresses != 0)
		printf("%s links=%zu addresses=%zu\n", how, links, addresses);
}

/* musl: no bind(2), send(2), recv(2) with MSG_DONTWAIT.  */
static void musl_style(void)
{
	struct dump request = { { sizeof(request), RTM_GETLINK, NLM_F_REQUEST | NLM_F_DUMP, 1, 0 }, { AF_UNSPEC } };
	int fd = socket(AF_NETLINK, SOCK_RAW | SOCK_CLOEXEC, NETLINK_ROUTE);

	if (fd < 0) {
		fail("musl socket");
		return;
	}
	if (send(fd, &request, sizeof(request), 0) != sizeof(request))
		fail("musl send");
	else
		receive(fd, "musl getlink", 1, 0, 0);

	request.header.nlmsg_type = RTM_GETADDR;
	request.header.nlmsg_seq = 2;
	if (send(fd, &request, sizeof(request), 0) != sizeof(request))
		fail("musl send");
	else
		receive(fd, "musl getaddr", 2, 0, 0);
	close(fd);
}

/* iproute2 and Go: bind(2), getsockname(2), then sendmsg(2) or
 * sendto(2) to the kernel's address.  */
static void bound(void)
{
	struct sockaddr_nl local = { .nl_family = AF_NETLINK }, kernel = { .nl_family = AF_NETLINK };
	struct dump request = { { sizeof(request), RTM_GETADDR, NLM_F_REQUEST | NLM_F_DUMP, 3, 0 }, { AF_INET } };
	struct iovec iov = { &request, sizeof(request) };
	struct msghdr message = { &kernel, sizeof(kernel), &iov, 1, NULL, 0, 0 };
	socklen_t length = sizeof(local);
	int fd = socket(AF_NETLINK, SOCK_RAW | SOCK_CLOEXEC, NETLINK_ROUTE);
	int status;

	if (fd < 0) {
		fail("bound socket");
		return;
	}
	if (bind(fd, (struct sockaddr *) &local, sizeof(local)) < 0)
		fail("bind");
	if (getsockname(fd, (struct sockaddr *) &local, &length) < 0)
		fail("getsockname");
	if (length != sizeof(local) || local.nl_family != AF_NETLINK || local.nl_pid == 0) {
		printf("FAIL getsockname: length=%u family=%d pid=%u\n", length, local.nl_family, local.nl_pid);
		failures++;
	}

	if (sendmsg(fd, &message, 0) != sizeof(request))
		fail("sendmsg");
	else
		receive(fd, "sendmsg getaddr inet", 3, local.nl_pid, 1);

	request.header.nlmsg_seq = 4;
	request.message.rtgen_family = AF_INET6;
	if (sendto(fd, &request, sizeof(request), 0, (struct sockaddr *) &kernel, sizeof(kernel)) != sizeof(request))
		fail("sendto");
	else
		receive(fd, "sendto getaddr inet6", 4, local.nl_pid, 1);

	/* Changing an interface needs CAP_NET_ADMIN.  */
	request.header.nlmsg_type = RTM_NEWLINK;
	request.header.nlmsg_flags = NLM_F_REQUEST | NLM_F_ACK;
	request.header.nlmsg_seq = 5;
	if (sendto(fd, &request, sizeof(request), 0, (struct sockaddr *) &kernel, sizeof(kernel)) != sizeof(request))
		fail("sendto newlink");
	else
		receive(fd, "newlink", 5, local.nl_pid, 1);

	/* Forked children share the socket.  */
	if (fork() == 0) {
		request.header.nlmsg_type = RTM_GETLINK;
		request.header.nlmsg_flags = NLM_F_REQUEST | NLM_F_DUMP;
		request.header.nlmsg_seq = 6;
		if (send(fd, &request, sizeof(request), 0) != sizeof(request))
			fail("child send");
		else
			receive(fd, "child getlink", 6, local.nl_pid, 1);
		fflush(stdout);
		_exit(failures != 0);
	}
	if (wait(&status) < 0)
		fail("wait");
	else if (!WIFEXITED(status) || WEXITSTATUS(status) != 0) {
		printf("FAIL child getlink: status %#x\n", status);
		failures++;
	}
	close(fd);
}

int main(void)
{
	setvbuf(stdout, NULL, _IOLBF, 0);
	glibc();
	musl_style();
	bound();
	return failures != 0;
}
