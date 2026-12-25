/*
 * exec32: a 32-bit program without a C library, as Steam's client and Wine's
 * 32-bit half are to a 64-bit guest.  proot starts it through its 32-bit
 * loader (PROOT_LOADER_32).  It prints a file named by its guest path, so a
 * call by the i386 numbers must be translated too, then executes itself once.
 *
 * gcc -m32 -static -nostdlib -ffreestanding; it needs no 32-bit libc.
 */
static long call(long nr, long a, long b, long c)
{
	long r;
	__asm__ volatile("int $0x80" : "=a"(r) : "a"(nr), "b"(a), "c"(b), "d"(c) : "memory");
	return r;
}

__attribute__((used)) static void start(long *sp)
{
	static char *again[] = { "/exec32", "again", 0 };
	static char buf[64];
	long argc = sp[0], fd, n;

	fd = call(5, (long) "/exec32.txt", 0, 0);		/* open */
	n = fd < 0 ? fd : call(3, fd, (long) buf, sizeof(buf));	/* read */
	if (n <= 0 || call(4, 1, (long) buf, n) != n)		/* write */
		call(1, 1, 0, 0);				/* exit */
	if (argc == 1)
		call(11, (long) again[0], (long) again, 0);	/* execve */
	call(1, argc == 1, 0, 0);
	__builtin_unreachable();
}

__asm__(".globl _start\n_start:\n\tmov %esp, %eax\n\tand $-16, %esp\n\tsub $12, %esp\n\tpush %eax\n\tcall start\n");
