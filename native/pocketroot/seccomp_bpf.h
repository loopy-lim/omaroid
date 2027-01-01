#ifndef POCKETROOT_SECCOMP_BPF_H
#define POCKETROOT_SECCOMP_BPF_H

#include "state.h"

#define POCKET_BPF_MAX_INSNS 384

struct pocket_bpf_builder {
    struct sock_filter insns[POCKET_BPF_MAX_INSNS];
    uint16_t count;
};

static inline void bpf_emit(struct pocket_bpf_builder *b, uint16_t code, uint8_t jt, uint8_t jf, uint32_t k) {
    if (b->count >= POCKET_BPF_MAX_INSNS) pr_die_msg("bpf overflow", 91);
    b->insns[b->count].code = code;
    b->insns[b->count].jt = jt;
    b->insns[b->count].jf = jf;
    b->insns[b->count].k = k;
    b->count++;
}

static inline void bpf_trap_if_nr(struct pocket_bpf_builder *b, uint32_t nr) {
    bpf_emit(b, BPF_JMP | BPF_JEQ | BPF_K, 0, 1, nr);
    bpf_emit(b, BPF_RET | BPF_K, 0, 0, SECCOMP_RET_TRAP | POCKETROOT_TRAP_TAG);
}

static inline void bpf_errno_if_nr(struct pocket_bpf_builder *b, uint32_t nr, uint32_t err) {
    bpf_emit(b, BPF_JMP | BPF_JEQ | BPF_K, 0, 1, nr);
    bpf_emit(b, BPF_RET | BPF_K, 0, 0, SECCOMP_RET_ERRNO | err);
}

static inline int pocket_install_seccomp(void) {
    uint64_t t_start = (uint64_t)(uintptr_t)pocket_trampoline_start;
    uint64_t t_end = (uint64_t)(uintptr_t)pocket_trampoline_end;
    uint32_t start_lo = (uint32_t)(t_start & 0xFFFFFFFFULL);
    uint32_t start_hi = (uint32_t)(t_start >> 32);
    uint32_t end_lo = (uint32_t)(t_end & 0xFFFFFFFFULL);
    uint32_t end_hi = (uint32_t)(t_end >> 32);

    if (start_hi != end_hi) return -EINVAL;

    struct pocket_bpf_builder b;
    b.count = 0;

    bpf_emit(&b, BPF_LD | BPF_W | BPF_ABS, 0, 0, (uint32_t)offsetof(struct seccomp_data, arch));
    bpf_emit(&b, BPF_JMP | BPF_JEQ | BPF_K, 1, 0, POCKET_AUDIT_ARCH);
    bpf_emit(&b, BPF_RET | BPF_K, 0, 0, SECCOMP_RET_ERRNO | ENOSYS);

    bpf_emit(&b, BPF_LD | BPF_W | BPF_ABS, 0, 0, (uint32_t)(offsetof(struct seccomp_data, instruction_pointer) + 4));
    bpf_emit(&b, BPF_JMP | BPF_JEQ | BPF_K, 0, 4, start_hi);
    bpf_emit(&b, BPF_LD | BPF_W | BPF_ABS, 0, 0, (uint32_t)offsetof(struct seccomp_data, instruction_pointer));
    bpf_emit(&b, BPF_JMP | BPF_JGE | BPF_K, 0, 2, start_lo);
    bpf_emit(&b, BPF_JMP | BPF_JGT | BPF_K, 1, 0, end_lo);
    bpf_emit(&b, BPF_RET | BPF_K, 0, 0, SECCOMP_RET_ALLOW);

    bpf_emit(&b, BPF_LD | BPF_W | BPF_ABS, 0, 0, (uint32_t)offsetof(struct seccomp_data, nr));

#if defined(__x86_64__)
    bpf_emit(&b, BPF_JMP | BPF_JGE | BPF_K, 0, 1, 0x40000000U);
    bpf_emit(&b, BPF_RET | BPF_K, 0, 0, SECCOMP_RET_ERRNO | ENOSYS);
#endif

#ifdef __NR_io_uring_setup
    bpf_errno_if_nr(&b, __NR_io_uring_setup, ENOSYS);
#endif
#ifdef __NR_io_uring_enter
    bpf_errno_if_nr(&b, __NR_io_uring_enter, ENOSYS);
#endif
#ifdef __NR_io_uring_register
    bpf_errno_if_nr(&b, __NR_io_uring_register, ENOSYS);
#endif
#ifdef __NR_name_to_handle_at
    bpf_errno_if_nr(&b, __NR_name_to_handle_at, EOPNOTSUPP);
#endif

    bpf_trap_if_nr(&b, __NR_openat);
#ifdef __NR_openat2
    bpf_trap_if_nr(&b, __NR_openat2);
#endif
    bpf_trap_if_nr(&b, __NR_newfstatat);
#ifdef __NR_statx
    bpf_trap_if_nr(&b, __NR_statx);
#endif
    bpf_trap_if_nr(&b, __NR_fstat);
    bpf_trap_if_nr(&b, __NR_faccessat);
#ifdef __NR_faccessat2
    bpf_trap_if_nr(&b, __NR_faccessat2);
#endif
    bpf_trap_if_nr(&b, __NR_readlinkat);
    bpf_trap_if_nr(&b, __NR_mkdirat);
    bpf_trap_if_nr(&b, __NR_unlinkat);
#ifdef __NR_renameat
    bpf_trap_if_nr(&b, __NR_renameat);
#endif
#ifdef __NR_renameat2
    bpf_trap_if_nr(&b, __NR_renameat2);
#endif
    bpf_trap_if_nr(&b, __NR_symlinkat);
    bpf_trap_if_nr(&b, __NR_linkat);
    bpf_trap_if_nr(&b, __NR_fchmodat);
#ifdef __NR_fchmodat2
    bpf_trap_if_nr(&b, __NR_fchmodat2);
#endif
    bpf_trap_if_nr(&b, __NR_fchownat);
    bpf_trap_if_nr(&b, __NR_fchown);
    bpf_trap_if_nr(&b, __NR_utimensat);
    bpf_trap_if_nr(&b, __NR_mknodat);
    bpf_trap_if_nr(&b, __NR_truncate);
    bpf_trap_if_nr(&b, __NR_statfs);
    bpf_trap_if_nr(&b, __NR_chdir);
    bpf_trap_if_nr(&b, __NR_chroot);
    bpf_trap_if_nr(&b, __NR_getcwd);
    bpf_trap_if_nr(&b, __NR_execve);
#ifdef __NR_execveat
    bpf_trap_if_nr(&b, __NR_execveat);
#endif
    bpf_trap_if_nr(&b, __NR_connect);
    bpf_trap_if_nr(&b, __NR_bind);
    bpf_trap_if_nr(&b, __NR_inotify_add_watch);
    bpf_trap_if_nr(&b, __NR_getxattr);
    bpf_trap_if_nr(&b, __NR_lgetxattr);
    bpf_trap_if_nr(&b, __NR_setxattr);
    bpf_trap_if_nr(&b, __NR_lsetxattr);
    bpf_trap_if_nr(&b, __NR_listxattr);
    bpf_trap_if_nr(&b, __NR_llistxattr);
    bpf_trap_if_nr(&b, __NR_removexattr);
    bpf_trap_if_nr(&b, __NR_lremovexattr);

#ifdef __NR_clone3
    bpf_errno_if_nr(&b, __NR_clone3, ENOSYS);
#endif
    bpf_emit(&b, BPF_JMP | BPF_JEQ | BPF_K, 0, 6, __NR_clone);
    bpf_emit(&b, BPF_LD | BPF_W | BPF_ABS, 0, 0, (uint32_t)offsetof(struct seccomp_data, args[0]));
    bpf_emit(&b, BPF_JMP | BPF_JSET | BPF_K, 0, 1, CLONE_THREAD);
    bpf_emit(&b, BPF_RET | BPF_K, 0, 0, SECCOMP_RET_TRAP | POCKETROOT_TRAP_TAG);
    bpf_emit(&b, BPF_JMP | BPF_JSET | BPF_K, 0, 1, CLONE_VFORK | CLONE_VM);
    bpf_emit(&b, BPF_RET | BPF_K, 0, 0, SECCOMP_RET_TRAP | POCKETROOT_TRAP_TAG);
    bpf_emit(&b, BPF_RET | BPF_K, 0, 0, SECCOMP_RET_ALLOW);
    bpf_emit(&b, BPF_LD | BPF_W | BPF_ABS, 0, 0, (uint32_t)offsetof(struct seccomp_data, nr));

    bpf_trap_if_nr(&b, __NR_rt_sigaction);
    bpf_trap_if_nr(&b, __NR_rt_sigprocmask);
    bpf_trap_if_nr(&b, __NR_sigaltstack);
#ifdef __NR_rseq
    bpf_errno_if_nr(&b, __NR_rseq, ENOSYS);
#endif

    if (g_pocket.fake_uname_enabled) {
        bpf_trap_if_nr(&b, __NR_uname);
    }

    if (g_pocket.fake_id_enabled) {
        bpf_trap_if_nr(&b, __NR_getuid);
        bpf_trap_if_nr(&b, __NR_geteuid);
        bpf_trap_if_nr(&b, __NR_getresuid);
        bpf_trap_if_nr(&b, __NR_getgid);
        bpf_trap_if_nr(&b, __NR_getegid);
        bpf_trap_if_nr(&b, __NR_getresgid);
        bpf_trap_if_nr(&b, __NR_setuid);
        bpf_trap_if_nr(&b, __NR_setgid);
        bpf_trap_if_nr(&b, __NR_setreuid);
        bpf_trap_if_nr(&b, __NR_setregid);
        bpf_trap_if_nr(&b, __NR_setresuid);
        bpf_trap_if_nr(&b, __NR_setresgid);
        bpf_trap_if_nr(&b, __NR_setfsuid);
        bpf_trap_if_nr(&b, __NR_setfsgid);
        bpf_trap_if_nr(&b, __NR_setgroups);
    }

#if defined(__x86_64__)
    bpf_trap_if_nr(&b, __NR_open);
    bpf_trap_if_nr(&b, __NR_creat);
    bpf_trap_if_nr(&b, __NR_stat);
    bpf_trap_if_nr(&b, __NR_lstat);
    bpf_trap_if_nr(&b, __NR_access);
    bpf_trap_if_nr(&b, __NR_readlink);
    bpf_trap_if_nr(&b, __NR_mkdir);
    bpf_trap_if_nr(&b, __NR_rmdir);
    bpf_trap_if_nr(&b, __NR_unlink);
    bpf_trap_if_nr(&b, __NR_rename);
    bpf_trap_if_nr(&b, __NR_symlink);
    bpf_trap_if_nr(&b, __NR_link);
    bpf_trap_if_nr(&b, __NR_chmod);
    bpf_trap_if_nr(&b, __NR_chown);
    bpf_trap_if_nr(&b, __NR_lchown);
    bpf_trap_if_nr(&b, __NR_utime);
    bpf_trap_if_nr(&b, __NR_utimes);
#ifdef __NR_futimesat
    bpf_trap_if_nr(&b, __NR_futimesat);
#endif
    bpf_trap_if_nr(&b, __NR_vfork);
#endif

    bpf_emit(&b, BPF_RET | BPF_K, 0, 0, SECCOMP_RET_ALLOW);

    long r = raw_sys5(__NR_prctl, PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0);
    if (r < 0) return (int)r;

    struct sock_fprog prog;
    prog.len = b.count;
    prog.filter = b.insns;
    r = raw_sys3(__NR_seccomp, SECCOMP_SET_MODE_FILTER, 0, (long)&prog);
    if (r < 0) {
        r = raw_sys3(__NR_prctl, PR_SET_SECCOMP, SECCOMP_MODE_FILTER, (long)&prog);
    }
    return (int)r;
}

#endif
