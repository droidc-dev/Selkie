/*
 * guest-sigsys [--proot]: a program that answers its own seccomp traps from a
 * SIGSYS handler, as Firefox's and Chromium's sandboxed processes do, keeps
 * that handler when Android's app policy traps a call of its libc (Selkie #355).
 *
 * The kernel sets the action for SIGSYS back to the default one when it traps
 * a call made with SIGSYS blocked, and libc starts every thread that way:
 * set_robust_list(2) and rseq(2), which Android traps, come before the new
 * thread's signals are unblocked. With --proot this program first runs itself
 * under a filter that traps those two calls the way Android does (SECCOMP_RET_DATA 0,
 * which proot answers with ENOSYS), then installs one of its own that traps getppid(2)
 * and getsid(2) with a tag. Without --proot only its own filter is there, and
 * the kernel is the reference.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <pthread.h>
#include <signal.h>
#include <stdatomic.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <time.h>
#include <ucontext.h>
#include <unistd.h>

#ifndef __NR_rseq
#error "rseq has no number here"
#endif

#define TAG 0x155
#define ANSWER 4242

#if defined(__x86_64__)
#define RESULT(uc) ((uc)->uc_mcontext.gregs[REG_RAX])
#define ARG1(uc) ((uc)->uc_mcontext.gregs[REG_RDI])
#define ARG2(uc) ((uc)->uc_mcontext.gregs[REG_RSI])
#elif defined(__aarch64__)
#define RESULT(uc) ((uc)->uc_mcontext.regs[0])
#define ARG1(uc) ((uc)->uc_mcontext.regs[0])
#define ARG2(uc) ((uc)->uc_mcontext.regs[1])
#else
#error "unknown machine"
#endif

static int failures;
static int under_proot;
static atomic_int wrong;     /* traps the handler found something wrong with */
static atomic_int usr1;

static void check(const char *what, int ok)
{
	printf("%s %s\n", ok ? "ok  " : "FAIL", what);
	fflush(stdout);
	failures += !ok;
}

static void on_sigsys(int signal, siginfo_t *info, void *context)
{
	ucontext_t *uc = context;
	long arg1 = (long) ARG1(uc);

	if (signal != SIGSYS || info->si_code != 1 /* SYS_SECCOMP */ || info->si_errno != TAG
	    || (info->si_syscall != __NR_getppid && info->si_syscall != __NR_getsid)
	    || info->si_call_addr == NULL || (long) ARG2(uc) != arg1 + 1)
		atomic_fetch_add(&wrong, 1);
	RESULT(uc) = info->si_syscall == __NR_getsid ? ANSWER + arg1 : -EPERM;
}

static void on_sigsys_other(int signal, siginfo_t *info, void *context)
{
	(void) signal;
	(void) info;
	RESULT((ucontext_t *) context) = 7;
}

static void on_usr1(int signal)
{
	(void) signal;
	atomic_fetch_add(&usr1, 1);
}

static void set_handler(void (*handler)(int, siginfo_t *, void *))
{
	struct sigaction action = { .sa_flags = SA_SIGINFO | SA_NODEFER };

	action.sa_sigaction = handler;
	if (sigaction(SIGSYS, &action, NULL) != 0) {
		perror("sigaction");
		exit(2);
	}
}

/* The guest's own trap: true if the handler answered it, with its registers as they were. */
static int trapped(long value)
{
	return syscall(__NR_getsid, value, value + 1) == ANSWER + value;
}

/* A call Android traps, with every signal blocked. */
static long android_call_blocked(void)
{
	sigset_t all, old, now;
	long result;

	sigfillset(&all);
	pthread_sigmask(SIG_SETMASK, &all, &old);
	result = syscall(__NR_set_robust_list, 0, 1) == 0 ? 0 : -errno;
	pthread_sigmask(SIG_SETMASK, NULL, &now);
	if (sigismember(&now, SIGUSR1) != 1 || sigismember(&now, SIGTERM) != 1)
		result = 1; /* the other signals must stay blocked */
	pthread_sigmask(SIG_SETMASK, &old, NULL);
	return result;
}

static void install_filter(unsigned int first, unsigned int second, unsigned int data)
{
	struct sock_filter filter[] = {
		BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
		BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, first, 1, 0),
		BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, second, 0, 1),
		BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRAP | data),
		BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
	};
	struct sock_fprog program = { sizeof(filter) / sizeof(filter[0]), filter };

	if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0
	    || prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &program) != 0) {
		perror("seccomp");
		exit(2);
	}
}

static void *trap_once(void *argument)
{
	return (void *) (long) trapped((long) argument);
}

static int thread_traps(long value)
{
	pthread_t thread;
	void *result = NULL;

	if (pthread_create(&thread, NULL, trap_once, (void *) value) != 0)
		return 0;
	pthread_join(thread, &result);
	return result != NULL;
}

/* A thread that has every signal blocked from before the handler was set, and starts one later. */
static pthread_barrier_t step;

static void *start_thread_later(void *argument)
{
	(void) argument;
	pthread_barrier_wait(&step); /* it runs, with its signals blocked */
	pthread_barrier_wait(&step); /* the handler is set */
	(void) thread_traps(20); /* not trapped: the filter came after this thread */
	return NULL;
}

static atomic_int stop;

static void *trap_until_stopped(void *argument)
{
	long value = (long) argument;
	long bad = 0;

	while (!atomic_load(&stop))
		bad += !trapped(value++);
	return (void *) bad;
}

/* The exit status of a child that runs @body, or minus the signal that ended it. */
static int in_child(int (*body)(void))
{
	int status;
	pid_t pid = fork();

	if (pid == 0)
		_exit(body());
	if (pid < 0 || waitpid(pid, &status, 0) != pid)
		return -1000;
	return WIFSIGNALED(status) ? -WTERMSIG(status) : WEXITSTATUS(status);
}

static int child_traps(void)
{
	return trapped(5) && android_call_blocked() <= 0 && trapped(6) && thread_traps(7) ? 0 : 1;
}

static int child_changes_handler(void)
{
	set_handler(on_sigsys_other);
	(void) android_call_blocked();
	return syscall(__NR_getppid) == 7 ? 0 : 1;
}

static int child_drops_handler(void)
{
	signal(SIGSYS, SIG_DFL);
	(void) android_call_blocked();
	(void) syscall(__NR_getppid);
	return 0;
}

static char *self;

static int child_executes(void)
{
	execl(self, self, "--trap", (char *) NULL);
	return 1;
}

static int child_traps_blocked(void)
{
	sigset_t set;

	sigemptyset(&set);
	sigaddset(&set, SIGSYS);
	sigprocmask(SIG_BLOCK, &set, NULL);
	return trapped(11) && trapped(12) ? 0 : 1;
}

int main(int argc, char **argv)
{
	enum { TRAPPERS = 3 };
	pthread_t threads[TRAPPERS], early;
	struct timespec now, end;
	struct sigaction action;
	long i, bad = 0;
	sigset_t set, old;

	self = argv[0];
	if (argc > 1 && strcmp(argv[1], "--trap") == 0) {
		(void) android_call_blocked();
		(void) syscall(__NR_getppid);
		return 0;
	}
	if (argc > 1 && strcmp(argv[1], "--proot") == 0) {
		/* libc must meet the filter from its start, or it takes a refused rseq for a fault. */
		install_filter(__NR_set_robust_list, __NR_rseq, 0);
		execl(self, self, "--filtered", (char *) NULL);
		perror("execl");
		return 2;
	}
	under_proot = argc > 1 && strcmp(argv[1], "--filtered") == 0;

	pthread_barrier_init(&step, NULL, 2);
	sigfillset(&set);
	pthread_sigmask(SIG_SETMASK, &set, &old);
	pthread_create(&early, NULL, start_thread_later, NULL);
	pthread_sigmask(SIG_SETMASK, &old, NULL);
	pthread_barrier_wait(&step);
	set_handler(on_sigsys);
	install_filter(__NR_getppid, __NR_getsid, TAG);

	check("a trap reaches the handler", trapped(1));
	check("a thread starts, and its trap reaches the handler", thread_traps(2));
	check("so does one after it", trapped(3));

	pthread_barrier_wait(&step);
	pthread_join(early, NULL);
	check("and after a thread that blocked its signals before the handler was set starts another", trapped(9));

	/* A signal that waits meanwhile is delivered once, and not before it is unblocked. */
	signal(SIGUSR1, on_usr1);
	sigemptyset(&set);
	sigaddset(&set, SIGUSR1);
	pthread_sigmask(SIG_BLOCK, &set, NULL);
	raise(SIGUSR1);
	i = android_call_blocked();
	check("a call Android traps, made with signals blocked, is answered", under_proot ? i == -ENOSYS : i <= 0);
	check("a trap after it reaches the handler", trapped(4));
	check("a blocked signal is still blocked", atomic_load(&usr1) == 0);
	pthread_sigmask(SIG_UNBLOCK, &set, NULL);
	check("and comes once", atomic_load(&usr1) == 1);

	memset(&action, 0, sizeof(action));
	sigaction(SIGSYS, NULL, &action);
	check("the action reads back as it was set", action.sa_sigaction == on_sigsys
		&& (action.sa_flags & (SA_SIGINFO | SA_NODEFER | SA_ONSTACK | SA_RESTART)) == (SA_SIGINFO | SA_NODEFER));

	check("a child inherits it", in_child(child_traps) == 0);
	check("a child can change its own", in_child(child_changes_handler) == 0);
	check("and this process keeps its own", trapped(8));
	check("a process that gave it up ends with SIGSYS", in_child(child_drops_handler) == -SIGSYS);
	check("so does one that executed another program", in_child(child_executes) == -SIGSYS);
	/* The kernel ends a process that is trapped with SIGSYS blocked. PRoot never lets it block
	 * SIGSYS, so there the handler runs. */
	i = in_child(child_traps_blocked);
	check("a trap with SIGSYS blocked", under_proot ? i == 0 : i == -SIGSYS);

	/* Threads that start while others are trapped. */
	for (i = 0; i < TRAPPERS; i++)
		pthread_create(&threads[i], NULL, trap_until_stopped, (void *) (i * 1000000));
	clock_gettime(CLOCK_MONOTONIC, &end);
	end.tv_sec += 1;
	i = 0;
	do {
		bad += !thread_traps(i++);
		bad += android_call_blocked() > 0;
		clock_gettime(CLOCK_MONOTONIC, &now);
	} while (now.tv_sec < end.tv_sec || (now.tv_sec == end.tv_sec && now.tv_nsec < end.tv_nsec));
	atomic_store(&stop, 1);
	for (i = 0; i < TRAPPERS; i++) {
		void *result = NULL;

		pthread_join(threads[i], &result);
		bad += (long) result;
	}
	check("threads start for 1 s while others are trapped", bad == 0);
	check("the handler always saw the call as it was made", atomic_load(&wrong) == 0);

	if (failures == 0)
		printf("guest-sigsys: all passed\n");
	return failures != 0;
}
