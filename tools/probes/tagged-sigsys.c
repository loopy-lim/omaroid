/* Android ARM64 PRoot/Mozilla SIGSYS boundary probe; diagnostic only. */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <signal.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <ucontext.h>
#include <unistd.h>

#ifndef __aarch64__
#error "This probe audits the ARM64 syscall register layout"
#endif

#define TAG 0x4c4f
#define GUEST_PATH "/etc/passwd"
#define SENTINEL_X6 UINT64_C(0x6262626262626262)
#define SENTINEL_X7 UINT64_C(0x7373737373737373)
#define SENTINEL_X19 UINT64_C(0x1919191919191919)

static volatile sig_atomic_t seen;
static volatile sig_atomic_t saw_tag;
static volatile sig_atomic_t saw_syscall;
static volatile sig_atomic_t saw_path;
static volatile sig_atomic_t saw_dirfd;
static volatile long actual_dirfd;
static volatile sig_atomic_t check_sentinels;
static volatile uint64_t saved_x6, saved_x7, saved_x19;
static volatile long handler_pid;
/* Android Bionic requires at least 64-byte alignment for PT_TLS. */
static __thread volatile char tls_anchor __attribute__((aligned(64)));

static int same_path(const char *path) {
    const char expected[] = GUEST_PATH;
    for (unsigned i = 0; i < sizeof(expected); i++) {
        if (path[i] != expected[i]) return 0;
    }
    return 1;
}

static void tagged_handler(int number, siginfo_t *info, void *context) {
    ucontext_t *uc = context;
    seen = number == SIGSYS;
    saw_tag = info->si_code == SYS_SECCOMP && info->si_errno == TAG;
    saw_syscall = info->si_syscall == __NR_openat;
    actual_dirfd = (long)uc->uc_mcontext.regs[0];
    /* Bionic's variadic syscall call zero-extends this 32-bit constant. */
    saw_dirfd = (int32_t)actual_dirfd == AT_FDCWD;
    saw_path = same_path((const char *)(uintptr_t)uc->uc_mcontext.regs[1]);
    if (check_sentinels) {
        saved_x6 = uc->uc_mcontext.regs[6];
        saved_x7 = uc->uc_mcontext.regs[7];
        saved_x19 = uc->uc_mcontext.regs[19];
        /* Exercise a real nested syscall before rt_sigreturn restores context. */
        handler_pid = syscall(__NR_getpid);
    }
    /* SECCOMP_RET_TRAP skipped the syscall.  Supply a synthetic result. */
    uc->uc_mcontext.regs[0] = (uint64_t)-EACCES;
}

static int install_filter(int syscall_number, unsigned data) {
    struct sock_filter instructions[] = {
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, (unsigned)syscall_number, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRAP | data),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
    };
    struct sock_fprog program = {
        .len = sizeof(instructions) / sizeof(instructions[0]),
        .filter = instructions,
    };
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0) return -1;
    return prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &program);
}

static int tagged_child(void) {
    struct sigaction action = {.sa_sigaction = tagged_handler, .sa_flags = SA_SIGINFO};
    sigemptyset(&action.sa_mask);
    if (sigaction(SIGSYS, &action, NULL) != 0 || install_filter(__NR_openat, TAG) != 0)
        return 20;
    errno = 0;
    long result = syscall(__NR_openat, AT_FDCWD, GUEST_PATH, O_RDONLY, 0);
    int pass = result == -1 && errno == EACCES && seen && saw_tag &&
               saw_syscall && saw_dirfd && saw_path;
    if (!pass) {
        fprintf(stderr, "tagged detail: result=%ld errno=%d seen=%d tag=%d "
                "syscall=%d dirfd=%d actual_dirfd=%ld path=%d\n", result,
                errno, seen, saw_tag, saw_syscall, saw_dirfd, actual_dirfd,
                saw_path);
    }
    return pass ? 0 : 21;
}

static int sentinel_child(void) {
    struct sigaction action = {.sa_sigaction = tagged_handler, .sa_flags = SA_SIGINFO};
    sigemptyset(&action.sa_mask);
    if (sigaction(SIGSYS, &action, NULL) != 0 || install_filter(__NR_openat, TAG) != 0)
        return 60;
    check_sentinels = 1;
    register uint64_t x0 __asm__("x0") = (uint64_t)(int64_t)AT_FDCWD;
    register uint64_t x1 __asm__("x1") = (uintptr_t)GUEST_PATH;
    register uint64_t x2 __asm__("x2") = O_RDONLY;
    register uint64_t x3 __asm__("x3") = 0;
    register uint64_t x4 __asm__("x4") = 0;
    register uint64_t x5 __asm__("x5") = 0;
    register uint64_t x6 __asm__("x6") = SENTINEL_X6;
    register uint64_t x7 __asm__("x7") = SENTINEL_X7;
    register uint64_t x8 __asm__("x8") = __NR_openat;
    register uint64_t x19 __asm__("x19") = SENTINEL_X19;
    __asm__ volatile("svc #0"
        : "+r"(x0), "+r"(x6), "+r"(x7), "+r"(x19)
        : "r"(x1), "r"(x2), "r"(x3), "r"(x4), "r"(x5), "r"(x8)
        : "memory", "cc");
    uint64_t returned_x6 = x6, returned_x7 = x7, returned_x19 = x19;
    int pass = (int64_t)x0 == -EACCES && seen && saw_tag && saw_syscall &&
        saw_dirfd && saw_path && handler_pid > 0 &&
        saved_x6 == SENTINEL_X6 && saved_x7 == SENTINEL_X7 && saved_x19 == SENTINEL_X19 &&
        returned_x6 == SENTINEL_X6 && returned_x7 == SENTINEL_X7 && returned_x19 == SENTINEL_X19;
    fprintf(stderr, "sentinel detail: result=%ld handler_pid=%ld saved=%016lx,%016lx,%016lx "
           "returned=%016lx,%016lx,%016lx\n", (long)x0, handler_pid,
           (unsigned long)saved_x6, (unsigned long)saved_x7, (unsigned long)saved_x19,
           (unsigned long)returned_x6, (unsigned long)returned_x7, (unsigned long)returned_x19);
    return pass ? 0 : 61;
}

static int no_handler_child(void) {
    struct sigaction action = {.sa_handler = SIG_DFL};
    sigemptyset(&action.sa_mask);
    if (sigaction(SIGSYS, &action, NULL) != 0 || install_filter(__NR_openat, TAG) != 0)
        return 30;
    (void)syscall(__NR_openat, AT_FDCWD, GUEST_PATH, O_RDONLY, 0);
    return 31;  /* A tagged syscall with no handler must not return. */
}

static int base_zero_child(void) {
    struct statx info = {0};
    if (install_filter(__NR_statx, 0) != 0) return 40;
    errno = 0;
    long result = syscall(__NR_statx, AT_FDCWD, GUEST_PATH, 0,
                          STATX_TYPE | STATX_SIZE, &info);
    return result == 0 && (info.stx_mode & S_IFMT) == S_IFREG &&
                   info.stx_size > 0 ? 0 : 41;
}

static int run_child(const char *name, int (*function)(void), int expect_signal) {
    pid_t pid = fork();
    if (pid < 0) return 50;
    if (pid == 0) _exit(function());
    int status = 0;
    if (waitpid(pid, &status, 0) != pid) return 51;
    int pass = expect_signal ? WIFSIGNALED(status) && WTERMSIG(status) == SIGSYS
                             : WIFEXITED(status) && WEXITSTATUS(status) == 0;
    printf("%s: %s (status=%d)\n", name, pass ? "PASS" : "FAIL", status);
    return pass ? 0 : 52;
}

int main(void) {
    tls_anchor = 1;
    int result = 0;
    result |= run_child("tagged-openat-original-args", tagged_child, 0);
    result |= run_child("tagged-signal-context-sentinels", sentinel_child, 0);
    result |= run_child("tagged-default-fail-closed", no_handler_child, 1);
    result |= run_child("tag-zero-proot-statx", base_zero_child, 0);
    return result ? 1 : 0;
}
