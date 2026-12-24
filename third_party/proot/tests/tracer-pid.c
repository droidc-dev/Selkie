/* What /proc/<pid>/status says about a tracer (see ../README.md, 0012).
 *
 *   tracer-pid [--proot]
 *
 * Reads the status file of this process by each of its names, of its
 * thread, and of a child.  With --proot every one must say
 * "TracerPid:\t0" and still carry the kernel's other lines (Name, Pid,
 * the same Pid as getpid()); a process outside proot (pid 1) is read
 * as it is.  Without --proot it only prints what the kernel says.
 * Also creates a System V semaphore and shared memory segment and
 * shares the segment with a child, when given --sysvipc.
 *
 * SPDX-License-Identifier: GPL-2.0-or-later
 */
#define _GNU_SOURCE
#include <errno.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ipc.h>
#include <sys/mman.h>
#include <sys/sem.h>
#include <sys/shm.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

static int failures, proot;

/* Returns TracerPid, or -1; *pid is the file's Pid line. */
static long read_status(const char *path, long *pid, int *has_name)
{
	char line[512];
	long tracer = -1;
	FILE *f = fopen(path, "r");

	*pid = -1;
	*has_name = 0;
	if (f == NULL)
		return -1;
	while (fgets(line, sizeof(line), f) != NULL) {
		if (strncmp(line, "TracerPid:", 10) == 0)
			tracer = strtol(line + 10, NULL, 10);
		else if (strncmp(line, "Pid:", 4) == 0)
			*pid = strtol(line + 4, NULL, 10);
		else if (strncmp(line, "Name:", 5) == 0)
			*has_name = 1;
	}
	fclose(f);
	return tracer;
}

static void check(const char *what, const char *path, long want_pid)
{
	int has_name;
	long pid, tracer = read_status(path, &pid, &has_name);
	int ok = tracer >= 0 && has_name && (want_pid < 0 || pid == want_pid) && (!proot || tracer == 0);

	printf("%s %-28s TracerPid %ld, Pid %ld\n", ok ? "ok  " : "FAIL", what, tracer, pid);
	failures += !ok;
}

int main(int argc, char **argv)
{
	char path[128];
	int sysv = 0, i;
	pid_t child;

	for (i = 1; i < argc; i++) {
		proot |= strcmp(argv[i], "--proot") == 0;
		sysv |= strcmp(argv[i], "--sysvipc") == 0;
	}

	check("/proc/self/status", "/proc/self/status", getpid());
	check("/proc/thread-self/status", "/proc/thread-self/status", getpid());
	snprintf(path, sizeof(path), "/proc/%d/status", getpid());
	check("/proc/<pid>/status", path, getpid());
	snprintf(path, sizeof(path), "/proc/self/task/%ld/status", syscall(SYS_gettid));
	check("/proc/self/task/<tid>/status", path, getpid());
	snprintf(path, sizeof(path), "/proc/%d/task/%ld/../../status", getpid(), syscall(SYS_gettid));
	check("through ..", path, -1);

	child = fork();
	if (child == 0) {
		pause();
		_exit(0);
	}
	snprintf(path, sizeof(path), "/proc/%d/status", child);
	check("a child's status", path, child);
	kill(child, SIGKILL);
	waitpid(child, NULL, 0);

	/* Not a process of this proot: the kernel's own answer. */
	{
		int has_name;
		long pid, tracer = read_status("/proc/1/status", &pid, &has_name);
		int ok = pid == 1 && has_name && tracer >= 0;
		printf("%s %-28s TracerPid %ld, Pid %ld\n", ok ? "ok  " : "FAIL", "/proc/1/status", tracer, pid);
		failures += !ok;
	}

	if (sysv) {
		int sem = semget(IPC_PRIVATE, 1, 0600 | IPC_CREAT);
		int shm = shmget(IPC_PRIVATE, 8192, 0600 | IPC_CREAT);
		char *mem = shm < 0 ? (char *) -1 : shmat(shm, NULL, 0);
		int ok = sem >= 0 && shm >= 0 && mem != (char *) -1;

		if (ok) {
			struct sembuf up = { 0, 1, 0 }, down = { 0, -1, 0 };

			strcpy(mem, "parent");
			if (fork() == 0) {
				char *theirs = shmat(shm, NULL, 0);
				if (theirs != (char *) -1)
					strcpy(theirs, "child");
				semop(sem, &up, 1);
				_exit(0);
			}
			ok = semop(sem, &down, 1) == 0 && strcmp(mem, "child") == 0;
			wait(NULL);
			shmctl(shm, IPC_RMID, NULL);
		}
		printf("%s System V semaphore and shared memory%s%s\n", ok ? "ok  " : "FAIL",
		       ok ? "" : ": ", ok ? "" : strerror(errno));
		failures += !ok;

		/* A wait with a limit: EAGAIN when the time runs out (EINTR
		 * there made Steam's client wait for its web helper for
		 * ever), and success when the semaphore comes in time.  */
		if (sem >= 0) {
			struct sembuf up = { 0, 1, 0 }, down = { 0, -1, 0 };
			struct timespec brief = { 0, 50 * 1000 * 1000 }, ample = { 5, 0 };
			int r, e;

			errno = 0;
			r = semtimedop(sem, &down, 1, &brief);
			e = errno;
			ok = r == -1 && e == EAGAIN;
			printf("%s semtimedop when the time runs out: %d %s\n", ok ? "ok  " : "FAIL",
			       r, strerror(e));
			failures += !ok;

			if (fork() == 0) {
				usleep(100 * 1000);
				semop(sem, &up, 1);
				_exit(0);
			}
			errno = 0;
			r = semtimedop(sem, &down, 1, &ample);
			e = errno;
			wait(NULL);
			ok = r == 0;
			printf("%s semtimedop when the semaphore comes in time: %d %s\n",
			       ok ? "ok  " : "FAIL", r, strerror(e));
			failures += !ok;

			/* SEM_UNDO: what a process took is given back when
			 * it dies, and whoever waited for it goes on.  */
			{
				struct sembuf take = { 0, -1, SEM_UNDO };
				struct semid_ds ds;
				unsigned short all[1] = { 1 };
				pid_t child;
				int status;

				r = semctl(sem, 0, SETALL, all);
				ok = r == 0 && semctl(sem, 0, GETVAL) == 1;
				printf("%s semctl SETALL: %d\n", ok ? "ok  " : "FAIL", r);
				failures += !ok;

				child = fork();
				if (child == 0) {
					semop(sem, &take, 1);
					kill(getpid(), SIGKILL);
					_exit(1);
				}
				errno = 0;
				waitpid(child, &status, 0);
				r = semtimedop(sem, &down, 1, &ample);
				e = errno;
				ok = r == 0;
				printf("%s SEM_UNDO gives a dead process's semaphore back: %d %s\n",
				       ok ? "ok  " : "FAIL", r, strerror(e));
				failures += !ok;

				memset(&ds, 0, sizeof(ds));
				r = semctl(sem, 0, IPC_STAT, &ds);
				ok = r == 0 && ds.sem_nsems == 1 && ds.sem_otime != 0;
				printf("%s semctl IPC_STAT: %d, %lu semaphore(s), used %s\n", ok ? "ok  " : "FAIL",
				       r, (unsigned long) ds.sem_nsems, ds.sem_otime ? "yes" : "no");
				failures += !ok;

				r = semctl(sem, 0, GETPID);
				ok = r == getpid();
				printf("%s semctl GETPID is the last to use it\n", ok ? "ok  " : "FAIL");
				failures += !ok;

				r = semctl(sem, 0, GETNCNT);
				ok = r == 0 && semctl(sem, 0, GETZCNT) == 0;
				printf("%s semctl GETNCNT and GETZCNT with nobody waiting: %d\n",
				       ok ? "ok  " : "FAIL", r);
				failures += !ok;
			}
			semctl(sem, 0, IPC_RMID);
		}

		/* A set whose value was only ever set: GETPID names who set
		 * it.  Steam's web helper removes a set that answers 0 as
		 * left behind by a dead client. */
		{
			int sem = semget(IPC_PRIVATE, 2, IPC_CREAT | 0600);
			unsigned short both[2] = { 0, 0 };
			int r, ok;

			semctl(sem, 0, SETVAL, 0);
			r = semctl(sem, 0, GETPID);
			ok = sem >= 0 && r == getpid();
			printf("%s semctl GETPID after SETVAL alone\n", ok ? "ok  " : "FAIL");
			failures += !ok;
			semctl(sem, 0, IPC_RMID);

			sem = semget(IPC_PRIVATE, 2, IPC_CREAT | 0600);
			semctl(sem, 0, SETALL, both);
			r = semctl(sem, 1, GETPID);
			ok = sem >= 0 && r == getpid();
			printf("%s semctl GETPID after SETALL alone\n", ok ? "ok  " : "FAIL");
			failures += !ok;
			semctl(sem, 0, IPC_RMID);
		}

		/* shmat(2) at an address: where it was asked for (FEX gives
		 * its 32-bit programs the address it passed), EINVAL off a
		 * page boundary without SHM_RND and on memory in use
		 * without SHM_REMAP. */
		shm = shmget(IPC_PRIVATE, 8192, 0600 | IPC_CREAT);
		if (shm >= 0) {
			long page = sysconf(_SC_PAGESIZE);
			char *hole = mmap(NULL, 4 * page, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
			char *at, *again;
			int e1, e2;

			munmap(hole, 4 * page);
			at = shmat(shm, hole, 0);
			ok = at == hole;
			if (ok) {
				strcpy(at, "fixed");
				again = shmat(shm, hole + 2 * page + 5, SHM_RND | SHM_RDONLY);
				ok = again == hole + 2 * page && strcmp(again, "fixed") == 0;
			}
			errno = 0;
			again = shmat(shm, hole + 1, 0);
			e1 = errno;
			errno = 0;
			again = again == (char *) -1 ? shmat(shm, hole, 0) : again;
			e2 = errno;
			ok = ok && e1 == EINVAL && e2 == EINVAL && again == (char *) -1;
			if (ok) {
				again = shmat(shm, hole, SHM_REMAP);
				ok = again == hole && strcmp(again, "fixed") == 0;
			}
			shmctl(shm, IPC_RMID, NULL);
			printf("%s shmat at an address (unaligned: %s; in use: %s)\n", ok ? "ok  " : "FAIL",
			       strerror(e1), strerror(e2));
			failures += !ok;
		}
	}

	printf("%d failure(s)\n", failures);
	return failures ? 1 : 0;
}
