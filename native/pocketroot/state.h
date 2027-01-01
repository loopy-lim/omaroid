#ifndef POCKETROOT_STATE_H
#define POCKETROOT_STATE_H

#include "util.h"

#define POCKET_MAX_MOUNTS 64
#define POCKET_MAX_RT_VMAS 16
#define POCKET_ALTSTACK_SIZE (128 * 1024)
#define POCKET_EXEC_STACK_SIZE (128 * 1024)
#define POCKET_GUEST_STACK_SIZE (8 * 1024 * 1024)
#define POCKET_EXEC_SCRATCH_SIZE (512 * 1024)
#define POCKET_SCRATCH_SLOTS 32
#define POCKET_MAX_THREAD_ALTS 1024
#define POCKET_THREAD_ALT_HDR 512
#define POCKET_THREAD_BOOT_STACK (4 * 1024)
#define POCKET_THREAD_ALT_TOTAL (POCKET_THREAD_ALT_HDR + POCKET_ALTSTACK_SIZE + POCKET_THREAD_BOOT_STACK)
#define POCKET_MAX_IMAGE_SPAN (1ULL << 40)

struct pocket_scratch_slot {
    volatile int in_use;
    char pending[PATH_MAX];
    char cur[PATH_MAX];
    char tmp[PATH_MAX];
    char link_buf[PATH_MAX];
    char host1[PATH_MAX];
    char host2[PATH_MAX];
    char aux[PATH_MAX];
    char raw[PATH_MAX];
};

struct pocket_mount {
    char guest[PATH_MAX];
    char host[PATH_MAX];
    size_t guest_len;
    size_t host_len;
    int passthrough_magic;
};

struct pocket_vma {
    uint64_t start;
    uint64_t end;
};

struct pocket_thread_alt {
    volatile int state;
    volatile long tid;
    uint8_t *base;
};

struct pocket_thread_start_record {
    struct pocket_resume_state regs;
};

struct pocket_state {
    char rootfs[PATH_MAX];
    size_t rootfs_len;
    struct pocket_mount mounts[POCKET_MAX_MOUNTS];
    int mount_count;

    int fake_id_enabled;
    uint32_t fake_uid;
    uint32_t fake_gid;
    uint32_t real_uid;
    uint32_t real_gid;

    int fake_uname_enabled;
    char fake_release[65];

    int link2symlink;
    int kill_on_exit;
    int force_noexec_fallback;

    uint64_t page_size;
    uint64_t initial_brk;
    uint64_t aux_sysinfo_ehdr;
    uint64_t aux_hwcap;
    uint64_t aux_hwcap2;
    uint64_t aux_clktck;

    struct pocket_vma rt_vmas[POCKET_MAX_RT_VMAS];
    int rt_vma_count;

    uint8_t *altstack;
    uint8_t *exec_stack;
    uint8_t *exec_scratch;
    struct pocket_scratch_slot *scratch_pool;

    volatile int exec_lock;

    char guest_exe[PATH_MAX];
    char host_exe[PATH_MAX];
    char initial_cwd[PATH_MAX];

    struct pocket_sigaction guest_sigsys_action;
    int guest_sigsys_installed;
    struct pocket_sigaltstack guest_sigaltstack;

    struct pocket_thread_alt thread_alts[POCKET_MAX_THREAD_ALTS];
};

extern struct pocket_state g_pocket;

static inline struct pocket_scratch_slot *pocket_acquire_scratch(void) {
    if (!g_pocket.scratch_pool) return NULL;
    for (;;) {
        for (int i = 0; i < POCKET_SCRATCH_SLOTS; i++) {
            if (__atomic_exchange_n(&g_pocket.scratch_pool[i].in_use, 1, __ATOMIC_ACQUIRE) == 0) {
                return &g_pocket.scratch_pool[i];
            }
        }
        raw_sys0(__NR_sched_yield);
    }
}

static inline void pocket_release_scratch(struct pocket_scratch_slot *slot) {
    if (slot) __atomic_store_n(&slot->in_use, 0, __ATOMIC_RELEASE);
}

static inline int pocket_is_runtime_addr(uint64_t start, uint64_t end) {
    for (int i = 0; i < g_pocket.rt_vma_count; i++) {
        if (start < g_pocket.rt_vmas[i].end && end > g_pocket.rt_vmas[i].start) {
            return 1;
        }
    }
    return 0;
}

static inline void pocket_register_rt_vma(uint64_t start, uint64_t end) {
    if (g_pocket.rt_vma_count < POCKET_MAX_RT_VMAS) {
        g_pocket.rt_vmas[g_pocket.rt_vma_count].start = start;
        g_pocket.rt_vmas[g_pocket.rt_vma_count].end = end;
        g_pocket.rt_vma_count++;
    }
}

static inline int pocket_add_mount(const char *host, const char *guest) {
    if (g_pocket.mount_count >= POCKET_MAX_MOUNTS) return -ENOMEM;
    char clean_host[PATH_MAX];
    char clean_guest[PATH_MAX];
    if (pr_copy_str(clean_host, sizeof(clean_host), host) < 0) return -ENAMETOOLONG;
    if (pr_copy_str(clean_guest, sizeof(clean_guest), guest) < 0) return -ENAMETOOLONG;

    size_t hlen = pr_strlen(clean_host);
    while (hlen > 1 && clean_host[hlen - 1] == '/') clean_host[--hlen] = '\0';
    size_t glen = pr_strlen(clean_guest);
    while (glen > 1 && clean_guest[glen - 1] == '/') clean_guest[--glen] = '\0';
    if (clean_guest[0] != '/') return -EINVAL;

    int magic = 0;
    if (pr_strcmp(clean_guest, "/proc") == 0 ||
        pr_strcmp(clean_guest, "/sys") == 0 ||
        pr_strcmp(clean_guest, "/dev") == 0) {
        if (pr_strcmp(clean_host, clean_guest) == 0) magic = 1;
    }

    int pos = g_pocket.mount_count;
    for (int i = 0; i < g_pocket.mount_count; i++) {
        if (pr_strcmp(g_pocket.mounts[i].guest, clean_guest) == 0) {
            pos = i;
            break;
        }
    }
    if (pos == g_pocket.mount_count) g_pocket.mount_count++;

    pr_memcpy(g_pocket.mounts[pos].guest, clean_guest, glen + 1);
    pr_memcpy(g_pocket.mounts[pos].host, clean_host, hlen + 1);
    g_pocket.mounts[pos].guest_len = glen;
    g_pocket.mounts[pos].host_len = hlen;
    g_pocket.mounts[pos].passthrough_magic = magic;

    for (int i = 0; i < g_pocket.mount_count; i++) {
        for (int j = i + 1; j < g_pocket.mount_count; j++) {
            if (g_pocket.mounts[j].guest_len > g_pocket.mounts[i].guest_len) {
                struct pocket_mount tmp = g_pocket.mounts[i];
                g_pocket.mounts[i] = g_pocket.mounts[j];
                g_pocket.mounts[j] = tmp;
            }
        }
    }
    return 0;
}

static inline int pocket_is_thread_alt_range(uint64_t start, uint64_t end) {
    for (int i = 0; i < POCKET_MAX_THREAD_ALTS; i++) {
        uint8_t *base = g_pocket.thread_alts[i].base;
        if (!base) continue;
        uint64_t b = (uint64_t)(uintptr_t)base;
        uint64_t e = b + POCKET_THREAD_ALT_TOTAL;
        if (start < e && end > b) return 1;
    }
    return 0;
}

struct pocket_iovec_local {
    void *base;
    size_t len;
};

static inline long pocket_user_read_raw(void *dst, const void *src, size_t n) {
#ifdef __NR_process_vm_readv
    struct pocket_iovec_local li = { dst, n };
    struct pocket_iovec_local ri = { (void *)src, n };
    long tid = raw_sys0(__NR_gettid);
    return raw_sys6(__NR_process_vm_readv, tid, (long)&li, 1, (long)&ri, 1, 0);
#else
    (void)dst;
    (void)src;
    (void)n;
    return -ENOSYS;
#endif
}

static inline long pocket_user_write_raw(const void *src, void *dst, size_t n) {
#ifdef __NR_process_vm_writev
    struct pocket_iovec_local li = { (void *)src, n };
    struct pocket_iovec_local ri = { dst, n };
    long tid = raw_sys0(__NR_gettid);
    return raw_sys6(__NR_process_vm_writev, tid, (long)&li, 1, (long)&ri, 1, 0);
#else
    (void)src;
    (void)dst;
    (void)n;
    return -ENOSYS;
#endif
}

static inline int pocket_probe_pages_readable(const void *p, size_t n) {
    if (n == 0) return 0;
    int pipe_fds[2];
    if (raw_sys2(__NR_pipe2, (long)pipe_fds, O_CLOEXEC) < 0) return -EFAULT;
    uint64_t start = (uint64_t)(uintptr_t)p;
    uint64_t end = start + n;
    if (end < start) {
        raw_sys1(__NR_close, pipe_fds[0]);
        raw_sys1(__NR_close, pipe_fds[1]);
        return -EFAULT;
    }
    int rc = 0;
    for (uint64_t page = pr_align_down(start, g_pocket.page_size); page < end; page += g_pocket.page_size) {
        uint64_t probe = page < start ? start : page;
        long w = raw_sys3(__NR_write, pipe_fds[1], (long)(uintptr_t)probe, 1);
        if (w != 1) {
            rc = -EFAULT;
            break;
        }
    }
    raw_sys1(__NR_close, pipe_fds[0]);
    raw_sys1(__NR_close, pipe_fds[1]);
    return rc;
}

static inline int pocket_probe_pages_writable(void *p, size_t n) {
    if (n == 0) return 0;
    uint64_t start = (uint64_t)(uintptr_t)p;
    uint64_t end = start + n;
    if (end < start) return -EFAULT;
    for (uint64_t page = pr_align_down(start, g_pocket.page_size); page < end; page += g_pocket.page_size) {
        uint64_t probe = page < start ? start : page;
        long r = raw_sys4(__NR_readlinkat, AT_FDCWD, (long)"/proc/self/exe", (long)(uintptr_t)probe, 1);
        if (r < 0) return -EFAULT;
    }
    return 0;
}

static inline int pocket_copy_from_user(void *dst, const void *src, size_t n) {
    if (n == 0) return 0;
    if (pocket_bad_user_ptr(src)) return -EFAULT;
    long r = pocket_user_read_raw(dst, src, n);
    if (r == (long)n) return 0;
    if (r >= 0) return -EFAULT;
    if (r != -ENOSYS && r != -EPERM && r != -EACCES && r != -EOPNOTSUPP) return -EFAULT;
    if (pocket_probe_pages_readable(src, n) < 0) return -EFAULT;
    pr_memcpy(dst, src, n);
    return 0;
}

static inline int pocket_copy_to_user(void *dst, const void *src, size_t n) {
    if (n == 0) return 0;
    if (pocket_bad_user_ptr(dst)) return -EFAULT;
    long r = pocket_user_write_raw(src, dst, n);
    if (r == (long)n) return 0;
    if (r >= 0) return -EFAULT;
    if (r != -ENOSYS && r != -EPERM && r != -EACCES && r != -EOPNOTSUPP) return -EFAULT;
    if (pocket_probe_pages_writable(dst, n) < 0) return -EFAULT;
    pr_memcpy(dst, src, n);
    return 0;
}

static inline int pocket_copy_user_string(char *dst, size_t cap, const char *src) {
    if (cap == 0) return -ENAMETOOLONG;
    if (pocket_bad_user_ptr(src)) return -EFAULT;
    size_t done = 0;
    int probe_pipe[2] = { -1, -1 };
    int rc = -ENAMETOOLONG;
    while (done < cap) {
        uint64_t addr = (uint64_t)(uintptr_t)(src + done);
        uint64_t page_rem = g_pocket.page_size - (addr & (g_pocket.page_size - 1));
        size_t chunk = cap - done;
        if (chunk > 256) chunk = 256;
        if (chunk > page_rem) chunk = (size_t)page_rem;
        long r = pocket_user_read_raw(dst + done, (const void *)(uintptr_t)addr, chunk);
        if (r < 0 && (r == -ENOSYS || r == -EPERM || r == -EACCES || r == -EOPNOTSUPP)) {
            if (probe_pipe[0] < 0) {
                if (raw_sys2(__NR_pipe2, (long)probe_pipe, O_CLOEXEC) < 0) { rc = -EFAULT; goto out; }
            }
            long w = raw_sys3(__NR_write, probe_pipe[1], (long)(uintptr_t)addr, 1);
            if (w != 1) { rc = -EFAULT; goto out; }
            pr_memcpy(dst + done, (const void *)(uintptr_t)addr, chunk);
            r = (long)chunk;
        }
        if (r < 0) { rc = -EFAULT; goto out; }
        if (r == 0) { rc = -EFAULT; goto out; }
        for (long i = 0; i < r; i++) {
            if (dst[done + (size_t)i] == '\0') {
                rc = (int)(done + (size_t)i);
                goto out;
            }
        }
        done += (size_t)r;
        if ((size_t)r < chunk) { rc = -EFAULT; goto out; }
    }
    rc = -ENAMETOOLONG;
out:
    if (probe_pipe[0] >= 0) raw_sys1(__NR_close, probe_pipe[0]);
    if (probe_pipe[1] >= 0) raw_sys1(__NR_close, probe_pipe[1]);
    return rc;
}

#endif
