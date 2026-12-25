/* Opens a NETLINK_KOBJECT_UEVENT socket the way libudev's monitor does: options, bind to a group,
 * getsockname, and a read that finds nothing. Android refuses the socket to apps; proot stands in. */
#include <errno.h>
#include <poll.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/wait.h>
#include <unistd.h>
#include <linux/filter.h>
#include <linux/netlink.h>

static int failed;

static void check(const char *what, int ok) {
    printf("%s: %s\n", what, ok ? "ok" : "FAIL");
    if (!ok) { perror(what); failed = 1; }
}

int main(void) {
    /* udev's group. The kernel's own, 1, would see this machine's real events. */
    struct sockaddr_nl addr = { .nl_family = AF_NETLINK, .nl_groups = 2 }, got;
    socklen_t len = sizeof(got);
    struct sock_filter pass[] = { BPF_STMT(BPF_RET | BPF_K, 0xffffffff) };
    struct sock_fprog prog = { .len = 1, .filter = pass };
    int one = 1, size = 128 * 1024;
    char buf[64];

    int fd = socket(AF_NETLINK, SOCK_RAW | SOCK_CLOEXEC | SOCK_NONBLOCK, NETLINK_KOBJECT_UEVENT);
    check("socket", fd >= 0);
    if (fd < 0) return 1;
    check("SO_PASSCRED", setsockopt(fd, SOL_SOCKET, SO_PASSCRED, &one, sizeof(one)) == 0);
    check("SO_RCVBUF", setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &size, sizeof(size)) == 0);
    check("SO_ATTACH_FILTER", setsockopt(fd, SOL_SOCKET, SO_ATTACH_FILTER, &prog, sizeof(prog)) == 0);
    check("bind", bind(fd, (struct sockaddr *) &addr, sizeof(addr)) == 0);
    memset(&got, 0xff, sizeof(got));
    check("getsockname", getsockname(fd, (struct sockaddr *) &got, &len) == 0 && len == sizeof(got)
        && got.nl_family == AF_NETLINK && got.nl_pid != 0 && got.nl_groups == 2);

    struct pollfd p = { .fd = fd, .events = POLLIN };
    check("poll finds nothing", poll(&p, 1, 50) == 0);
    check("recv finds nothing", recv(fd, buf, sizeof(buf), 0) == -1 && errno == EAGAIN);

    /* A second monitor, in a child that inherited the first. */
    pid_t child = fork();
    if (child == 0) {
        int other = socket(AF_NETLINK, SOCK_DGRAM, NETLINK_KOBJECT_UEVENT);
        len = sizeof(got);
        _exit(other >= 0 && bind(other, (struct sockaddr *) &addr, sizeof(addr)) == 0
            && getsockname(fd, (struct sockaddr *) &got, &len) == 0 && got.nl_groups == 2 ? 0 : 1);
    }
    int st = -1;
    check("in a child", waitpid(child, &st, 0) == child && st == 0);
    close(fd);
    return failed;
}
