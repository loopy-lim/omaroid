#ifndef POCKETROOT_DISPATCH_H
#define POCKETROOT_DISPATCH_H

#include "elf_loader.h"

static inline void pocket_patch_stat_ids(struct pocket_kernel_stat *st) {
    if (!g_pocket.fake_id_enabled || !st) return;
    if (st->st_uid == g_pocket.real_uid) st->st_uid = g_pocket.fake_uid;
    if (st->st_gid == g_pocket.real_gid) st->st_gid = g_pocket.fake_gid;
}

static inline void pocket_patch_statx_ids(struct statx *stx) {
    if (!g_pocket.fake_id_enabled || !stx) return;
    if ((stx->stx_mask & STATX_UID) && stx->stx_uid == g_pocket.real_uid) stx->stx_uid = g_pocket.fake_uid;
    if ((stx->stx_mask & STATX_GID) && stx->stx_gid == g_pocket.real_gid) stx->stx_gid = g_pocket.fake_gid;
}

static __attribute__((noinline)) long pocket_handle_sockaddr_syscall(long nr, int fd, const void *addr_ptr, uint32_t addrlen) {
    if (!addr_ptr || addrlen < 2) {
        return raw_sys3(nr, fd, (long)addr_ptr, addrlen);
    }
    if (pocket_bad_user_ptr(addr_ptr)) return -EFAULT;
    struct sockaddr_un un;
    pr_memset(&un, 0, sizeof(un));
    size_t copy_len = addrlen;
    if (copy_len > sizeof(un)) copy_len = sizeof(un);
    int cr_un = pocket_copy_from_user(&un, addr_ptr, copy_len);
    if (cr_un < 0) return cr_un;
    if (un.sun_family != AF_UNIX || addrlen <= (uint32_t)offsetof(struct sockaddr_un, sun_path)) {
        return raw_sys3(nr, fd, (long)addr_ptr, addrlen);
    }
    if (un.sun_path[0] == '\0') {
        return raw_sys3(nr, fd, (long)addr_ptr, addrlen);
    }

    size_t max_in = addrlen - (uint32_t)offsetof(struct sockaddr_un, sun_path);
    if (max_in >= sizeof(un.sun_path)) max_in = sizeof(un.sun_path) - 1;
    char guest_path[sizeof(un.sun_path) + 1];
    size_t n = 0;
    while (n < max_in && un.sun_path[n]) {
        guest_path[n] = un.sun_path[n];
        n++;
    }
    guest_path[n] = '\0';

    struct pocket_scratch_slot *slot = pocket_acquire_scratch();
    if (!slot) return -ENOMEM;
    int follow = (nr == __NR_connect);
    int cr = pocket_canonicalize_slot(slot, AT_FDCWD, guest_path, follow, NULL, 0, slot->host1, PATH_MAX);
    if (cr < 0) {
        pocket_release_scratch(slot);
        return cr;
    }

    size_t hlen = pr_strlen(slot->host1);
    if (hlen >= sizeof(un.sun_path)) {
        pocket_release_scratch(slot);
        return -ENAMETOOLONG;
    }

    struct sockaddr_un host_un;
    pr_memset(&host_un, 0, sizeof(host_un));
    host_un.sun_family = AF_UNIX;
    pr_memcpy(host_un.sun_path, slot->host1, hlen + 1);
    pocket_release_scratch(slot);
    uint32_t host_len = (uint32_t)(offsetof(struct sockaddr_un, sun_path) + hlen + 1);
    return raw_sys3(nr, fd, (long)&host_un, host_len);
}

static __attribute__((noinline)) long pocket_handle_readlinkat(int dirfd, const char *path, char *buf, size_t bufsiz) {
    if (pocket_bad_user_ptr(path) || pocket_bad_user_ptr(buf)) return -EFAULT;
    struct pocket_scratch_slot *slot = pocket_acquire_scratch();
    if (!slot) return -ENOMEM;

    int cr = pocket_canonicalize_slot(slot, dirfd, path, 0, slot->host1, PATH_MAX, slot->host2, PATH_MAX);
    if (cr < 0) {
        pocket_release_scratch(slot);
        return cr;
    }

    if (pocket_is_proc_any_root(slot->host1)) {
        size_t copy = bufsiz > 0 ? 1 : 0;
        if (copy) {
            int wr = pocket_copy_to_user(buf, "/", 1);
            if (wr < 0) { pocket_release_scratch(slot); return wr; }
        }
        pocket_release_scratch(slot);
        return (long)copy;
    }

    if (pocket_is_proc_self_exe(slot->host1) && g_pocket.guest_exe[0] != '\0') {
        size_t len = pr_strlen(g_pocket.guest_exe);
        size_t copy = len < bufsiz ? len : bufsiz;
        if (copy > 0) {
            int wr = pocket_copy_to_user(buf, g_pocket.guest_exe, copy);
            if (wr < 0) { pocket_release_scratch(slot); return wr; }
        }
        pocket_release_scratch(slot);
        return (long)copy;
    }

    if (pocket_is_proc_any_exe(slot->host1)) {
        long r = raw_sys4(__NR_readlinkat, AT_FDCWD, (long)slot->host2, (long)slot->aux, PATH_MAX - 1);
        if (r < 0) {
            pocket_release_scratch(slot);
            return r;
        }
        slot->aux[r] = '\0';
        if (slot->aux[0] == '/' &&
            pocket_detranslate_host_to_guest(slot->aux, slot->host1, PATH_MAX) == 0) {
            size_t len = pr_strlen(slot->host1);
            size_t copy = len < bufsiz ? len : bufsiz;
            if (copy > 0) {
                int wr = pocket_copy_to_user(buf, slot->host1, copy);
                if (wr < 0) { pocket_release_scratch(slot); return wr; }
            }
            pocket_release_scratch(slot);
            return (long)copy;
        }
        size_t copy = (size_t)r < bufsiz ? (size_t)r : bufsiz;
        if (copy > 0) {
            int wr = pocket_copy_to_user(buf, slot->aux, copy);
            if (wr < 0) { pocket_release_scratch(slot); return wr; }
        }
        pocket_release_scratch(slot);
        return (long)copy;
    }

    if (pocket_is_proc_magic_link(slot->host1)) {
        long r = raw_sys4(__NR_readlinkat, AT_FDCWD, (long)slot->host2, (long)slot->aux, PATH_MAX - 1);
        if (r < 0) {
            pocket_release_scratch(slot);
            return r;
        }
        slot->aux[r] = '\0';
        if (slot->aux[0] == '/' &&
            pocket_detranslate_host_to_guest(slot->aux, slot->host1, PATH_MAX) == 0) {
            size_t len = pr_strlen(slot->host1);
            size_t copy = len < bufsiz ? len : bufsiz;
            if (copy > 0) {
                int wr = pocket_copy_to_user(buf, slot->host1, copy);
                if (wr < 0) { pocket_release_scratch(slot); return wr; }
            }
            pocket_release_scratch(slot);
            return (long)copy;
        }
        size_t copy = (size_t)r < bufsiz ? (size_t)r : bufsiz;
        if (copy > 0) {
            int wr = pocket_copy_to_user(buf, slot->aux, copy);
            if (wr < 0) { pocket_release_scratch(slot); return wr; }
        }
        pocket_release_scratch(slot);
        return (long)copy;
    }

    long r = raw_sys4(__NR_readlinkat, AT_FDCWD, (long)slot->host2, (long)buf, (long)bufsiz);
    pocket_release_scratch(slot);
    return r;
}

static __attribute__((noinline)) long pocket_handle_linkat(int olddirfd, const char *oldpath,
                                                           int newdirfd, const char *newpath, int flags) {
    struct pocket_scratch_slot *slot = pocket_acquire_scratch();
    if (!slot) return -ENOMEM;
    int follow_old = (flags & AT_SYMLINK_FOLLOW) != 0;
    int r1 = pocket_canonicalize_slot(slot, olddirfd, oldpath, follow_old, slot->aux, PATH_MAX, slot->host1, PATH_MAX);
    if (r1 < 0) {
        pocket_release_scratch(slot);
        return r1;
    }
    int r2 = pocket_canonicalize_slot(slot, newdirfd, newpath, 0, NULL, 0, slot->host2, PATH_MAX);
    if (r2 < 0) {
        pocket_release_scratch(slot);
        return r2;
    }

    long r = raw_sys5(__NR_linkat, AT_FDCWD, (long)slot->host1, AT_FDCWD, (long)slot->host2, flags & ~AT_EMPTY_PATH);
    if (r < 0 && g_pocket.link2symlink && (r == -EPERM || r == -EACCES || r == -EXDEV)) {
        r = raw_sys3(__NR_symlinkat, (long)slot->aux, AT_FDCWD, (long)slot->host2);
    }
    pocket_release_scratch(slot);
    return r;
}

static void pocket_reclaim_thread_alts(void) {
    long mytid = raw_sys0(__NR_gettid);
    for (int i = 0; i < POCKET_MAX_THREAD_ALTS; i++) {
        if (__atomic_load_n(&g_pocket.thread_alts[i].state, __ATOMIC_ACQUIRE) != 2) continue;
        long tid = __atomic_load_n(&g_pocket.thread_alts[i].tid, __ATOMIC_ACQUIRE);
        if (tid <= 0 || tid == mytid) continue;
        char path[64];
        pr_memcpy(path, "/proc/self/task/", 16);
        char num[24];
        size_t nl = pr_fmt_u64(num, (uint64_t)tid);
        pr_memcpy(path + 16, num, nl + 1);
        long fd = raw_sys4(__NR_openat, AT_FDCWD, (long)path, O_RDONLY | O_DIRECTORY | O_CLOEXEC, 0);
        if (fd >= 0) {
            raw_sys1(__NR_close, fd);
            continue;
        }
        if (fd != -ENOENT) continue;
        int expected = 2;
        __atomic_compare_exchange_n(&g_pocket.thread_alts[i].state, &expected, 0, 0, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE);
    }
}

static struct pocket_thread_alt *pocket_find_free_thread_alt(void) {
    for (int i = 0; i < POCKET_MAX_THREAD_ALTS; i++) {
        int expected = 0;
        if (__atomic_compare_exchange_n(&g_pocket.thread_alts[i].state, &expected, 1, 0,
                                        __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE)) {
            return &g_pocket.thread_alts[i];
        }
    }
    return NULL;
}

static __attribute__((noinline)) long pocket_handle_clone_thread(struct pocket_ucontext *uc) {
    uint64_t a0 = pocket_uc_arg(uc, 0);
    uint64_t a1 = pocket_uc_arg(uc, 1);
    uint64_t a2 = pocket_uc_arg(uc, 2);
    uint64_t a3 = pocket_uc_arg(uc, 3);
    uint64_t a4 = pocket_uc_arg(uc, 4);
    if (a1 == 0) return -EINVAL;

    struct pocket_thread_alt *slot = pocket_find_free_thread_alt();
    if (!slot) {
        pocket_reclaim_thread_alts();
        slot = pocket_find_free_thread_alt();
    }
    if (!slot) {
        return -EAGAIN;
    }
    if (!slot->base) {
        long map = raw_sys6(__NR_mmap, 0, POCKET_THREAD_ALT_TOTAL, PROT_READ | PROT_WRITE,
                            MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (map < 0) {
            __atomic_store_n(&slot->state, 0, __ATOMIC_RELEASE);
            return map;
        }
        slot->base = (uint8_t *)(uintptr_t)map;
    }

    uint8_t *base = slot->base;
    struct pocket_thread_start_record *rec = (struct pocket_thread_start_record *)(void *)base;
    pocket_resume_prepare_thread_child(uc, &rec->regs, a1);
    uint64_t bootstrap_sp = (uint64_t)(uintptr_t)(base + POCKET_THREAD_ALT_TOTAL) - 16;
    *(uint64_t *)(uintptr_t)bootstrap_sp = (uint64_t)(uintptr_t)rec;

    long tid = pocket_clone_thread_raw((long)a0, (void *)(uintptr_t)bootstrap_sp,
                                       (void *)(uintptr_t)a2, (void *)(uintptr_t)a3, (long)a4);
    if (tid < 0) {
        __atomic_store_n(&slot->state, 0, __ATOMIC_RELEASE);
        return tid;
    }
    __atomic_store_n(&slot->tid, tid, __ATOMIC_RELAXED);
    __atomic_store_n(&slot->state, 2, __ATOMIC_RELEASE);
    return tid;
}

static inline long pocket_handle_clone(struct pocket_ucontext *uc) {
    uint64_t a0 = pocket_uc_arg(uc, 0);
    uint64_t a1 = pocket_uc_arg(uc, 1);
    uint64_t a2 = pocket_uc_arg(uc, 2);
    uint64_t a3 = pocket_uc_arg(uc, 3);
    uint64_t a4 = pocket_uc_arg(uc, 4);

    if ((a0 & CLONE_VFORK) || ((a0 & CLONE_VM) && !(a0 & CLONE_THREAD))) {
        uint64_t safe_flags = a0 & ~((uint64_t)CLONE_VM | (uint64_t)CLONE_VFORK);
        long r = raw_sys5(__NR_clone, (long)safe_flags, 0, (long)a2, (long)a3, (long)a4);
        if (r == 0 && a1 != 0) {
            pocket_uc_set_sp(uc, a1);
        }
        return r;
    }
    return raw_sys5(__NR_clone, (long)a0, (long)a1, (long)a2, (long)a3, (long)a4);
}

static inline long pocket_handle_rt_sigaction(int sig, const struct pocket_sigaction *act,
                                              struct pocket_sigaction *oldact, size_t sigsetsize) {
    if (sig != SIGSYS && sig != POCKET_EXIT_THREAD_SIG) {
        return raw_sys4(__NR_rt_sigaction, sig, (long)act, (long)oldact, (long)sigsetsize);
    }
    if (sig == POCKET_EXIT_THREAD_SIG) return 0;
    if (oldact) {
        struct pocket_sigaction old;
        pr_memset(&old, 0, sizeof(old));
        if (g_pocket.guest_sigsys_installed) {
            pr_memcpy(&old, &g_pocket.guest_sigsys_action, sizeof(old));
        }
        int wr = pocket_copy_to_user(oldact, &old, sizeof(old));
        if (wr < 0) return wr;
    }
    if (act) {
        struct pocket_sigaction in;
        int rd = pocket_copy_from_user(&in, act, sizeof(in));
        if (rd < 0) return rd;
        pr_memcpy(&g_pocket.guest_sigsys_action, &in, sizeof(in));
        g_pocket.guest_sigsys_installed = 1;
    }
    return 0;
}

static inline long pocket_handle_rt_sigprocmask(struct pocket_ucontext *uc, int how,
                                                const struct pocket_sigset *set,
                                                struct pocket_sigset *oldset, size_t sigsetsize) {
    if (sigsetsize != 8) return -EINVAL;
    uint64_t hidden = (1ULL << (SIGSYS - 1)) | (1ULL << (POCKET_EXIT_THREAD_SIG - 1));
    uint64_t cur = uc->uc_sigmask.val[0] & ~hidden;
    if (oldset) {
        struct pocket_sigset old;
        old.val[0] = cur;
        int wr = pocket_copy_to_user(oldset, &old, sizeof(old));
        if (wr < 0) return wr;
    }
    if (!set) {
        uc->uc_sigmask.val[0] = cur;
        return 0;
    }
    struct pocket_sigset raw_set;
    int rd = pocket_copy_from_user(&raw_set, set, sizeof(raw_set));
    if (rd < 0) return rd;
    uint64_t bits = raw_set.val[0] & ~hidden;
    uint64_t next;
    switch (how) {
    case SIG_BLOCK: next = cur | bits; break;
    case SIG_UNBLOCK: next = cur & ~bits; break;
    case SIG_SETMASK: next = bits; break;
    default: return -EINVAL;
    }
    next &= ~hidden;
    uc->uc_sigmask.val[0] = next;
    struct pocket_sigset applied;
    applied.val[0] = next;
    raw_sys4(__NR_rt_sigprocmask, SIG_SETMASK, (long)&applied, 0, 8);
    return 0;
}

static inline long pocket_handle_sigaltstack(const struct pocket_sigaltstack *ss,
                                             struct pocket_sigaltstack *old_ss) {
    if (old_ss) {
        struct pocket_sigaltstack out = g_pocket.guest_sigaltstack;
        int wr = pocket_copy_to_user(old_ss, &out, sizeof(out));
        if (wr < 0) return wr;
    }
    if (ss) {
        struct pocket_sigaltstack in;
        int rd = pocket_copy_from_user(&in, ss, sizeof(in));
        if (rd < 0) return rd;
        if ((in.ss_flags & ~(SS_DISABLE | 0x80000000)) != 0) return -EINVAL;
        if (in.ss_flags & SS_DISABLE) {
            g_pocket.guest_sigaltstack.ss_sp = NULL;
            g_pocket.guest_sigaltstack.ss_flags = SS_DISABLE;
            g_pocket.guest_sigaltstack.ss_size = 0;
        } else {
            if (in.ss_size < 2048) return -ENOMEM;
            g_pocket.guest_sigaltstack.ss_sp = in.ss_sp;
            g_pocket.guest_sigaltstack.ss_flags = 0;
            g_pocket.guest_sigaltstack.ss_size = in.ss_size;
        }
    }
    return 0;
}

static inline int pocket_user_empty_string(const char *path) {
    if (pocket_bad_user_ptr(path)) return 0;
    char c = 1;
    if (pocket_copy_from_user(&c, path, 1) < 0) return 0;
    return c == '\0';
}

static __attribute__((noinline)) long pocket_dispatch_path1(long nr, struct pocket_ucontext *uc) {
    uint64_t a0 = pocket_uc_arg(uc, 0);
    uint64_t a1 = pocket_uc_arg(uc, 1);
    uint64_t a2 = pocket_uc_arg(uc, 2);
    uint64_t a3 = pocket_uc_arg(uc, 3);
    uint64_t a4 = pocket_uc_arg(uc, 4);

    struct pocket_scratch_slot *slot = pocket_acquire_scratch();
    if (!slot) return -ENOMEM;
    char *host1 = slot->host1;
    char *host2 = slot->host2;
    long r = -ENOSYS;
    int cr;

    switch (nr) {
    case __NR_openat: {
        int flags = (int)a2;
        int follow = (flags & O_NOFOLLOW) == 0 && !((flags & (O_CREAT | O_EXCL)) == (O_CREAT | O_EXCL));
        cr = pocket_canonicalize_slot(slot, (int)a0, (const char *)(uintptr_t)a1, follow, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys4(__NR_openat, AT_FDCWD, (long)host1, (long)a2, (long)a3);
        break;
    }
#ifdef __NR_openat2
    case __NR_openat2: {
        struct pocket_open_how how;
        size_t sz = (size_t)a3;
        if (pocket_bad_user_ptr((const void *)(uintptr_t)a2)) { r = -EFAULT; break; }
        if (sz < sizeof(how)) { r = -EINVAL; break; }
        cr = pocket_copy_from_user(&how, (const void *)(uintptr_t)a2, sizeof(how));
        if (cr < 0) { r = cr; break; }
        if ((how.resolve & ~RESOLVE_NO_SYMLINKS) != 0) { r = -ENOSYS; break; }
        int no_sym = (how.resolve & RESOLVE_NO_SYMLINKS) != 0;
        uint64_t flags = how.flags;
        int follow = !no_sym && (flags & O_NOFOLLOW) == 0 && !((flags & (O_CREAT | O_EXCL)) == (O_CREAT | O_EXCL));
        cr = pocket_canonicalize_in_slot(slot, (int)a0, (const char *)(uintptr_t)a1, follow, no_sym, NULL, 0, host1, PATH_MAX);
        if (cr < 0) { r = cr; break; }
        struct pocket_open_how clean_how = how;
        clean_how.resolve = 0;
        r = raw_sys4(__NR_openat2, AT_FDCWD, (long)host1, (long)&clean_how, sizeof(clean_how));
        break;
    }
#endif
    case __NR_newfstatat: {
        const char *path = (const char *)(uintptr_t)a1;
        struct pocket_kernel_stat *st = (struct pocket_kernel_stat *)(uintptr_t)a2;
        int flags = (int)a3;
        if ((flags & AT_EMPTY_PATH) && pocket_user_empty_string(path)) {
            r = raw_sys4(__NR_newfstatat, (long)a0, (long)path, (long)st, flags);
        } else {
            int follow = (flags & AT_SYMLINK_NOFOLLOW) == 0;
            cr = pocket_canonicalize_slot(slot, (int)a0, path, follow, NULL, 0, host1, PATH_MAX);
            r = cr < 0 ? cr : raw_sys4(__NR_newfstatat, AT_FDCWD, (long)host1, (long)st, flags);
        }
        if (r == 0) pocket_patch_stat_ids(st);
        break;
    }
#ifdef __NR_statx
    case __NR_statx: {
        const char *path = (const char *)(uintptr_t)a1;
        int flags = (int)a2;
        struct statx *stx = (struct statx *)(uintptr_t)a4;
        if ((flags & AT_EMPTY_PATH) && pocket_user_empty_string(path)) {
            r = raw_sys5(__NR_statx, (long)a0, (long)path, flags, (long)a3, (long)stx);
        } else {
            int follow = (flags & AT_SYMLINK_NOFOLLOW) == 0;
            cr = pocket_canonicalize_slot(slot, (int)a0, path, follow, NULL, 0, host1, PATH_MAX);
            r = cr < 0 ? cr : raw_sys5(__NR_statx, AT_FDCWD, (long)host1, flags, (long)a3, (long)stx);
        }
        if (r == 0) pocket_patch_statx_ids(stx);
        break;
    }
#endif
    case __NR_faccessat:
        cr = pocket_canonicalize_slot(slot, (int)a0, (const char *)(uintptr_t)a1, 1, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys3(__NR_faccessat, AT_FDCWD, (long)host1, (long)a2);
        break;
#ifdef __NR_faccessat2
    case __NR_faccessat2:
        cr = pocket_canonicalize_slot(slot, (int)a0, (const char *)(uintptr_t)a1, ((int)a3 & AT_SYMLINK_NOFOLLOW) == 0, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys4(__NR_faccessat2, AT_FDCWD, (long)host1, (long)a2, (long)a3);
        break;
#endif
    case __NR_mkdirat:
        cr = pocket_canonicalize_slot(slot, (int)a0, (const char *)(uintptr_t)a1, 0, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys3(__NR_mkdirat, AT_FDCWD, (long)host1, (long)a2);
        break;
    case __NR_unlinkat:
        cr = pocket_canonicalize_slot(slot, (int)a0, (const char *)(uintptr_t)a1, 0, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys3(__NR_unlinkat, AT_FDCWD, (long)host1, (long)a2);
        break;
#ifdef __NR_renameat
    case __NR_renameat:
        cr = pocket_canonicalize_slot(slot, (int)a0, (const char *)(uintptr_t)a1, 0, NULL, 0, host1, PATH_MAX);
        if (cr < 0) { r = cr; break; }
        cr = pocket_canonicalize_slot(slot, (int)a2, (const char *)(uintptr_t)a3, 0, NULL, 0, host2, PATH_MAX);
        r = cr < 0 ? cr : raw_sys4(__NR_renameat, AT_FDCWD, (long)host1, AT_FDCWD, (long)host2);
        break;
#endif
#ifdef __NR_renameat2
    case __NR_renameat2:
        cr = pocket_canonicalize_slot(slot, (int)a0, (const char *)(uintptr_t)a1, 0, NULL, 0, host1, PATH_MAX);
        if (cr < 0) { r = cr; break; }
        cr = pocket_canonicalize_slot(slot, (int)a2, (const char *)(uintptr_t)a3, 0, NULL, 0, host2, PATH_MAX);
        r = cr < 0 ? cr : raw_sys5(__NR_renameat2, AT_FDCWD, (long)host1, AT_FDCWD, (long)host2, (long)a4);
        break;
#endif
    case __NR_symlinkat:
        cr = pocket_canonicalize_slot(slot, (int)a1, (const char *)(uintptr_t)a2, 0, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys3(__NR_symlinkat, (long)a0, AT_FDCWD, (long)host1);
        break;
    case __NR_fchmodat:
        cr = pocket_canonicalize_slot(slot, (int)a0, (const char *)(uintptr_t)a1, 1, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys3(__NR_fchmodat, AT_FDCWD, (long)host1, (long)a2);
        break;
#ifdef __NR_fchmodat2
    case __NR_fchmodat2:
        cr = pocket_canonicalize_slot(slot, (int)a0, (const char *)(uintptr_t)a1, ((int)a3 & AT_SYMLINK_NOFOLLOW) == 0, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys4(__NR_fchmodat2, AT_FDCWD, (long)host1, (long)a2, (long)a3);
        break;
#endif
    case __NR_fchownat: {
        int flags = (int)a4;
        const char *path = (const char *)(uintptr_t)a1;
        if ((flags & AT_EMPTY_PATH) && pocket_user_empty_string(path)) {
            r = raw_sys5(__NR_fchownat, (long)a0, (long)path, (long)a2, (long)a3, flags);
        } else {
            cr = pocket_canonicalize_slot(slot, (int)a0, path, (flags & AT_SYMLINK_NOFOLLOW) == 0, NULL, 0, host1, PATH_MAX);
            r = cr < 0 ? cr : raw_sys5(__NR_fchownat, AT_FDCWD, (long)host1, (long)a2, (long)a3, flags);
        }
        if (r == -EPERM && g_pocket.fake_id_enabled) r = 0;
        break;
    }
    case __NR_utimensat: {
        const char *path = (const char *)(uintptr_t)a1;
        if (!path) {
            r = raw_sys4(__NR_utimensat, (long)a0, 0, (long)a2, (long)a3);
        } else {
            cr = pocket_canonicalize_slot(slot, (int)a0, path, ((int)a3 & AT_SYMLINK_NOFOLLOW) == 0, NULL, 0, host1, PATH_MAX);
            r = cr < 0 ? cr : raw_sys4(__NR_utimensat, AT_FDCWD, (long)host1, (long)a2, (long)a3);
        }
        break;
    }
    case __NR_mknodat:
        cr = pocket_canonicalize_slot(slot, (int)a0, (const char *)(uintptr_t)a1, 0, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys4(__NR_mknodat, AT_FDCWD, (long)host1, (long)a2, (long)a3);
        break;
    case __NR_truncate:
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, 1, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys2(__NR_truncate, (long)host1, (long)a1);
        break;
    case __NR_statfs:
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, 1, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys2(__NR_statfs, (long)host1, (long)a1);
        break;
    case __NR_chdir:
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, 1, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys1(__NR_chdir, (long)host1);
        break;
    case __NR_getcwd: {
        char *buf = (char *)(uintptr_t)a0;
        size_t size = (size_t)a1;
        if (pocket_bad_user_ptr(buf)) { r = -EFAULT; break; }
        r = raw_sys2(__NR_getcwd, (long)host1, PATH_MAX);
        if (r < 0) break;
        cr = pocket_detranslate_host_to_guest(host1, host2, PATH_MAX);
        if (cr < 0) { r = cr; break; }
        size_t len = pr_strlen(host2) + 1;
        if (len > size) { r = -ERANGE; break; }
        int wr = pocket_copy_to_user(buf, host2, len);
        if (wr < 0) { r = wr; break; }
        r = (long)len;
        break;
    }
    case __NR_inotify_add_watch:
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a1, 1, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys3(__NR_inotify_add_watch, (long)a0, (long)host1, (long)a2);
        break;
    case __NR_getxattr:
    case __NR_lgetxattr:
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, nr == __NR_getxattr, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys4(nr, (long)host1, (long)a1, (long)a2, (long)a3);
        break;
    case __NR_setxattr:
    case __NR_lsetxattr:
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, nr == __NR_setxattr, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys5(nr, (long)host1, (long)a1, (long)a2, (long)a3, (long)a4);
        break;
    case __NR_listxattr:
    case __NR_llistxattr:
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, nr == __NR_listxattr, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys3(nr, (long)host1, (long)a1, (long)a2);
        break;
    case __NR_removexattr:
    case __NR_lremovexattr:
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, nr == __NR_removexattr, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys2(nr, (long)host1, (long)a1);
        break;
#if defined(__x86_64__)
    case __NR_open: {
        int flags = (int)a1;
        int follow = (flags & O_NOFOLLOW) == 0 && !((flags & (O_CREAT | O_EXCL)) == (O_CREAT | O_EXCL));
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, follow, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys4(__NR_openat, AT_FDCWD, (long)host1, (long)a1, (long)a2);
        break;
    }
    case __NR_creat:
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, 1, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys4(__NR_openat, AT_FDCWD, (long)host1, O_CREAT | O_WRONLY | O_TRUNC, (long)a1);
        break;
    case __NR_stat:
    case __NR_lstat: {
        struct pocket_kernel_stat *st = (struct pocket_kernel_stat *)(uintptr_t)a1;
        int follow = (nr == __NR_stat);
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, follow, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys4(__NR_newfstatat, AT_FDCWD, (long)host1, (long)st,
                                   follow ? 0 : AT_SYMLINK_NOFOLLOW);
        if (r == 0) pocket_patch_stat_ids(st);
        break;
    }
    case __NR_access:
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, 1, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys3(__NR_faccessat, AT_FDCWD, (long)host1, (long)a1);
        break;
    case __NR_mkdir:
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, 0, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys3(__NR_mkdirat, AT_FDCWD, (long)host1, (long)a1);
        break;
    case __NR_rmdir:
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, 0, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys3(__NR_unlinkat, AT_FDCWD, (long)host1, AT_REMOVEDIR);
        break;
    case __NR_unlink:
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, 0, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys3(__NR_unlinkat, AT_FDCWD, (long)host1, 0);
        break;
    case __NR_rename:
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, 0, NULL, 0, host1, PATH_MAX);
        if (cr < 0) { r = cr; break; }
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a1, 0, NULL, 0, host2, PATH_MAX);
        r = cr < 0 ? cr : raw_sys4(__NR_renameat, AT_FDCWD, (long)host1, AT_FDCWD, (long)host2);
        break;
    case __NR_symlink:
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a1, 0, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys3(__NR_symlinkat, (long)a0, AT_FDCWD, (long)host1);
        break;
    case __NR_chmod:
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, 1, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys3(__NR_fchmodat, AT_FDCWD, (long)host1, (long)a1);
        break;
    case __NR_chown:
    case __NR_lchown: {
        int follow = (nr == __NR_chown);
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, follow, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys5(__NR_fchownat, AT_FDCWD, (long)host1, (long)a1, (long)a2,
                                   follow ? 0 : AT_SYMLINK_NOFOLLOW);
        if (r == -EPERM && g_pocket.fake_id_enabled) r = 0;
        break;
    }
    case __NR_utime:
    case __NR_utimes:
        cr = pocket_canonicalize_slot(slot, AT_FDCWD, (const char *)(uintptr_t)a0, 1, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys2(nr, (long)host1, (long)a1);
        break;
#ifdef __NR_futimesat
    case __NR_futimesat:
        cr = pocket_canonicalize_slot(slot, (int)a0, (const char *)(uintptr_t)a1, 1, NULL, 0, host1, PATH_MAX);
        r = cr < 0 ? cr : raw_sys3(__NR_futimesat, AT_FDCWD, (long)host1, (long)a2);
        break;
#endif
#endif
    default:
        break;
    }

    pocket_release_scratch(slot);
    return r;
}

static inline long pocket_dispatch_syscall(long nr, struct pocket_ucontext *uc) {
    uint64_t a0 = pocket_uc_arg(uc, 0);
    uint64_t a1 = pocket_uc_arg(uc, 1);
    uint64_t a2 = pocket_uc_arg(uc, 2);
    uint64_t a3 = pocket_uc_arg(uc, 3);
    uint64_t a4 = pocket_uc_arg(uc, 4);
    uint64_t a5 = pocket_uc_arg(uc, 5);

    switch (nr) {
    case __NR_fstat: {
        struct pocket_kernel_stat *st = (struct pocket_kernel_stat *)(uintptr_t)a1;
        long r = raw_sys2(__NR_fstat, (long)a0, (long)st);
        if (r == 0) pocket_patch_stat_ids(st);
        return r;
    }
    case __NR_fchown: {
        long r = raw_sys3(__NR_fchown, (long)a0, (long)a1, (long)a2);
        if (r == -EPERM && g_pocket.fake_id_enabled) return 0;
        return r;
    }
    case __NR_chroot:
        return -EPERM;
    case __NR_readlinkat:
        return pocket_handle_readlinkat((int)a0, (const char *)(uintptr_t)a1,
                                        (char *)(uintptr_t)a2, (size_t)a3);
    case __NR_linkat:
        return pocket_handle_linkat((int)a0, (const char *)(uintptr_t)a1,
                                    (int)a2, (const char *)(uintptr_t)a3, (int)a4);
    case __NR_execve:
        return pocket_do_execve(AT_FDCWD, (const char *)(uintptr_t)a0,
                                (const char *const *)(uintptr_t)a1,
                                (const char *const *)(uintptr_t)a2);
#ifdef __NR_execveat
    case __NR_execveat: {
        int dirfd = (int)a0;
        const char *path = (const char *)(uintptr_t)a1;
        int flags = (int)a4;
        if ((flags & AT_EMPTY_PATH) && pocket_user_empty_string(path)) {
            char proc_fd[64];
            pr_memcpy(proc_fd, "/proc/self/fd/", 14);
            pr_fmt_u64(proc_fd + 14, (uint64_t)(unsigned int)dirfd);
            return pocket_do_execve(AT_FDCWD, proc_fd,
                                    (const char *const *)(uintptr_t)a2,
                                    (const char *const *)(uintptr_t)a3);
        }
        return pocket_do_execve(dirfd, path,
                                (const char *const *)(uintptr_t)a2,
                                (const char *const *)(uintptr_t)a3);
    }
#endif
    case __NR_connect:
    case __NR_bind:
        return pocket_handle_sockaddr_syscall(nr, (int)a0, (const void *)(uintptr_t)a1, (uint32_t)a2);
    case __NR_clone:
        if (pocket_uc_arg(uc, 0) & CLONE_THREAD) return pocket_handle_clone_thread(uc);
        return pocket_handle_clone(uc);
    case __NR_rt_sigaction:
        return pocket_handle_rt_sigaction((int)a0,
                                          (const struct pocket_sigaction *)(uintptr_t)a1,
                                          (struct pocket_sigaction *)(uintptr_t)a2,
                                          (size_t)a3);
    case __NR_rt_sigprocmask:
        return pocket_handle_rt_sigprocmask(uc, (int)a0,
                                            (const struct pocket_sigset *)(uintptr_t)a1,
                                            (struct pocket_sigset *)(uintptr_t)a2,
                                            (size_t)a3);
    case __NR_sigaltstack:
        return pocket_handle_sigaltstack((const struct pocket_sigaltstack *)(uintptr_t)a0,
                                         (struct pocket_sigaltstack *)(uintptr_t)a1);
    case __NR_uname: {
        struct new_utsname u;
        long r = raw_sys1(__NR_uname, (long)&u);
        if (r < 0) return r;
        if (g_pocket.fake_uname_enabled) {
            pr_memset(u.release, 0, sizeof(u.release));
            size_t len = pr_strlen(g_pocket.fake_release);
            if (len >= sizeof(u.release)) len = sizeof(u.release) - 1;
            pr_memcpy(u.release, g_pocket.fake_release, len);
        }
        int wr = pocket_copy_to_user((void *)(uintptr_t)a0, &u, sizeof(u));
        return wr < 0 ? wr : 0;
    }
    case __NR_getuid:
    case __NR_geteuid:
        return g_pocket.fake_id_enabled ? (long)g_pocket.fake_uid : raw_sys0(nr);
    case __NR_getgid:
    case __NR_getegid:
        return g_pocket.fake_id_enabled ? (long)g_pocket.fake_gid : raw_sys0(nr);
    case __NR_getresuid:
        if (g_pocket.fake_id_enabled) {
            uint32_t v = g_pocket.fake_uid;
            if (a0) { int wr = pocket_copy_to_user((void *)(uintptr_t)a0, &v, sizeof(v)); if (wr < 0) return wr; }
            if (a1) { int wr = pocket_copy_to_user((void *)(uintptr_t)a1, &v, sizeof(v)); if (wr < 0) return wr; }
            if (a2) { int wr = pocket_copy_to_user((void *)(uintptr_t)a2, &v, sizeof(v)); if (wr < 0) return wr; }
            return 0;
        }
        return raw_sys3(__NR_getresuid, (long)a0, (long)a1, (long)a2);
    case __NR_getresgid:
        if (g_pocket.fake_id_enabled) {
            uint32_t v = g_pocket.fake_gid;
            if (a0) { int wr = pocket_copy_to_user((void *)(uintptr_t)a0, &v, sizeof(v)); if (wr < 0) return wr; }
            if (a1) { int wr = pocket_copy_to_user((void *)(uintptr_t)a1, &v, sizeof(v)); if (wr < 0) return wr; }
            if (a2) { int wr = pocket_copy_to_user((void *)(uintptr_t)a2, &v, sizeof(v)); if (wr < 0) return wr; }
            return 0;
        }
        return raw_sys3(__NR_getresgid, (long)a0, (long)a1, (long)a2);
    case __NR_setuid:
    case __NR_setgid:
    case __NR_setreuid:
    case __NR_setregid:
    case __NR_setresuid:
    case __NR_setresgid:
    case __NR_setfsuid:
    case __NR_setfsgid:
    case __NR_setgroups:
        return g_pocket.fake_id_enabled ? 0 : raw_sys3(nr, (long)a0, (long)a1, (long)a2);

#if defined(__x86_64__)
    case __NR_readlink:
        return pocket_handle_readlinkat(AT_FDCWD, (const char *)(uintptr_t)a0,
                                        (char *)(uintptr_t)a1, (size_t)a2);
    case __NR_link:
        return pocket_handle_linkat(AT_FDCWD, (const char *)(uintptr_t)a0,
                                    AT_FDCWD, (const char *)(uintptr_t)a1, 0);
    case __NR_vfork:
        return raw_sys5(__NR_clone, SIGCHLD, 0, 0, 0, 0);
#endif

    case __NR_openat:
#ifdef __NR_openat2
    case __NR_openat2:
#endif
    case __NR_newfstatat:
#ifdef __NR_statx
    case __NR_statx:
#endif
    case __NR_faccessat:
#ifdef __NR_faccessat2
    case __NR_faccessat2:
#endif
    case __NR_mkdirat:
    case __NR_unlinkat:
#ifdef __NR_renameat
    case __NR_renameat:
#endif
#ifdef __NR_renameat2
    case __NR_renameat2:
#endif
    case __NR_symlinkat:
    case __NR_fchmodat:
#ifdef __NR_fchmodat2
    case __NR_fchmodat2:
#endif
    case __NR_fchownat:
    case __NR_utimensat:
    case __NR_mknodat:
    case __NR_truncate:
    case __NR_statfs:
    case __NR_chdir:
    case __NR_getcwd:
    case __NR_inotify_add_watch:
    case __NR_getxattr:
    case __NR_lgetxattr:
    case __NR_setxattr:
    case __NR_lsetxattr:
    case __NR_listxattr:
    case __NR_llistxattr:
    case __NR_removexattr:
    case __NR_lremovexattr:
#if defined(__x86_64__)
    case __NR_open:
    case __NR_creat:
    case __NR_stat:
    case __NR_lstat:
    case __NR_access:
    case __NR_mkdir:
    case __NR_rmdir:
    case __NR_unlink:
    case __NR_rename:
    case __NR_symlink:
    case __NR_chmod:
    case __NR_chown:
    case __NR_lchown:
    case __NR_utime:
    case __NR_utimes:
#ifdef __NR_futimesat
    case __NR_futimesat:
#endif
#endif
        return pocket_dispatch_path1(nr, uc);

    default:
        return raw_sys6(nr, (long)a0, (long)a1, (long)a2, (long)a3, (long)a4, (long)a5);
    }
}

static void pocket_sigsys_handler(int sig, struct pocket_siginfo *info, void *uctx) {
    struct pocket_ucontext *uc = (struct pocket_ucontext *)uctx;
    if (info && info->si_code == SYS_SECCOMP) {
        if ((unsigned int)info->si_errno == POCKETROOT_TRAP_TAG) {
            long nr = (long)info->fields.sigsys.syscall_nr;
            long res = pocket_dispatch_syscall(nr, uc);
            pocket_uc_set_ret(uc, res);
            return;
        }
        if (info->si_errno == 0) {
            long nr = (long)info->fields.sigsys.syscall_nr;
            if (g_pocket.fake_id_enabled &&
                (nr == __NR_setuid || nr == __NR_setgid || nr == __NR_setreuid ||
                 nr == __NR_setregid || nr == __NR_setresuid || nr == __NR_setresgid ||
                 nr == __NR_setfsuid || nr == __NR_setfsgid || nr == __NR_setgroups)) {
                pocket_uc_set_ret(uc, 0);
                return;
            }
            if (!g_pocket.guest_sigsys_installed) {
                pocket_uc_set_ret(uc, -ENOSYS);
                return;
            }
        }
    }

    if (g_pocket.guest_sigsys_installed) {
        void (*fn)(int) = g_pocket.guest_sigsys_action.handler;
        if ((uintptr_t)fn == (uintptr_t)SIG_IGN) return;
        if ((uintptr_t)fn != (uintptr_t)SIG_DFL) {
            if (g_pocket.guest_sigsys_action.flags & SA_SIGINFO) {
                void (*sa)(int, struct pocket_siginfo *, void *) =
                    (void (*)(int, struct pocket_siginfo *, void *))(uintptr_t)fn;
                sa(sig, info, uctx);
            } else {
                fn(sig);
            }
            return;
        }
    }

    struct pocket_sigaction dfl;
    pr_memset(&dfl, 0, sizeof(dfl));
    dfl.handler = (void (*)(int))SIG_DFL;
    raw_sys4(__NR_rt_sigaction, SIGSYS, (long)&dfl, 0, 8);
    long tid = raw_sys0(__NR_gettid);
    long pid = raw_sys0(__NR_getpid);
    raw_sys3(__NR_tgkill, pid, tid, SIGSYS);
}

#endif
