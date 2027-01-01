#ifndef POCKETROOT_ARCH_H
#define POCKETROOT_ARCH_H

#include <stdint.h>
#include <stddef.h>
#include <linux/audit.h>
#include <linux/seccomp.h>
#include <linux/filter.h>
#include <linux/prctl.h>
#include <linux/sched.h>
#include <linux/stat.h>
#include <linux/limits.h>
#include <linux/fcntl.h>
#include <linux/errno.h>
#include <linux/signal.h>
#include <linux/mman.h>
#include <linux/utsname.h>
#include <linux/un.h>
#include <linux/elf.h>
#include <linux/auxvec.h>
#include <asm/unistd.h>

#ifndef SYS_SECCOMP
#define SYS_SECCOMP 1
#endif

#ifndef AT_FDCWD
#define AT_FDCWD (-100)
#endif

#ifndef AT_SYMLINK_NOFOLLOW
#define AT_SYMLINK_NOFOLLOW 0x100
#endif

#ifndef AT_REMOVEDIR
#define AT_REMOVEDIR 0x200
#endif

#ifndef AT_SYMLINK_FOLLOW
#define AT_SYMLINK_FOLLOW 0x400
#endif

#ifndef AT_EMPTY_PATH
#define AT_EMPTY_PATH 0x1000
#endif

#ifndef F_GETFD
#define F_GETFD 1
#endif

#ifndef FD_CLOEXEC
#define FD_CLOEXEC 1
#endif

#ifndef O_CLOEXEC
#define O_CLOEXEC 02000000
#endif

#ifndef O_DIRECTORY
#ifdef __aarch64__
#define O_DIRECTORY 040000
#else
#define O_DIRECTORY 0200000
#endif
#endif

#ifndef O_PATH
#define O_PATH 010000000
#endif

#ifndef O_NOFOLLOW
#ifdef __aarch64__
#define O_NOFOLLOW 0100000
#else
#define O_NOFOLLOW 0400000
#endif
#endif

#ifndef MAP_FIXED_NOREPLACE
#define MAP_FIXED_NOREPLACE 0x100000
#endif

#ifndef SA_RESTORER
#define SA_RESTORER 0x04000000
#endif

#ifndef AF_UNIX
#define AF_UNIX 1
#endif

#ifndef PR_SET_NO_NEW_PRIVS
#define PR_SET_NO_NEW_PRIVS 38
#endif

#ifndef PR_SET_PDEATHSIG
#define PR_SET_PDEATHSIG 1
#endif

#ifndef PR_SET_NAME
#define PR_SET_NAME 15
#endif

#ifndef SECCOMP_SET_MODE_FILTER
#define SECCOMP_SET_MODE_FILTER 1
#endif

#ifndef SECCOMP_FILTER_FLAG_TSYNC
#define SECCOMP_FILTER_FLAG_TSYNC (1UL << 0)
#endif

#ifndef STATX_UID
#define STATX_UID 0x00000008U
#endif

#ifndef STATX_GID
#define STATX_GID 0x00000010U
#endif

#ifndef POCKETROOT_TRAP_TAG
#define POCKETROOT_TRAP_TAG 0x5052U
#endif

#ifndef POCKET_EXIT_THREAD_SIG
#define POCKET_EXIT_THREAD_SIG 64
#endif

#ifndef SS_ONSTACK
#define SS_ONSTACK 1
#endif

#ifndef SS_DISABLE
#define SS_DISABLE 2
#endif

#ifndef RESOLVE_NO_SYMLINKS
#define RESOLVE_NO_SYMLINKS 0x04ULL
#endif

struct pocket_open_how {
    uint64_t flags;
    uint64_t mode;
    uint64_t resolve;
};

static inline int pocket_bad_user_ptr(const void *p) {
    uintptr_t v = (uintptr_t)p;
    return v < 0x10000ULL || v > 0x00007fffffffffffULL;
}

struct pocket_sigset {
    uint64_t val[1];
};

struct pocket_sigaction {
    void (*handler)(int);
    unsigned long flags;
    void (*restorer)(void);
    struct pocket_sigset mask;
};

struct pocket_sigaltstack {
    void *ss_sp;
    int ss_flags;
    size_t ss_size;
};

struct pocket_linux_dirent64 {
    uint64_t d_ino;
    int64_t d_off;
    uint16_t d_reclen;
    uint8_t d_type;
    char d_name[];
};

struct pocket_siginfo {
    int si_signo;
    int si_errno;
    int si_code;
#if __SIZEOF_POINTER__ == 8
    int __pad0;
#endif
    union {
        struct {
            void *call_addr;
            int syscall_nr;
            unsigned int arch;
        } sigsys;
        uint8_t pad[112];
    } fields;
};

#if defined(__x86_64__)

#define POCKET_AUDIT_ARCH AUDIT_ARCH_X86_64
#define POCKET_USER_ADDR_LIMIT 0x00007ffffffff000ULL

struct pocket_kernel_stat {
    uint64_t st_dev;
    uint64_t st_ino;
    uint64_t st_nlink;
    uint32_t st_mode;
    uint32_t st_uid;
    uint32_t st_gid;
    uint32_t __pad0;
    uint64_t st_rdev;
    int64_t st_size;
    int64_t st_blksize;
    int64_t st_blocks;
    int64_t st_atime;
    uint64_t st_atime_nsec;
    int64_t st_mtime;
    uint64_t st_mtime_nsec;
    int64_t st_ctime;
    uint64_t st_ctime_nsec;
    int64_t __unused[3];
};

enum {
    POCKET_REG_R8 = 0,
    POCKET_REG_R9 = 1,
    POCKET_REG_R10 = 2,
    POCKET_REG_R11 = 3,
    POCKET_REG_R12 = 4,
    POCKET_REG_R13 = 5,
    POCKET_REG_R14 = 6,
    POCKET_REG_R15 = 7,
    POCKET_REG_RDI = 8,
    POCKET_REG_RSI = 9,
    POCKET_REG_RBP = 10,
    POCKET_REG_RBX = 11,
    POCKET_REG_RDX = 12,
    POCKET_REG_RAX = 13,
    POCKET_REG_RCX = 14,
    POCKET_REG_RSP = 15,
    POCKET_REG_RIP = 16,
    POCKET_REG_EFL = 17
};

struct pocket_resume_state {
    uint64_t rax, rbx, rcx, rdx, rsi, rdi, rbp, r8, r9, r10, r11, r12, r13, r14, r15, rsp, rip, eflags;
};

struct pocket_ucontext {
    unsigned long uc_flags;
    struct pocket_ucontext *uc_link;
    struct pocket_sigaltstack uc_stack;
    int64_t gregs[23];
    void *fpregs;
    unsigned long __reserved1[8];
    struct pocket_sigset uc_sigmask;
};

static inline long pocket_uc_nr(const struct pocket_ucontext *uc) {
    return (long)uc->gregs[POCKET_REG_RAX];
}

static inline uint64_t pocket_uc_arg(const struct pocket_ucontext *uc, int idx) {
    switch (idx) {
    case 0: return (uint64_t)uc->gregs[POCKET_REG_RDI];
    case 1: return (uint64_t)uc->gregs[POCKET_REG_RSI];
    case 2: return (uint64_t)uc->gregs[POCKET_REG_RDX];
    case 3: return (uint64_t)uc->gregs[POCKET_REG_R10];
    case 4: return (uint64_t)uc->gregs[POCKET_REG_R8];
    case 5: return (uint64_t)uc->gregs[POCKET_REG_R9];
    default: return 0;
    }
}

static inline void pocket_uc_set_ret(struct pocket_ucontext *uc, long val) {
    uc->gregs[POCKET_REG_RAX] = (int64_t)val;
}

static inline uint64_t pocket_uc_pc(const struct pocket_ucontext *uc) {
    return (uint64_t)uc->gregs[POCKET_REG_RIP];
}

static inline uint64_t pocket_uc_sp(const struct pocket_ucontext *uc) {
    return (uint64_t)uc->gregs[POCKET_REG_RSP];
}

static inline void pocket_uc_set_sp(struct pocket_ucontext *uc, uint64_t sp) {
    uc->gregs[POCKET_REG_RSP] = (int64_t)sp;
}

static inline void pocket_resume_capture(const struct pocket_ucontext *uc, struct pocket_resume_state *st) {
    st->rax = (uint64_t)uc->gregs[POCKET_REG_RAX];
    st->rbx = (uint64_t)uc->gregs[POCKET_REG_RBX];
    st->rcx = (uint64_t)uc->gregs[POCKET_REG_RCX];
    st->rdx = (uint64_t)uc->gregs[POCKET_REG_RDX];
    st->rsi = (uint64_t)uc->gregs[POCKET_REG_RSI];
    st->rdi = (uint64_t)uc->gregs[POCKET_REG_RDI];
    st->rbp = (uint64_t)uc->gregs[POCKET_REG_RBP];
    st->r8 = (uint64_t)uc->gregs[POCKET_REG_R8];
    st->r9 = (uint64_t)uc->gregs[POCKET_REG_R9];
    st->r10 = (uint64_t)uc->gregs[POCKET_REG_R10];
    st->r11 = (uint64_t)uc->gregs[POCKET_REG_R11];
    st->r12 = (uint64_t)uc->gregs[POCKET_REG_R12];
    st->r13 = (uint64_t)uc->gregs[POCKET_REG_R13];
    st->r14 = (uint64_t)uc->gregs[POCKET_REG_R14];
    st->r15 = (uint64_t)uc->gregs[POCKET_REG_R15];
    st->rsp = (uint64_t)uc->gregs[POCKET_REG_RSP];
    st->rip = (uint64_t)uc->gregs[POCKET_REG_RIP];
    st->eflags = (uint64_t)uc->gregs[POCKET_REG_EFL];
}

static inline void pocket_resume_prepare_thread_child(const struct pocket_ucontext *uc,
                                                      struct pocket_resume_state *st, uint64_t child_sp) {
    pocket_resume_capture(uc, st);
    st->rax = 0;
    st->rsp = child_sp;
}

extern char pocket_trampoline_start[] __attribute__((visibility("hidden")));
extern char pocket_trampoline_end[] __attribute__((visibility("hidden")));
extern long pocket_raw_syscall6(long nr, long a0, long a1, long a2, long a3, long a4, long a5) __attribute__((visibility("hidden")));
extern void pocket_sigreturn_trampoline(void) __attribute__((visibility("hidden")));
extern void pocket_switch_and_call(void *new_sp, void (*fn)(void *), void *arg) __attribute__((noreturn, visibility("hidden")));
extern void pocket_enter_guest(uint64_t entry, uint64_t guest_sp) __attribute__((noreturn, visibility("hidden")));
extern long pocket_clone_thread_raw(long flags, void *child_stack, void *ptid, void *ctid, long tls) __attribute__((visibility("hidden")));
extern void pocket_resume_guest(const struct pocket_resume_state *st) __attribute__((noreturn, visibility("hidden")));

static inline void pocket_flush_icache(void *start, size_t len) {
    (void)start;
    (void)len;
}

#elif defined(__aarch64__)

#define POCKET_AUDIT_ARCH AUDIT_ARCH_AARCH64
#define POCKET_USER_ADDR_LIMIT 0x0000fffffffff000ULL

struct pocket_kernel_stat {
    uint64_t st_dev;
    uint64_t st_ino;
    uint32_t st_mode;
    uint32_t st_nlink;
    uint32_t st_uid;
    uint32_t st_gid;
    uint64_t st_rdev;
    uint64_t __pad1;
    int64_t st_size;
    int32_t st_blksize;
    int32_t __pad2;
    int64_t st_blocks;
    int64_t st_atime;
    uint64_t st_atime_nsec;
    int64_t st_mtime;
    uint64_t st_mtime_nsec;
    int64_t st_ctime;
    uint64_t st_ctime_nsec;
    uint32_t __unused4;
    uint32_t __unused5;
};

struct pocket_sigcontext {
    uint64_t fault_address;
    uint64_t regs[31];
    uint64_t sp;
    uint64_t pc;
    uint64_t pstate;
    uint8_t __reserved[4096] __attribute__((aligned(16)));
};

struct pocket_ucontext {
    unsigned long uc_flags;
    struct pocket_ucontext *uc_link;
    struct pocket_sigaltstack uc_stack;
    struct pocket_sigset uc_sigmask;
    uint8_t __pad[128 - sizeof(struct pocket_sigset)];
    struct pocket_sigcontext uc_mcontext;
};

struct pocket_resume_state {
    uint64_t x[31];
    uint64_t sp, pc, pstate;
};

static inline void pocket_resume_capture(const struct pocket_ucontext *uc, struct pocket_resume_state *st) {
    for (int i = 0; i < 31; i++) st->x[i] = uc->uc_mcontext.regs[i];
    st->sp = uc->uc_mcontext.sp;
    st->pc = uc->uc_mcontext.pc;
    st->pstate = uc->uc_mcontext.pstate;
}

static inline void pocket_resume_prepare_thread_child(const struct pocket_ucontext *uc,
                                                      struct pocket_resume_state *st, uint64_t child_sp) {
    pocket_resume_capture(uc, st);
    st->x[0] = 0;
    st->sp = child_sp;
}

static inline long pocket_uc_nr(const struct pocket_ucontext *uc) {
    return (long)uc->uc_mcontext.regs[8];
}

static inline uint64_t pocket_uc_arg(const struct pocket_ucontext *uc, int idx) {
    if (idx < 0 || idx > 5) return 0;
    return uc->uc_mcontext.regs[idx];
}

static inline void pocket_uc_set_ret(struct pocket_ucontext *uc, long val) {
    uc->uc_mcontext.regs[0] = (uint64_t)val;
}

static inline uint64_t pocket_uc_pc(const struct pocket_ucontext *uc) {
    return uc->uc_mcontext.pc;
}

static inline uint64_t pocket_uc_sp(const struct pocket_ucontext *uc) {
    return uc->uc_mcontext.sp;
}

static inline void pocket_uc_set_sp(struct pocket_ucontext *uc, uint64_t sp) {
    uc->uc_mcontext.sp = sp;
}

extern char pocket_trampoline_start[] __attribute__((visibility("hidden")));
extern char pocket_trampoline_end[] __attribute__((visibility("hidden")));
extern long pocket_raw_syscall6(long nr, long a0, long a1, long a2, long a3, long a4, long a5) __attribute__((visibility("hidden")));
extern void pocket_switch_and_call(void *new_sp, void (*fn)(void *), void *arg) __attribute__((noreturn, visibility("hidden")));
extern void pocket_enter_guest(uint64_t entry, uint64_t guest_sp) __attribute__((noreturn, visibility("hidden")));
extern long pocket_clone_thread_raw(long flags, void *child_stack, void *ptid, void *ctid, long tls) __attribute__((visibility("hidden")));
extern void pocket_resume_guest(const struct pocket_resume_state *st) __attribute__((noreturn, visibility("hidden")));

static inline void pocket_flush_icache(void *start, size_t len) {
    uintptr_t p = (uintptr_t)start & ~(uintptr_t)63;
    uintptr_t end = (uintptr_t)start + len;
    for (uintptr_t cur = p; cur < end; cur += 64) {
        __asm__ volatile("dc cvau, %0" :: "r"(cur) : "memory");
    }
    __asm__ volatile("dsb ish" ::: "memory");
    for (uintptr_t cur = p; cur < end; cur += 64) {
        __asm__ volatile("ic ivau, %0" :: "r"(cur) : "memory");
    }
    __asm__ volatile("dsb ish\n\tisb" ::: "memory");
}

#else
#error "Unsupported architecture"
#endif

static inline long raw_sys0(long nr) {
    return pocket_raw_syscall6(nr, 0, 0, 0, 0, 0, 0);
}
static inline long raw_sys1(long nr, long a0) {
    return pocket_raw_syscall6(nr, a0, 0, 0, 0, 0, 0);
}
static inline long raw_sys2(long nr, long a0, long a1) {
    return pocket_raw_syscall6(nr, a0, a1, 0, 0, 0, 0);
}
static inline long raw_sys3(long nr, long a0, long a1, long a2) {
    return pocket_raw_syscall6(nr, a0, a1, a2, 0, 0, 0);
}
static inline long raw_sys4(long nr, long a0, long a1, long a2, long a3) {
    return pocket_raw_syscall6(nr, a0, a1, a2, a3, 0, 0);
}
static inline long raw_sys5(long nr, long a0, long a1, long a2, long a3, long a4) {
    return pocket_raw_syscall6(nr, a0, a1, a2, a3, a4, 0);
}
static inline long raw_sys6(long nr, long a0, long a1, long a2, long a3, long a4, long a5) {
    return pocket_raw_syscall6(nr, a0, a1, a2, a3, a4, a5);
}

#endif
