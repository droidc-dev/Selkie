/* Test of the evdev emulation (patches/0010-evdev-emulation.patch).
 *
 *   evdev host <directory> -- <command>...
 *     Plays Selkie: describes a controller in <directory>/event0, listens on
 *     its abstract socket, runs <command> (proot ... /evdev client, with
 *     <directory> bound at /dev/input), sends it events and checks what it
 *     writes back. event1 names a socket nobody listens on and event2 is not a
 *     description.
 *
 *   evdev client
 *     Uses /dev/input/event0 as a program would use a real event device.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <linux/input.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/sysmacros.h>
#include <sys/un.h>
#include <sys/wait.h>

#define EVDEV_UPLOAD 0x7f01
#define EVDEV_LENGTH 0x7f02
#define EVDEV_ERASE  0x7f03

static int failures;

#define CHECK(condition) \
	do { \
		if (!(condition)) { \
			fprintf(stderr, "FAIL %s:%d: %s (errno %d: %s)\n", __FILE__, __LINE__, \
				#condition, errno, strerror(errno)); \
			failures++; \
		} \
	} while (0)

static int has_bit(const unsigned char *bits, int bit)
{
	return (bits[bit / 8] >> (bit % 8)) & 1;
}

static void write_file(const char *directory, const char *name, const char *text)
{
	char path[4096];
	FILE *file;

	snprintf(path, sizeof(path), "%s/%s", directory, name);
	file = fopen(path, "w");
	if (file == NULL || fputs(text, file) < 0 || fclose(file) != 0) {
		perror(path);
		exit(2);
	}
}

static void send_event(int fd, int type, int code, int value)
{
	struct input_event event;

	memset(&event, 0, sizeof(event));
	event.type = (unsigned short) type;
	event.code = (unsigned short) code;
	event.value = value;
	CHECK(write(fd, &event, sizeof(event)) == sizeof(event));
}

static void expect_event(int fd, int type, int code, int value)
{
	struct input_event event;
	struct pollfd pollfd = { .fd = fd, .events = POLLIN };

	memset(&event, 0, sizeof(event));
	if (poll(&pollfd, 1, 10000) != 1 || read(fd, &event, sizeof(event)) != sizeof(event)) {
		fprintf(stderr, "FAIL: no event where %#x %d %d was expected\n", type, code, value);
		failures++;
		return;
	}
	if (event.type != type || event.code != code || event.value != value) {
		fprintf(stderr, "FAIL: event %#x %d %d where %#x %d %d was expected\n",
			event.type, event.code, event.value, type, code, value);
		failures++;
	}
}

static int host(const char *directory, char **command)
{
	char description[1024], name[64];
	struct sockaddr_un address;
	socklen_t length;
	int listener, fd, status;
	pid_t pid;

	snprintf(name, sizeof(name), "selkie-evdev-test-%d", getpid());
	snprintf(description, sizeof(description),
		"selkie-evdev 1\n"
		"socket %s\n"
		"name Test Controller\n"
		"uniq aa:bb:cc\n"
		"id 5 45e b13 509\n"
		"key 304 305 307 308 310 311 314 315 316 317 318\n"
		"abs 0 -32768 32767 16 128 0 0\n"
		"abs 1 -32768 32767 16 128 0 0\n"
		"abs 2 0 1023 0 0 0 0\n"
		"abs 16 -1 1 0 0 0 0\n"
		"ff 80\n"
		"future-key ignored\n", name);
	write_file(directory, "event0", description);
	write_file(directory, "event1", "selkie-evdev 1\nsocket selkie-evdev-test-nobody\nname Gone\n");
	write_file(directory, "event2", "not a description\n");
	write_file(directory, "notes", "a plain file\n");

	memset(&address, 0, sizeof(address));
	address.sun_family = AF_UNIX;
	memcpy(address.sun_path + 1, name, strlen(name));
	length = (socklen_t) (offsetof(struct sockaddr_un, sun_path) + 1 + strlen(name));
	listener = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
	if (listener < 0 || bind(listener, (struct sockaddr *) &address, length) < 0 || listen(listener, 4) < 0) {
		perror("listen");
		return 2;
	}

	pid = fork();
	if (pid == 0) {
		execvp(command[0], command);
		perror(command[0]);
		_exit(127);
	}

	/* The client's first open; a client that fails before it must not leave this waiting.  */
	for (fd = -1; fd < 0;) {
		struct pollfd pollfd = { .fd = listener, .events = POLLIN };

		if (poll(&pollfd, 1, 200) == 1) {
			fd = accept4(listener, NULL, NULL, SOCK_CLOEXEC);
			CHECK(fd >= 0);
			break;
		}
		if (waitpid(pid, &status, WNOHANG) == pid) {
			fprintf(stderr, "FAIL: the client ended without opening the device (status %#x)\n", status);
			return 1;
		}
	}
	send_event(fd, EV_KEY, BTN_SOUTH, 1);
	send_event(fd, EV_ABS, ABS_X, -1234);
	send_event(fd, EV_SYN, SYN_REPORT, 0);

	expect_event(fd, EVDEV_UPLOAD, 0, (int) (0xc000u << 16 | 0x4000u));
	expect_event(fd, EVDEV_LENGTH, 0, 250);
	expect_event(fd, EV_FF, 0, 1);
	/* The same effect, changed.  */
	expect_event(fd, EVDEV_UPLOAD, 0, 0x1000 << 16);
	expect_event(fd, EVDEV_LENGTH, 0, 100);
	/* A second effect, then both erased.  */
	expect_event(fd, EVDEV_UPLOAD, 1, 7);
	expect_event(fd, EVDEV_LENGTH, 1, 0);
	expect_event(fd, EVDEV_ERASE, 0, 0);
	expect_event(fd, EVDEV_ERASE, 1, 0);
	/* Written by a child process of the client, through an inherited descriptor.  */
	expect_event(fd, EV_FF, FF_GAIN, 0x8000);

	if (waitpid(pid, &status, 0) != pid || !WIFEXITED(status) || WEXITSTATUS(status) != 0) {
		fprintf(stderr, "FAIL: the client failed (status %#x)\n", status);
		failures++;
	}
	close(fd);
	close(listener);
	printf("evdev host: %s\n", failures == 0 ? "ok" : "FAILED");
	return failures == 0 ? 0 : 1;
}

static int client(void)
{
	const char *path = "/dev/input/event0";
	unsigned char bits[KEY_MAX / 8 + 1];
	struct input_absinfo absinfo;
	struct input_event event;
	struct ff_effect effect;
	struct input_id id;
	struct statx statx_;
	struct stat stat_;
	struct pollfd pollfd;
	char name[64];
	int fd, other, version, count, status;
	pid_t pid;

	/* The node looks like the kernel's.  */
	CHECK(stat(path, &stat_) == 0 && S_ISCHR(stat_.st_mode) && stat_.st_rdev == makedev(13, 64));
	CHECK(lstat("/dev/input/event1", &stat_) == 0 && S_ISCHR(stat_.st_mode) && stat_.st_rdev == makedev(13, 65));
	CHECK(syscall(SYS_statx, AT_FDCWD, path, 0, STATX_BASIC_STATS, &statx_) == 0
		&& S_ISCHR(statx_.stx_mode) && statx_.stx_rdev_major == 13 && statx_.stx_rdev_minor == 64);
	CHECK(stat("/dev/input/notes", &stat_) == 0 && S_ISREG(stat_.st_mode));
	CHECK(access(path, R_OK | W_OK) == 0);

	/* A device nobody serves, and a file that describes nothing, can't be opened; neither leaks a descriptor.  */
	other = dup(0);
	close(other);
	errno = 0;
	CHECK(open("/dev/input/event1", O_RDWR | O_CLOEXEC) == -1 && errno == ENODEV);
	errno = 0;
	CHECK(open("/dev/input/event2", O_RDONLY) == -1 && errno == ENODEV);
	fd = open("/dev/input/notes", O_RDONLY);
	CHECK(fd == other);
	CHECK(read(fd, name, sizeof(name)) == 13);
	close(fd);

	fd = open(path, O_RDWR | O_NONBLOCK | O_CLOEXEC);
	CHECK(fd >= 0);
	if (fd < 0)
		return 1;
	CHECK(fd == other);
	CHECK((fcntl(fd, F_GETFD) & FD_CLOEXEC) != 0);
	CHECK((fcntl(fd, F_GETFL) & O_NONBLOCK) != 0);
	CHECK(fstat(fd, &stat_) == 0 && S_ISCHR(stat_.st_mode) && stat_.st_rdev == makedev(13, 64));
	CHECK(syscall(SYS_statx, fd, "", AT_EMPTY_PATH, STATX_BASIC_STATS, &statx_) == 0
		&& S_ISCHR(statx_.stx_mode) && statx_.stx_rdev_minor == 64);

	version = 0;
	CHECK(ioctl(fd, EVIOCGVERSION, &version) == 0 && version == EV_VERSION);
	memset(&id, 0, sizeof(id));
	CHECK(ioctl(fd, EVIOCGID, &id) == 0 && id.bustype == BUS_BLUETOOTH && id.vendor == 0x45e
		&& id.product == 0xb13 && id.version == 0x509);
	memset(name, 'x', sizeof(name));
	CHECK(ioctl(fd, EVIOCGNAME(sizeof(name)), name) == (int) sizeof("Test Controller")
		&& strcmp(name, "Test Controller") == 0);
	/* A short buffer gets what fits, as from the kernel.  */
	memset(name, 'x', sizeof(name));
	CHECK(ioctl(fd, EVIOCGNAME(4), name) == 4 && memcmp(name, "Testx", 5) == 0);
	CHECK(ioctl(fd, EVIOCGUNIQ(sizeof(name)), name) == 9 && strcmp(name, "aa:bb:cc") == 0);
	errno = 0;
	CHECK(ioctl(fd, EVIOCGPHYS(sizeof(name)), name) == -1 && errno == ENOENT);

	memset(bits, 0xff, sizeof(bits));
	CHECK(ioctl(fd, EVIOCGBIT(0, sizeof(bits)), bits) == 8);
	CHECK(has_bit(bits, EV_SYN) && has_bit(bits, EV_KEY) && has_bit(bits, EV_ABS) && has_bit(bits, EV_FF)
		&& !has_bit(bits, EV_REL) && !has_bit(bits, EV_LED));
	memset(bits, 0, sizeof(bits));
	CHECK(ioctl(fd, EVIOCGBIT(EV_KEY, sizeof(bits)), bits) == (int) sizeof(bits));
	CHECK(has_bit(bits, BTN_SOUTH) && has_bit(bits, BTN_EAST) && has_bit(bits, BTN_THUMBR)
		&& !has_bit(bits, BTN_C) && !has_bit(bits, KEY_A));
	memset(bits, 0, sizeof(bits));
	CHECK(ioctl(fd, EVIOCGBIT(EV_ABS, sizeof(bits)), bits) == 8);
	CHECK(has_bit(bits, ABS_X) && has_bit(bits, ABS_Y) && has_bit(bits, ABS_Z) && has_bit(bits, ABS_HAT0X)
		&& !has_bit(bits, ABS_RX));
	memset(bits, 0, sizeof(bits));
	CHECK(ioctl(fd, EVIOCGBIT(EV_FF, sizeof(bits)), bits) == 16 && has_bit(bits, FF_RUMBLE)
		&& !has_bit(bits, FF_PERIODIC));
	memset(bits, 0xff, sizeof(bits));
	CHECK(ioctl(fd, EVIOCGBIT(EV_REL, sizeof(bits)), bits) == 8 && bits[0] == 0);
	memset(bits, 0xff, sizeof(bits));
	CHECK(ioctl(fd, EVIOCGKEY(sizeof(bits)), bits) == (int) sizeof(bits) && !has_bit(bits, BTN_SOUTH));
	CHECK(ioctl(fd, EVIOCGPROP(sizeof(bits)), bits) == 8 && bits[0] == 0);

	memset(&absinfo, 0, sizeof(absinfo));
	CHECK(ioctl(fd, EVIOCGABS(ABS_X), &absinfo) == 0 && absinfo.minimum == -32768 && absinfo.maximum == 32767
		&& absinfo.fuzz == 16 && absinfo.flat == 128 && absinfo.value == 0);
	CHECK(ioctl(fd, EVIOCGABS(ABS_Z), &absinfo) == 0 && absinfo.minimum == 0 && absinfo.maximum == 1023);
	errno = 0;
	CHECK(ioctl(fd, EVIOCGABS(ABS_RX), &absinfo) == -1 && errno == EINVAL);
	CHECK(ioctl(fd, EVIOCGRAB, 1) == 0);
	count = 0;
	CHECK(ioctl(fd, EVIOCGEFFECTS, &count) == 0 && count == 16);
	/* A request of another kind is the kernel's to answer.  */
	errno = 0;
	CHECK(ioctl(fd, TCGETS, bits) == -1 && errno == ENOTTY);

	/* What the host sends arrives as events.  */
	pollfd.fd = fd;
	pollfd.events = POLLIN;
	CHECK(poll(&pollfd, 1, 10000) == 1);
	expect_event(fd, EV_KEY, BTN_SOUTH, 1);
	expect_event(fd, EV_ABS, ABS_X, -1234);
	expect_event(fd, EV_SYN, SYN_REPORT, 0);
	errno = 0;
	CHECK(read(fd, &event, sizeof(event)) == -1 && errno == EAGAIN);

	/* Rumble: upload, play, change, erase.  */
	memset(&effect, 0, sizeof(effect));
	effect.type = FF_RUMBLE;
	effect.id = -1;
	effect.replay.length = 250;
	effect.u.rumble.strong_magnitude = 0xc000;
	effect.u.rumble.weak_magnitude = 0x4000;
	CHECK(ioctl(fd, EVIOCSFF, &effect) == 0 && effect.id == 0);
	memset(&event, 0, sizeof(event));
	event.type = EV_FF;
	event.code = (unsigned short) effect.id;
	event.value = 1;
	CHECK(write(fd, &event, sizeof(event)) == sizeof(event));
	effect.replay.length = 100;
	effect.u.rumble.strong_magnitude = 0x1000;
	effect.u.rumble.weak_magnitude = 0;
	CHECK(ioctl(fd, EVIOCSFF, &effect) == 0 && effect.id == 0);
	effect.id = -1;
	effect.replay.length = 0;
	effect.u.rumble.strong_magnitude = 0;
	effect.u.rumble.weak_magnitude = 7;
	other = dup(fd);
	CHECK(ioctl(other, EVIOCSFF, &effect) == 0 && effect.id == 1);
	close(other);
	effect.id = 5;
	errno = 0;
	CHECK(ioctl(fd, EVIOCSFF, &effect) == -1 && errno == EINVAL);
	effect.id = -1;
	effect.type = FF_PERIODIC;
	errno = 0;
	CHECK(ioctl(fd, EVIOCSFF, &effect) == -1 && errno == EINVAL);
	CHECK(ioctl(fd, EVIOCRMFF, 0) == 0);
	CHECK(ioctl(fd, EVIOCRMFF, 1) == 0);
	errno = 0;
	CHECK(ioctl(fd, EVIOCRMFF, 1) == -1 && errno == EINVAL);

	/* The device is the same one in a child process.  */
	fflush(NULL);
	pid = fork();
	if (pid == 0) {
		failures = 0;
		memset(name, 0, sizeof(name));
		CHECK(ioctl(fd, EVIOCGNAME(sizeof(name)), name) > 0 && strcmp(name, "Test Controller") == 0);
		memset(&event, 0, sizeof(event));
		event.type = EV_FF;
		event.code = FF_GAIN;
		event.value = 0x8000;
		CHECK(write(fd, &event, sizeof(event)) == sizeof(event));
		_exit(failures == 0 ? 0 : 1);
	}
	CHECK(waitpid(pid, &status, 0) == pid && WIFEXITED(status) && WEXITSTATUS(status) == 0);

	close(fd);
	printf("evdev client: %s\n", failures == 0 ? "ok" : "FAILED");
	return failures == 0 ? 0 : 1;
}

int main(int argc, char **argv)
{
	if (argc >= 5 && strcmp(argv[1], "host") == 0 && strcmp(argv[3], "--") == 0)
		return host(argv[2], argv + 4);
	if (argc == 2 && strcmp(argv[1], "client") == 0)
		return client();
	fprintf(stderr, "usage: %s host <directory> -- <command>... | client\n", argv[0]);
	return 2;
}
