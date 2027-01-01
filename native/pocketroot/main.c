#include "seccomp_bpf.h"
#include "dispatch.h"

struct pocket_state g_pocket;

void *memcpy(void *dst, const void *src, size_t n) {
    uint8_t *d = (uint8_t *)dst;
    const uint8_t *s = (const uint8_t *)src;
    for (size_t i = 0; i < n; i++) d[i] = s[i];
    return dst;
}

void *memmove(void *dst, const void *src, size_t n) {
    uint8_t *d = (uint8_t *)dst;
    const uint8_t *s = (const uint8_t *)src;
    if (d < s) {
        for (size_t i = 0; i < n; i++) d[i] = s[i];
    } else if (d > s) {
        for (size_t i = n; i > 0; i--) d[i - 1] = s[i - 1];
    }
    return dst;
}

void *memset(void *dst, int c, size_t n) {
    uint8_t *d = (uint8_t *)dst;
    for (size_t i = 0; i < n; i++) d[i] = (uint8_t)c;
    return dst;
}

extern char __ehdr_start[] __attribute__((visibility("hidden")));
extern char _end[] __attribute__((visibility("hidden")));

static void pocket_discover_self_vmas(void) {
    uint64_t self_start = (uint64_t)(uintptr_t)__ehdr_start;
    uint64_t self_end = (uint64_t)(uintptr_t)_end;
    uint64_t code_addr = (uint64_t)(uintptr_t)&pocket_discover_self_vmas;
    uint64_t data_addr = (uint64_t)(uintptr_t)&g_pocket;

    int fd = (int)raw_sys4(__NR_openat, AT_FDCWD, (long)"/proc/self/maps", O_RDONLY | O_CLOEXEC, 0);
    if (fd < 0) pr_die_msg("open /proc/self/maps failed", 90);

    char buf[4096];
    char line[512];
    size_t line_len = 0;
    char self_path[PATH_MAX];
    self_path[0] = '\0';

    struct pocket_vma all_vmas[64];
    char all_names[64][256];
    int count = 0;

    for (;;) {
        long n = raw_sys3(__NR_read, fd, (long)buf, sizeof(buf));
        if (n <= 0) break;
        for (long i = 0; i < n; i++) {
            char c = buf[i];
            if (c == '\n' || line_len + 1 >= sizeof(line)) {
                line[line_len] = '\0';
                uint64_t s = 0, e = 0;
                const char *p = line;
                if (pr_parse_hex_u64(p, &p, &s) == 0 && *p == '-' &&
                    pr_parse_hex_u64(p + 1, &p, &e) == 0 && e > s && count < 64) {
                    all_vmas[count].start = s;
                    all_vmas[count].end = e;
                    all_names[count][0] = '\0';
                    int spaces = 0;
                    while (*p) {
                        if (*p == ' ') {
                            while (*p == ' ') p++;
                            spaces++;
                            if (spaces == 5) {
                                size_t nlen = pr_strlen(p);
                                if (nlen >= sizeof(all_names[count])) nlen = sizeof(all_names[count]) - 1;
                                pr_memcpy(all_names[count], p, nlen);
                                all_names[count][nlen] = '\0';
                                break;
                            }
                        } else {
                            p++;
                        }
                    }
                    if ((code_addr >= s && code_addr < e) || (data_addr >= s && data_addr < e)) {
                        if (all_names[count][0] == '/' && self_path[0] == '\0') {
                            pr_copy_str(self_path, sizeof(self_path), all_names[count]);
                        }
                    }
                    count++;
                }
                line_len = 0;
            } else {
                line[line_len++] = c;
            }
        }
    }
    raw_sys1(__NR_close, fd);

    for (int i = 0; i < count; i++) {
        int keep = 0;
        if (all_vmas[i].start < self_end && all_vmas[i].end > self_start) keep = 1;
        if (code_addr >= all_vmas[i].start && code_addr < all_vmas[i].end) keep = 1;
        if (data_addr >= all_vmas[i].start && data_addr < all_vmas[i].end) keep = 1;
        if (self_path[0] != '\0' && pr_strcmp(all_names[i], self_path) == 0) keep = 1;
        if (keep) pocket_register_rt_vma(all_vmas[i].start, all_vmas[i].end);
    }
}

static void pocket_alloc_runtime_buffers(void) {
    size_t pool_bytes = pr_align_up((size_t)POCKET_SCRATCH_SLOTS * sizeof(struct pocket_scratch_slot), g_pocket.page_size);
    long alt = raw_sys6(__NR_mmap, 0, POCKET_ALTSTACK_SIZE,
                        PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    long estk = raw_sys6(__NR_mmap, 0, POCKET_EXEC_STACK_SIZE,
                         PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    long escr = raw_sys6(__NR_mmap, 0, POCKET_EXEC_SCRATCH_SIZE,
                         PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    long pool = raw_sys6(__NR_mmap, 0, (long)pool_bytes,
                         PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (alt < 0 || estk < 0 || escr < 0 || pool < 0) pr_die_msg("runtime mmap failed", 91);

    g_pocket.altstack = (uint8_t *)(uintptr_t)alt;
    g_pocket.exec_stack = (uint8_t *)(uintptr_t)estk;
    g_pocket.exec_scratch = (uint8_t *)(uintptr_t)escr;
    g_pocket.scratch_pool = (struct pocket_scratch_slot *)(uintptr_t)pool;
    g_pocket.guest_sigaltstack.ss_sp = NULL;
    g_pocket.guest_sigaltstack.ss_flags = SS_DISABLE;
    g_pocket.guest_sigaltstack.ss_size = 0;

    pocket_register_rt_vma((uint64_t)alt, (uint64_t)alt + POCKET_ALTSTACK_SIZE);
    pocket_register_rt_vma((uint64_t)estk, (uint64_t)estk + POCKET_EXEC_STACK_SIZE);
    pocket_register_rt_vma((uint64_t)escr, (uint64_t)escr + POCKET_EXEC_SCRATCH_SIZE);
    pocket_register_rt_vma((uint64_t)pool, (uint64_t)pool + pool_bytes);

    struct pocket_sigaltstack ss;
    ss.ss_sp = g_pocket.altstack;
    ss.ss_flags = 0;
    ss.ss_size = POCKET_ALTSTACK_SIZE;
    if (raw_sys2(__NR_sigaltstack, (long)&ss, 0) < 0) pr_die_msg("sigaltstack failed", 92);
}

static void pocket_install_sigsys(void) {
    struct pocket_sigaction sa;
    pr_memset(&sa, 0, sizeof(sa));
    sa.handler = (void (*)(int))(uintptr_t)&pocket_sigsys_handler;
    sa.flags = SA_SIGINFO | SA_ONSTACK | SA_NODEFER;
#if defined(__x86_64__)
    sa.flags |= SA_RESTORER;
    sa.restorer = &pocket_sigreturn_trampoline;
#endif
    if (raw_sys4(__NR_rt_sigaction, SIGSYS, (long)&sa, 0, 8) < 0) {
        pr_die_msg("rt_sigaction SIGSYS failed", 93);
    }
}

static int pocket_parse_id_pair(const char *spec, uint32_t *uid_out, uint32_t *gid_out) {
    const char *colon = pr_strchr(spec, ':');
    if (!colon) {
        uint64_t u = 0;
        if (pr_parse_u64(spec, &u) < 0) return -EINVAL;
        *uid_out = (uint32_t)u;
        *gid_out = (uint32_t)u;
        return 0;
    }
    char left[32];
    size_t llen = (size_t)(colon - spec);
    if (llen == 0 || llen >= sizeof(left)) return -EINVAL;
    pr_memcpy(left, spec, llen);
    left[llen] = '\0';
    uint64_t u = 0, g = 0;
    if (pr_parse_u64(left, &u) < 0 || pr_parse_u64(colon + 1, &g) < 0) return -EINVAL;
    *uid_out = (uint32_t)u;
    *gid_out = (uint32_t)g;
    return 0;
}

static int pocket_add_bind_spec(const char *spec) {
    const char *colon = pr_strchr(spec, ':');
    if (!colon) return pocket_add_mount(spec, spec);
    char host[PATH_MAX];
    size_t hlen = (size_t)(colon - spec);
    if (hlen == 0 || hlen >= sizeof(host)) return -EINVAL;
    pr_memcpy(host, spec, hlen);
    host[hlen] = '\0';
    return pocket_add_mount(host, colon + 1);
}

static void pocket_read_auxv(const uint64_t *auxv) {
    g_pocket.page_size = 4096;
    g_pocket.aux_clktck = 100;
    for (size_t i = 0; auxv[i] != AT_NULL; i += 2) {
        uint64_t k = auxv[i];
        uint64_t v = auxv[i + 1];
        if (k == AT_PAGESZ && v >= 4096) g_pocket.page_size = v;
        else if (k == AT_SYSINFO_EHDR) g_pocket.aux_sysinfo_ehdr = v;
        else if (k == AT_HWCAP) g_pocket.aux_hwcap = v;
        else if (k == AT_HWCAP2) g_pocket.aux_hwcap2 = v;
        else if (k == AT_CLKTCK) g_pocket.aux_clktck = v;
    }
}

__attribute__((used)) void pocket_clone_thread_bootstrap(struct pocket_thread_start_record *rec) {
    uint8_t *base = (uint8_t *)rec;
    struct pocket_sigaltstack ss;
    ss.ss_sp = base + POCKET_THREAD_ALT_HDR;
    ss.ss_flags = 0;
    ss.ss_size = POCKET_ALTSTACK_SIZE;
    raw_sys2(__NR_sigaltstack, (long)&ss, 0);
    pocket_resume_guest(&rec->regs);
}

void pocket_main(uint64_t *initial_sp) {
    pr_memset(&g_pocket, 0, sizeof(g_pocket));

    int argc = (int)initial_sp[0];
    const char **argv = (const char **)(initial_sp + 1);
    const char **envp = argv + argc + 1;
    const char **ep = envp;
    while (*ep) ep++;
    const uint64_t *auxv = (const uint64_t *)(ep + 1);

    pocket_read_auxv(auxv);
    g_pocket.initial_brk = (uint64_t)raw_sys1(__NR_brk, 0);
    g_pocket.real_uid = (uint32_t)raw_sys0(__NR_getuid);
    g_pocket.real_gid = (uint32_t)raw_sys0(__NR_getgid);
    pr_copy_str(g_pocket.rootfs, sizeof(g_pocket.rootfs), "/");
    g_pocket.rootfs_len = 1;
    pr_copy_str(g_pocket.initial_cwd, sizeof(g_pocket.initial_cwd), "/");

    for (const char **e = envp; *e; e++) {
        if (pr_strcmp(*e, "POCKETROOT_FORCE_NOEXEC=1") == 0) {
            g_pocket.force_noexec_fallback = 1;
        }
    }

    int idx = 1;
    while (idx < argc) {
        const char *arg = argv[idx];
        if (pr_strcmp(arg, "--") == 0) {
            idx++;
            break;
        }
        if (arg[0] != '-') break;

        if (pr_strcmp(arg, "-r") == 0 || pr_strcmp(arg, "--rootfs") == 0) {
            if (++idx >= argc) pr_die_msg("missing -r argument", 64);
            if (pr_copy_str(g_pocket.rootfs, sizeof(g_pocket.rootfs), argv[idx]) < 0) {
                pr_die_msg("rootfs path too long", 64);
            }
            size_t rlen = pr_strlen(g_pocket.rootfs);
            while (rlen > 1 && g_pocket.rootfs[rlen - 1] == '/') g_pocket.rootfs[--rlen] = '\0';
            g_pocket.rootfs_len = rlen;
            idx++;
        } else if (pr_strcmp(arg, "-b") == 0 || pr_strcmp(arg, "--bind") == 0) {
            if (++idx >= argc) pr_die_msg("missing -b argument", 64);
            if (pocket_add_bind_spec(argv[idx]) < 0) pr_die_msg("invalid -b bind", 64);
            idx++;
        } else if (pr_strcmp(arg, "-w") == 0 || pr_strcmp(arg, "--pwd") == 0) {
            if (++idx >= argc) pr_die_msg("missing -w argument", 64);
            if (pr_copy_str(g_pocket.initial_cwd, sizeof(g_pocket.initial_cwd), argv[idx]) < 0) {
                pr_die_msg("cwd too long", 64);
            }
            idx++;
        } else if (pr_strcmp(arg, "-i") == 0 || pr_strcmp(arg, "--change-id") == 0) {
            if (++idx >= argc) pr_die_msg("missing -i argument", 64);
            if (pocket_parse_id_pair(argv[idx], &g_pocket.fake_uid, &g_pocket.fake_gid) < 0) {
                pr_die_msg("invalid -i id pair", 64);
            }
            g_pocket.fake_id_enabled = 1;
            idx++;
        } else if (pr_strcmp(arg, "-0") == 0 || pr_strcmp(arg, "--root-id") == 0) {
            g_pocket.fake_id_enabled = 1;
            g_pocket.fake_uid = 0;
            g_pocket.fake_gid = 0;
            idx++;
        } else if (pr_strcmp(arg, "-k") == 0 || pr_strcmp(arg, "--kernel-release") == 0) {
            if (++idx >= argc) pr_die_msg("missing -k argument", 64);
            if (pr_copy_str(g_pocket.fake_release, sizeof(g_pocket.fake_release), argv[idx]) < 0) {
                pr_die_msg("release too long", 64);
            }
            g_pocket.fake_uname_enabled = 1;
            idx++;
        } else if (pr_strcmp(arg, "--kill-on-exit") == 0) {
            g_pocket.kill_on_exit = 1;
            idx++;
        } else if (pr_strcmp(arg, "--link2symlink") == 0) {
            g_pocket.link2symlink = 1;
            idx++;
        } else if (pr_strcmp(arg, "--sysvipc") == 0) {
            idx++;
        } else if (pr_strcmp(arg, "--force-noexec") == 0) {
            g_pocket.force_noexec_fallback = 1;
            idx++;
        } else {
            pr_die_msg("unknown option", 64);
        }
    }

    if (idx >= argc) pr_die_msg("usage: pocketroot -r <rootfs> [-b host[:guest]] [-w cwd] [-i uid:gid] [-k release] <cmd> [args...]", 64);

    if (g_pocket.kill_on_exit) {
        raw_sys2(__NR_prctl, PR_SET_PDEATHSIG, SIGKILL);
    }

    pocket_discover_self_vmas();
    pocket_alloc_runtime_buffers();

    char cwd_host[PATH_MAX];
    if (pocket_canonicalize(AT_FDCWD, g_pocket.initial_cwd, 1, NULL, 0, cwd_host, sizeof(cwd_host)) < 0 ||
        raw_sys1(__NR_chdir, (long)cwd_host) < 0) {
        pr_die_msg("initial chdir failed", 65);
    }

    pocket_install_sigsys();
    if (pocket_install_seccomp() < 0) {
        pr_die_msg("seccomp filter install failed", 94);
    }

    const char *const *guest_argv = (const char *const *)(argv + idx);
    const char *const *guest_envp = (const char *const *)envp;
    int er = pocket_do_execve(AT_FDCWD, guest_argv[0], guest_argv, guest_envp);
    (void)er;
    pr_die_msg("initial execve failed", 127);
}
