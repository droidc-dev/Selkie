/* Unit test of the NETLINK_ROUTE answers (src/extension/netlink/rtnl.c,
 * from patches/0005-netlink-route-emulation.patch): the parsing of
 * /proc/net/dev and /proc/net/if_inet6, the messages answering each
 * kind of request, and how they are split into datagrams.  Built
 * against the patched source tree by run.sh.
 *
 * SPDX-License-Identifier: GPL-2.0-or-later
 */
#define _GNU_SOURCE
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <net/if.h>
#include <net/if_arp.h>
#include <linux/netlink.h>
#include <linux/rtnetlink.h>
#include <linux/if_addr.h>

#include "extension/netlink/rtnl.h"

static int failures;

#define CHECK(condition) do {						\
		if (!(condition)) {					\
			printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #condition); \
			failures++;					\
		}							\
	} while (0)

#define PORTID 4242

static struct rtnl_link links[] = {
	{ .name = "lo", .index = 1, .flags = IFF_UP | IFF_LOOPBACK | IFF_RUNNING,
	  .mtu = 65536, .txqlen = 1000 },
	{ .name = "wlan0", .index = 3, .flags = IFF_UP | IFF_BROADCAST | IFF_RUNNING | IFF_MULTICAST,
	  .mtu = 1500, .txqlen = 3000, .has_hw = 1, .hwtype = ARPHRD_ETHER,
	  .hw = { 0x02, 0x00, 0x00, 0x12, 0x34, 0x56 } },
	{ .name = "rmnet0", .index = 7, .flags = IFF_POINTOPOINT, .mtu = 1500, .txqlen = 1000 },
};

static struct rtnl_v4 v4s[] = {
	{ .name = "lo", .index = 1, .addr = { 127, 0, 0, 1 }, .mask = { 255, 0, 0, 0 } },
	{ .name = "wlan0", .index = 3, .addr = { 10, 20, 242, 27 }, .mask = { 255, 255, 255, 0 },
	  .has_other = 1, .other = { 10, 20, 242, 255 } },
};

static struct rtnl_v6 v6s[] = {
	{ .name = "lo", .index = 1, .addr = { [15] = 1 }, .prefix = 128, .scope = 0x10,
	  .flags = IFA_F_PERMANENT },
	{ .name = "wlan0", .index = 3, .addr = { 0xfe, 0x80, [15] = 0x56 }, .prefix = 64, .scope = 0x20,
	  .flags = IFA_F_PERMANENT },
};

static const struct rtnl_ifs ifs = { links, 3, v4s, 2, v6s, 2 };

struct request {
	struct nlmsghdr header;
	union {
		struct ifinfomsg link;
		struct ifaddrmsg addr;
		struct rtgenmsg gen;
	};
	struct rtattr attr;
	char name[IFNAMSIZ];
};

static struct request request(uint16_t type, uint16_t flags, uint32_t seq, size_t body)
{
	struct request r;

	memset(&r, 0, sizeof(r));
	r.header.nlmsg_len = (uint32_t) NLMSG_LENGTH(body);
	r.header.nlmsg_type = type;
	r.header.nlmsg_flags = flags;
	r.header.nlmsg_seq = seq;
	return r;
}

/* Answer @r and return the messages in @out.  */
static size_t answer(const void *r, size_t len, struct nlmsghdr **messages, struct rtnl_buf *out)
{
	struct nlmsghdr *h;
	size_t count = 0;
	int length;

	free(out->data);
	memset(out, 0, sizeof(*out));
	CHECK(rtnl_answer(&ifs, r, len, PORTID, out) == 0);

	length = (int) out->len;
	for (h = (struct nlmsghdr *) out->data; NLMSG_OK(h, (unsigned int) length); h = NLMSG_NEXT(h, length)) {
		CHECK(h->nlmsg_pid == PORTID);
		if (count < 16)
			messages[count] = h;
		count++;
	}
	CHECK(length == 0);
	return count;
}

static const struct rtattr *attr(const struct nlmsghdr *h, size_t body, uint16_t type)
{
	const struct rtattr *a = (const struct rtattr *) ((const char *) NLMSG_DATA(h) + NLMSG_ALIGN(body));
	int length = (int) h->nlmsg_len - (int) NLMSG_LENGTH(NLMSG_ALIGN(body));

	for (; RTA_OK(a, length); a = RTA_NEXT(a, length)) {
		if (a->rta_type == type)
			return a;
	}
	return NULL;
}

static int error_of(const struct nlmsghdr *h)
{
	return ((const struct nlmsgerr *) NLMSG_DATA(h))->error;
}

static void test_parsers(void)
{
	static const char dev[] =
		"Inter-|   Receive                  |  Transmit\n"
		" face |bytes    packets errs drop|bytes    packets\n"
		"    lo: 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16\n"
		"wlan0: 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16\n"
		"  lo: duplicate\n"
		"a-very-long-interface-name: too long\n"
		"rmnet_data0:1 2 3";
	static const char inet6[] =
		"00000000000000000000000000000001 01 80 10 80       lo\n"
		"fe800000000000000000000000123456 03 40 20 80    wlan0\n"
		"garbage line\n"
		"20010db8000000000000000000000001 0c 40 00 00 rmnet_data0";
	char (*names)[IFNAMSIZ] = NULL;
	struct rtnl_ifs parsed;
	int count;

	count = rtnl_parse_proc_net_dev(&names, 0, dev);
	CHECK(count == 3);
	if (count == 3) {
		CHECK(strcmp(names[0], "lo") == 0);
		CHECK(strcmp(names[1], "wlan0") == 0);
		CHECK(strcmp(names[2], "rmnet_data0") == 0);
	}
	free(names);

	memset(&parsed, 0, sizeof(parsed));
	CHECK(rtnl_parse_if_inet6(&parsed, inet6) == 0);
	CHECK(parsed.nv6 == 3);
	if (parsed.nv6 == 3) {
		CHECK(strcmp(parsed.v6[0].name, "lo") == 0 && parsed.v6[0].index == 1);
		CHECK(parsed.v6[0].addr[15] == 1 && parsed.v6[0].prefix == 128 && parsed.v6[0].scope == 0x10);
		CHECK(parsed.v6[1].addr[0] == 0xfe && parsed.v6[1].addr[13] == 0x12 && parsed.v6[1].prefix == 64);
		CHECK(parsed.v6[1].flags == IFA_F_PERMANENT);
		CHECK(strcmp(parsed.v6[2].name, "rmnet_data0") == 0 && parsed.v6[2].index == 12);
	}
	rtnl_free(&parsed);
}

static void test_link_dump(void)
{
	struct request r = request(RTM_GETLINK, NLM_F_REQUEST | NLM_F_DUMP, 11, sizeof(struct ifinfomsg));
	struct rtnl_buf out = { 0 };
	struct nlmsghdr *m[16];
	const struct ifinfomsg *info;
	const struct rtattr *a;
	size_t count;

	CHECK(rtnl_needs_ifs(&r, r.header.nlmsg_len));
	count = answer(&r, r.header.nlmsg_len, m, &out);
	CHECK(count == 4);
	if (count != 4)
		goto end;

	for (size_t i = 0; i < 4; i++) {
		CHECK(m[i]->nlmsg_seq == 11);
		CHECK((m[i]->nlmsg_flags & NLM_F_MULTI) != 0);
		CHECK(m[i]->nlmsg_type == (i < 3 ? RTM_NEWLINK : NLMSG_DONE));
	}

	info = NLMSG_DATA(m[0]);
	CHECK(info->ifi_index == 1 && info->ifi_type == ARPHRD_LOOPBACK);
	CHECK((info->ifi_flags & 0x10000) != 0); /* IFF_LOWER_UP */
	a = attr(m[0], sizeof(*info), IFLA_IFNAME);
	CHECK(a != NULL && strcmp(RTA_DATA(a), "lo") == 0);
	a = attr(m[0], sizeof(*info), IFLA_MTU);
	CHECK(a != NULL && *(uint32_t *) RTA_DATA(a) == 65536);
	a = attr(m[0], sizeof(*info), IFLA_OPERSTATE);
	CHECK(a != NULL && *(uint8_t *) RTA_DATA(a) == 0); /* IF_OPER_UNKNOWN */
	a = attr(m[0], sizeof(*info), IFLA_ADDRESS);
	CHECK(a != NULL && RTA_PAYLOAD(a) == 6);

	info = NLMSG_DATA(m[1]);
	CHECK(info->ifi_index == 3 && info->ifi_type == ARPHRD_ETHER);
	a = attr(m[1], sizeof(*info), IFLA_ADDRESS);
	CHECK(a != NULL && RTA_PAYLOAD(a) == 6 && ((uint8_t *) RTA_DATA(a))[5] == 0x56);
	a = attr(m[1], sizeof(*info), IFLA_BROADCAST);
	CHECK(a != NULL && ((uint8_t *) RTA_DATA(a))[0] == 0xff);
	a = attr(m[1], sizeof(*info), IFLA_TXQLEN);
	CHECK(a != NULL && *(uint32_t *) RTA_DATA(a) == 3000);
	a = attr(m[1], sizeof(*info), IFLA_OPERSTATE);
	CHECK(a != NULL && *(uint8_t *) RTA_DATA(a) == 6); /* IF_OPER_UP */

	info = NLMSG_DATA(m[2]);
	CHECK(info->ifi_index == 7 && info->ifi_type == ARPHRD_NONE);
	CHECK((info->ifi_flags & 0x10000) == 0);
	CHECK(attr(m[2], sizeof(*info), IFLA_ADDRESS) == NULL);
	a = attr(m[2], sizeof(*info), IFLA_OPERSTATE);
	CHECK(a != NULL && *(uint8_t *) RTA_DATA(a) == 2); /* IF_OPER_DOWN */

	/* The size of glibc's and Go's receive buffers.  */
	CHECK(rtnl_next_datagram(&out, 0, 4096) == out.len);
	CHECK(rtnl_next_datagram(&out, 0, 1) == NLMSG_ALIGN(m[0]->nlmsg_len));
	CHECK(rtnl_next_datagram(&out, NLMSG_ALIGN(m[0]->nlmsg_len), NLMSG_ALIGN(m[1]->nlmsg_len) + 4)
	      == NLMSG_ALIGN(m[1]->nlmsg_len));
	CHECK(rtnl_next_datagram(&out, out.len, 4096) == 0);
end:
	free(out.data);
}

static void test_addr_dump(void)
{
	struct request r = request(RTM_GETADDR, NLM_F_REQUEST | NLM_F_DUMP, 12, sizeof(struct ifaddrmsg));
	struct rtnl_buf out = { 0 };
	struct nlmsghdr *m[16];
	const struct ifaddrmsg *addr;
	const struct rtattr *a;
	size_t count;

	count = answer(&r, r.header.nlmsg_len, m, &out);
	CHECK(count == 5);
	if (count != 5)
		goto end;

	addr = NLMSG_DATA(m[1]);
	CHECK(m[1]->nlmsg_type == RTM_NEWADDR && (m[1]->nlmsg_flags & NLM_F_MULTI) != 0);
	CHECK(addr->ifa_family == AF_INET && addr->ifa_prefixlen == 24 && addr->ifa_index == 3);
	CHECK(addr->ifa_scope == RT_SCOPE_UNIVERSE);
	a = attr(m[1], sizeof(*addr), IFA_LOCAL);
	CHECK(a != NULL && memcmp(RTA_DATA(a), v4s[1].addr, 4) == 0);
	a = attr(m[1], sizeof(*addr), IFA_ADDRESS);
	CHECK(a != NULL && memcmp(RTA_DATA(a), v4s[1].addr, 4) == 0);
	a = attr(m[1], sizeof(*addr), IFA_BROADCAST);
	CHECK(a != NULL && ((uint8_t *) RTA_DATA(a))[3] == 255);
	a = attr(m[1], sizeof(*addr), IFA_LABEL);
	CHECK(a != NULL && strcmp(RTA_DATA(a), "wlan0") == 0);

	addr = NLMSG_DATA(m[0]);
	CHECK(addr->ifa_prefixlen == 8 && addr->ifa_scope == RT_SCOPE_HOST);
	CHECK(attr(m[0], sizeof(*addr), IFA_BROADCAST) == NULL);

	addr = NLMSG_DATA(m[2]);
	CHECK(addr->ifa_family == AF_INET6 && addr->ifa_prefixlen == 128 && addr->ifa_scope == RT_SCOPE_HOST);
	addr = NLMSG_DATA(m[3]);
	CHECK(addr->ifa_family == AF_INET6 && addr->ifa_scope == RT_SCOPE_LINK && addr->ifa_index == 3);
	a = attr(m[3], sizeof(*addr), IFA_ADDRESS);
	CHECK(a != NULL && RTA_PAYLOAD(a) == 16 && ((uint8_t *) RTA_DATA(a))[0] == 0xfe);
	CHECK(m[4]->nlmsg_type == NLMSG_DONE);

	/* Family filters, also with the old struct rtgenmsg body.  */
	r.addr.ifa_family = AF_INET6;
	CHECK(answer(&r, r.header.nlmsg_len, m, &out) == 3);
	r = request(RTM_GETADDR, NLM_F_REQUEST | NLM_F_DUMP, 13, sizeof(struct rtgenmsg));
	r.gen.rtgen_family = AF_INET;
	CHECK(answer(&r, r.header.nlmsg_len, m, &out) == 3);
	r.gen.rtgen_family = AF_PACKET;
	CHECK(answer(&r, r.header.nlmsg_len, m, &out) == 1);
end:
	free(out.data);
}

static void test_single_requests(void)
{
	struct request r = request(RTM_GETLINK, NLM_F_REQUEST | NLM_F_ACK, 21, sizeof(struct ifinfomsg));
	struct rtnl_buf out = { 0 };
	struct nlmsghdr *m[16];
	size_t count;

	/* By index, with an ack.  */
	r.link.ifi_index = 3;
	count = answer(&r, r.header.nlmsg_len, m, &out);
	CHECK(count == 2);
	if (count == 2) {
		CHECK(m[0]->nlmsg_type == RTM_NEWLINK && (m[0]->nlmsg_flags & NLM_F_MULTI) == 0);
		CHECK(((struct ifinfomsg *) NLMSG_DATA(m[0]))->ifi_index == 3);
		CHECK(m[1]->nlmsg_type == NLMSG_ERROR && error_of(m[1]) == 0);
		CHECK((m[1]->nlmsg_flags & NLM_F_CAPPED) != 0);
		CHECK(m[1]->nlmsg_len == NLMSG_LENGTH(sizeof(struct nlmsgerr)));
	}

	/* By name, without an ack.  */
	r = request(RTM_GETLINK, NLM_F_REQUEST, 22, sizeof(struct ifinfomsg));
	r.attr.rta_type = IFLA_IFNAME;
	r.attr.rta_len = RTA_LENGTH(sizeof("lo"));
	strcpy(r.name, "lo");
	r.header.nlmsg_len = NLMSG_LENGTH(sizeof(struct ifinfomsg)) + RTA_SPACE(sizeof("lo"));
	count = answer(&r, r.header.nlmsg_len, m, &out);
	CHECK(count == 1 && m[0]->nlmsg_type == RTM_NEWLINK);
	CHECK(count == 1 && ((struct ifinfomsg *) NLMSG_DATA(m[0]))->ifi_index == 1);

	/* Unknown interface: the error carries the whole request.  */
	strcpy(r.name, "eth9");
	count = answer(&r, r.header.nlmsg_len, m, &out);
	CHECK(count == 1 && m[0]->nlmsg_type == NLMSG_ERROR && error_of(m[0]) == -ENODEV);
	CHECK(count == 1 && m[0]->nlmsg_seq == 22);
	CHECK(count == 1 && m[0]->nlmsg_len == NLMSG_LENGTH(sizeof(int)) + r.header.nlmsg_len);

	/* Changes need CAP_NET_ADMIN.  */
	r = request(RTM_NEWADDR, NLM_F_REQUEST | NLM_F_CREATE, 23, sizeof(struct ifaddrmsg));
	CHECK(!rtnl_needs_ifs(&r, r.header.nlmsg_len));
	CHECK(answer(&r, r.header.nlmsg_len, m, &out) == 1 && error_of(m[0]) == -EPERM);
	r.header.nlmsg_type = RTM_SETLINK;
	CHECK(answer(&r, r.header.nlmsg_len, m, &out) == 1 && error_of(m[0]) == -EPERM);

	/* Other queries are not emulated.  */
	r = request(RTM_GETROUTE, NLM_F_REQUEST | NLM_F_DUMP, 24, sizeof(struct rtgenmsg));
	CHECK(answer(&r, r.header.nlmsg_len, m, &out) == 1 && error_of(m[0]) == -EOPNOTSUPP);
	r = request(RTM_GETADDR, NLM_F_REQUEST, 25, sizeof(struct ifaddrmsg));
	CHECK(answer(&r, r.header.nlmsg_len, m, &out) == 1 && error_of(m[0]) == -EOPNOTSUPP);

	/* Messages that aren't requests only get an ack, if asked.  */
	r = request(RTM_GETLINK, NLM_F_DUMP, 26, sizeof(struct ifinfomsg));
	CHECK(answer(&r, r.header.nlmsg_len, m, &out) == 0);
	r = request(NLMSG_NOOP, NLM_F_REQUEST | NLM_F_ACK, 27, 0);
	CHECK(answer(&r, r.header.nlmsg_len, m, &out) == 1 && error_of(m[0]) == 0);

	/* A truncated message is ignored, like the kernel does.  */
	r = request(RTM_GETLINK, NLM_F_REQUEST | NLM_F_DUMP, 28, sizeof(struct ifinfomsg));
	CHECK(answer(&r, sizeof(struct nlmsghdr) - 1, m, &out) == 0);

	/* A last message whose length isn't aligned ends the batch, with no
	 * read past it (run.sh builds this test with AddressSanitizer).  */
	{
		struct nlmsghdr *odd = calloc(1, sizeof(struct nlmsghdr) + 1);

		CHECK(odd != NULL);
		odd->nlmsg_len = sizeof(struct nlmsghdr) + 1;
		odd->nlmsg_type = NLMSG_NOOP;
		odd->nlmsg_flags = NLM_F_REQUEST | NLM_F_ACK;
		odd->nlmsg_seq = 29;
		CHECK(rtnl_needs_ifs(odd, odd->nlmsg_len) == 0);
		CHECK(answer(odd, odd->nlmsg_len, m, &out) == 1 && error_of(m[0]) == 0);
		free(odd);
	}

	free(out.data);
}

static void test_batch(void)
{
	struct request r[2];
	struct rtnl_buf out = { 0 };
	struct nlmsghdr *m[16];

	r[0] = request(RTM_GETLINK, NLM_F_REQUEST | NLM_F_DUMP, 31, sizeof(struct ifinfomsg));
	r[1] = request(RTM_GETADDR, NLM_F_REQUEST | NLM_F_DUMP, 32, sizeof(struct ifaddrmsg));
	r[0].header.nlmsg_len = sizeof(r[0]);
	r[1].header.nlmsg_len = sizeof(r[1]);

	CHECK(answer(r, sizeof(r), m, &out) == 9);
	CHECK(m[3]->nlmsg_type == NLMSG_DONE && m[3]->nlmsg_seq == 31);
	CHECK(m[8]->nlmsg_type == NLMSG_DONE && m[8]->nlmsg_seq == 32);
	free(out.data);
}

int main(void)
{
	test_parsers();
	test_link_dump();
	test_addr_dump();
	test_single_requests();
	test_batch();

	if (failures != 0) {
		printf("rtnl-test: %d failure(s)\n", failures);
		return 1;
	}
	printf("rtnl-test: ok\n");
	return 0;
}
