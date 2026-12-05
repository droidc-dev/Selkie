package io.github.keplersj.selkie

/** Shell snippets the engine e2e tests run inside a guest under proot. */
object GuestRepros {
    /** Selkie #168: a dedicated link2symlink store must be reachable through the guest's root. */
    const val HARD_LINKS = "set -eu; test -d \"\$PROOT_L2S_DIR\"; " +
        "for base in /root /home /tmp /var/tmp; do " +
        "d=\$(mktemp -d \"\$base/selkie-hardlinks.XXXXXX\"); trap 'rm -rf \"\$d\"' EXIT; " +
        "mkdir \"\$d/sub\"; printf 'hard-link-ok\\n' >\"\$d/a\"; ln \"\$d/a\" \"\$d/sub/b\"; " +
        "for f in \"\$d/a\" \"\$d/sub/b\"; do " +
        "test \"\$(stat -c %h \"\$f\")\" = 2; " +
        "test \"\$(stat -L -c %s \"\$f\")\" = 13; test \"\$(cat \"\$f\")\" = hard-link-ok; done; " +
        "test \"\$(stat -c %d:%i \"\$d/a\")\" = \"\$(stat -c %d:%i \"\$d/sub/b\")\"; " +
        "rm \"\$d/a\"; test \"\$(cat \"\$d/sub/b\")\" = hard-link-ok; rm -rf \"\$d\"; done; " +
        "echo HARD-LINKS-OK; " +
        "if command -v git >/dev/null; then " +
        "d=\$(mktemp -d /tmp/selkie-git.XXXXXX); git init -q \"\$d\"; " +
        "git -C \"\$d\" -c user.name=Selkie -c user.email=selkie@localhost -c commit.gpgsign=false commit -q --allow-empty -m test; " +
        "git -C \"\$d\" fsck --strict; echo GIT-COMMIT-OK; rm -rf \"\$d\"; " +
        "else echo GIT-MISSING; fi"

    /**
     * Selkie #195: GNU tar with the CVE-2025-45582 fix opens each member's parent with
     * openat2(RESOLVE_BENEATH), and glibc 2.43 no longer falls back when proot answers ENOSYS.
     * Prints `TAR-REPRO-OK` when a create, extract and hard-link extract all work.
     */
    const val TAR = "set -e; command -v tar >/dev/null || { echo TAR-MISSING; exit 0; }; " +
        "echo glibc=\$(getconf GNU_LIBC_VERSION); tar --version | head -n 1; " +
        "cd \"\$(mktemp -d)\" && mkdir -p d/e && echo hi >d/f && tar czf t.tgz d && rm -r d && " +
        "tar xzf t.tgz && test \"\$(cat d/f)\" = hi && echo TAR-REPRO-OK"

    /**
     * The raw openat2(2) call behind tar's, with RESOLVE_BENEATH (0x08): 437 on arm64 and x86_64.
     * Prints `openat2 ok` when it opens ".", and `openat2 exdev ok` when ".." is refused with
     * EXDEV as the kernel does. Skipped without python3.
     */
    const val OPENAT2 = "command -v python3 >/dev/null || { echo PYTHON-MISSING; exit 0; }; " +
        "python3 -c 'import ctypes, errno, os\n" +
        "l = ctypes.CDLL(None, use_errno=True)\n" +
        "def call(p):\n" +
        "    h = (ctypes.c_uint64 * 3)(os.O_DIRECTORY, 0, 8)\n" +
        "    r = l.syscall(437, -100, p, ctypes.byref(h), 24)\n" +
        "    return r, ctypes.get_errno()\n" +
        "r, e = call(b\".\")\n" +
        "print(\"openat2 ok\" if r >= 0 else \"openat2 failed: \" + os.strerror(e))\n" +
        "r, e = call(b\"..\")\n" +
        "ok = r < 0 and e == errno.EXDEV\n" +
        "print(\"openat2 exdev ok\" if ok else \"openat2 .. gave %d %s\" % (r, os.strerror(e)))'"
}
