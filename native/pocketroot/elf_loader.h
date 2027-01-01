#ifndef POCKETROOT_ELF_LOADER_H
#define POCKETROOT_ELF_LOADER_H

#include "path.h"

#define POCKET_MAX_SHEBANG_DEPTH 4
#define POCKET_MAX_PHDRS 64

struct pocket_elf_info {
    uint64_t entry;
    uint64_t load_bias;
    uint64_t phdr_addr;
    uint16_t phentsize;
    uint16_t phnum;
    int has_interp;
    char interp[PATH_MAX];
};

struct pocket_exec_plan {
    int elf_fd;
    int interp_fd;
    char guest_exe[PATH_MAX];
    char host_exe[PATH_MAX];
    int argc;
    int envc;
    size_t argv_offsets[4096];
    size_t envp_offsets[4096];
    size_t str_used;
};

struct pocket_shebang_buf {
    char cur_guest[PATH_MAX];
    char cur_host[PATH_MAX];
    char interp[POCKET_MAX_SHEBANG_DEPTH][PATH_MAX];
    char opt[POCKET_MAX_SHEBANG_DEPTH][PATH_MAX];
    int has_opt[POCKET_MAX_SHEBANG_DEPTH];
    char script[POCKET_MAX_SHEBANG_DEPTH][PATH_MAX];
    char interp_guest[PATH_MAX];
    char interp_host[PATH_MAX];
};

static struct pocket_exec_plan g_pending_exec;
static struct pocket_shebang_buf g_shebang_buf;

static inline int pocket_elf_prot(uint32_t pf) {
    int prot = 0;
    if (pf & PF_R) prot |= PROT_READ;
    if (pf & PF_W) prot |= PROT_WRITE;
    if (pf & PF_X) prot |= PROT_EXEC;
    return prot;
}

static inline int pocket_elf_validate_ehdr(const Elf64_Ehdr *eh) {
    if (pr_memcmp(eh->e_ident, ELFMAG, SELFMAG) != 0) return -ENOEXEC;
    if (eh->e_ident[EI_CLASS] != ELFCLASS64) return -ENOEXEC;
    if (eh->e_ident[EI_DATA] != ELFDATA2LSB) return -ENOEXEC;
#if defined(__x86_64__)
    if (eh->e_machine != EM_X86_64) return -ENOEXEC;
#elif defined(__aarch64__)
    if (eh->e_machine != EM_AARCH64) return -ENOEXEC;
#endif
    if (eh->e_type != ET_EXEC && eh->e_type != ET_DYN) return -ENOEXEC;
    if (eh->e_phnum == 0 || eh->e_phnum > POCKET_MAX_PHDRS) return -ENOEXEC;
    if (eh->e_phentsize != sizeof(Elf64_Phdr)) return -ENOEXEC;
    return 0;
}

static inline int pocket_elf_inspect_fd(int fd, int allow_interp, char *interp_out, size_t interp_cap) {
    Elf64_Ehdr eh;
    long rd = pr_pread_all(fd, &eh, sizeof(eh), 0);
    if (rd != (long)sizeof(eh)) return rd < 0 ? (int)rd : -ENOEXEC;
    int vr = pocket_elf_validate_ehdr(&eh);
    if (vr < 0) return vr;

    Elf64_Phdr phdrs[POCKET_MAX_PHDRS];
    size_t ph_bytes = (size_t)eh.e_phnum * sizeof(Elf64_Phdr);
    rd = pr_pread_all(fd, phdrs, ph_bytes, eh.e_phoff);
    if (rd != (long)ph_bytes) return rd < 0 ? (int)rd : -ENOEXEC;

    uint64_t min_vaddr = ~0ULL;
    uint64_t max_vaddr = 0;
    int has_load = 0;
    if (interp_out && interp_cap > 0) interp_out[0] = '\0';

    for (uint16_t i = 0; i < eh.e_phnum; i++) {
        if (phdrs[i].p_type == PT_LOAD) {
            if (phdrs[i].p_filesz > phdrs[i].p_memsz) return -ENOEXEC;
            uint64_t end_v = phdrs[i].p_vaddr + phdrs[i].p_memsz;
            if (end_v < phdrs[i].p_vaddr) return -ENOEXEC;
            uint64_t s = pr_align_down(phdrs[i].p_vaddr, g_pocket.page_size);
            uint64_t e = pr_align_up(end_v, g_pocket.page_size);
            if (e < end_v || e <= s) return -ENOEXEC;
            if (s < min_vaddr) min_vaddr = s;
            if (e > max_vaddr) max_vaddr = e;
            has_load = 1;
        } else if (phdrs[i].p_type == PT_INTERP) {
            if (!allow_interp) return -ENOEXEC;
            if (phdrs[i].p_filesz == 0 || phdrs[i].p_filesz >= interp_cap) return -ENOEXEC;
            long ird = pr_pread_all(fd, interp_out, phdrs[i].p_filesz, phdrs[i].p_offset);
            if (ird != (long)phdrs[i].p_filesz) return -ENOEXEC;
            interp_out[phdrs[i].p_filesz - 1] = '\0';
        }
    }
    if (!has_load || max_vaddr <= min_vaddr) return -ENOEXEC;
    uint64_t span = max_vaddr - min_vaddr;
    if (span > POCKET_MAX_IMAGE_SPAN) return -ENOMEM;
    uint64_t span_aligned = pr_align_up(span, g_pocket.page_size);
    if (span_aligned < span) return -ENOMEM;
    if (eh.e_type == ET_EXEC) {
        if (min_vaddr < 0x10000 || max_vaddr > POCKET_USER_ADDR_LIMIT) return -ENOMEM;
        if (pocket_is_runtime_addr(min_vaddr, max_vaddr)) return -ENOMEM;
        if (pocket_is_thread_alt_range(min_vaddr, max_vaddr)) return -ENOMEM;
    } else {
        long probe = raw_sys6(__NR_mmap, 0, (long)span_aligned, PROT_NONE,
                              MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (probe < 0) return (int)probe;
        raw_sys2(__NR_munmap, probe, (long)span_aligned);
    }
    for (uint16_t i = 0; i < eh.e_phnum; i++) {
        if (phdrs[i].p_type != PT_LOAD) continue;
        uint64_t end_v = phdrs[i].p_vaddr + phdrs[i].p_memsz;
        uint64_t s = pr_align_down(phdrs[i].p_vaddr, g_pocket.page_size);
        uint64_t e = pr_align_up(end_v, g_pocket.page_size);
        uint64_t seg_len = e - s;
        int pprot = PROT_NONE;
        if (phdrs[i].p_flags & PF_R) pprot |= PROT_READ;
        if (phdrs[i].p_flags & PF_W) pprot |= PROT_WRITE;
        if (pprot != PROT_NONE) {
            long pm = raw_sys6(__NR_mmap, 0, (long)seg_len, pprot, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
            if (pm < 0) return (int)pm;
            raw_sys2(__NR_munmap, pm, (long)seg_len);
        }
        if (phdrs[i].p_filesz > 0) {
            if (phdrs[i].p_offset > 0x7fffffffffffffffULL) return -ENOEXEC;
            uint64_t page_delta = phdrs[i].p_vaddr & (g_pocket.page_size - 1);
            uint64_t file_off = pr_align_down(phdrs[i].p_offset, g_pocket.page_size);
            uint64_t fend = page_delta + phdrs[i].p_filesz;
            uint64_t file_len = pr_align_up(fend, g_pocket.page_size);
            if (file_len < fend) return -ENOEXEC;
            long fm = raw_sys6(__NR_mmap, 0, (long)file_len, PROT_READ, MAP_PRIVATE, fd, (long)file_off);
            if (fm < 0) {
                if (fm != -EACCES && fm != -EPERM) return (int)fm;
            } else {
                raw_sys2(__NR_munmap, fm, (long)file_len);
            }
        }
    }
    return 0;
}

static inline int pocket_map_segment(int fd, uint64_t load_bias, const Elf64_Phdr *ph) {
    uint64_t pgsz = g_pocket.page_size;
    uint64_t vaddr = load_bias + ph->p_vaddr;
    uint64_t seg_start = pr_align_down(vaddr, pgsz);
    uint64_t page_delta = vaddr - seg_start;
    uint64_t file_off = pr_align_down(ph->p_offset, pgsz);
    uint64_t file_map_len = pr_align_up(page_delta + ph->p_filesz, pgsz);
    uint64_t mem_map_len = pr_align_up(page_delta + ph->p_memsz, pgsz);
    int prot = pocket_elf_prot(ph->p_flags);

    if (ph->p_filesz > 0) {
        int use_anon = g_pocket.force_noexec_fallback && (prot & PROT_EXEC);
        long mapped = -EACCES;
        if (!use_anon) {
            mapped = raw_sys6(__NR_mmap, (long)seg_start, (long)file_map_len,
                              prot, MAP_PRIVATE | MAP_FIXED, fd, (long)file_off);
        }
        if (mapped < 0) {
            if (mapped != -EACCES && mapped != -EPERM && !use_anon) return (int)mapped;
            long anon = raw_sys6(__NR_mmap, (long)seg_start, (long)mem_map_len,
                                 PROT_READ | PROT_WRITE,
                                 MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED, -1, 0);
            if (anon < 0) return (int)anon;
            long rd = pr_pread_all(fd, (void *)(uintptr_t)vaddr, ph->p_filesz, ph->p_offset);
            if (rd < 0 || (uint64_t)rd != ph->p_filesz) return rd < 0 ? (int)rd : -EIO;
            if (prot & PROT_EXEC) pocket_flush_icache((void *)(uintptr_t)seg_start, (size_t)mem_map_len);
            long mp = raw_sys3(__NR_mprotect, (long)seg_start, (long)mem_map_len, prot);
            if (mp < 0) return (int)mp;
            return 0;
        }
        if ((ph->p_flags & PF_W) && ph->p_memsz > ph->p_filesz) {
            uint64_t bss_start = vaddr + ph->p_filesz;
            uint64_t page_end = seg_start + file_map_len;
            uint64_t bss_end = vaddr + ph->p_memsz;
            uint64_t zero_end = bss_end < page_end ? bss_end : page_end;
            if (zero_end > bss_start) {
                pr_memset((void *)(uintptr_t)bss_start, 0, (size_t)(zero_end - bss_start));
            }
        }
    }

    if (mem_map_len > file_map_len) {
        uint64_t bss_map_start = seg_start + file_map_len;
        uint64_t bss_map_len = mem_map_len - file_map_len;
        long anon = raw_sys6(__NR_mmap, (long)bss_map_start, (long)bss_map_len,
                             prot, MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED, -1, 0);
        if (anon < 0) return (int)anon;
    }
    return 0;
}

static inline int pocket_load_elf_fd(int fd, struct pocket_elf_info *out) {
    Elf64_Ehdr eh;
    long rd = pr_pread_all(fd, &eh, sizeof(eh), 0);
    if (rd != (long)sizeof(eh)) return rd < 0 ? (int)rd : -ENOEXEC;
    int vr = pocket_elf_validate_ehdr(&eh);
    if (vr < 0) return vr;

    Elf64_Phdr phdrs[POCKET_MAX_PHDRS];
    size_t ph_bytes = (size_t)eh.e_phnum * sizeof(Elf64_Phdr);
    rd = pr_pread_all(fd, phdrs, ph_bytes, eh.e_phoff);
    if (rd != (long)ph_bytes) return rd < 0 ? (int)rd : -ENOEXEC;

    uint64_t min_vaddr = ~0ULL;
    uint64_t max_vaddr = 0;
    int has_load = 0;
    out->has_interp = 0;
    out->interp[0] = '\0';
    out->phdr_addr = 0;

    for (uint16_t i = 0; i < eh.e_phnum; i++) {
        if (phdrs[i].p_type == PT_LOAD) {
            uint64_t s = pr_align_down(phdrs[i].p_vaddr, g_pocket.page_size);
            uint64_t e = pr_align_up(phdrs[i].p_vaddr + phdrs[i].p_memsz, g_pocket.page_size);
            if (s < min_vaddr) min_vaddr = s;
            if (e > max_vaddr) max_vaddr = e;
            has_load = 1;
        }
    }
    if (!has_load || max_vaddr <= min_vaddr) return -ENOEXEC;

    uint64_t span = max_vaddr - min_vaddr;
    uint64_t load_bias = 0;
    if (eh.e_type == ET_DYN) {
        long res = raw_sys6(__NR_mmap, 0, (long)span, PROT_NONE,
                            MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (res < 0) return (int)res;
        load_bias = (uint64_t)res - min_vaddr;
    } else {
        if (pocket_is_runtime_addr(min_vaddr, max_vaddr)) return -ENOMEM;
        if (pocket_is_thread_alt_range(min_vaddr, max_vaddr)) return -ENOMEM;
        long res = raw_sys6(__NR_mmap, (long)min_vaddr, (long)span, PROT_NONE,
                            MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED, -1, 0);
        if (res < 0) return (int)res;
        load_bias = 0;
    }

    for (uint16_t i = 0; i < eh.e_phnum; i++) {
        if (phdrs[i].p_type == PT_LOAD) {
            int mr = pocket_map_segment(fd, load_bias, &phdrs[i]);
            if (mr < 0) return mr;
            if (out->phdr_addr == 0 &&
                eh.e_phoff >= phdrs[i].p_offset &&
                eh.e_phoff < phdrs[i].p_offset + phdrs[i].p_filesz) {
                out->phdr_addr = load_bias + phdrs[i].p_vaddr + (eh.e_phoff - phdrs[i].p_offset);
            }
        } else if (phdrs[i].p_type == PT_PHDR) {
            out->phdr_addr = load_bias + phdrs[i].p_vaddr;
        }
    }

    out->load_bias = load_bias;
    out->entry = load_bias + eh.e_entry;
    out->phentsize = eh.e_phentsize;
    out->phnum = eh.e_phnum;
    return 0;
}

static void pocket_thread_exit_handler(int sig) {
    (void)sig;
    raw_sys1(__NR_exit, 0);
    for (;;) {}
}

static inline void pocket_terminate_sibling_threads(void) {
    long pid = raw_sys0(__NR_getpid);
    long my_tid = raw_sys0(__NR_gettid);

    struct pocket_sigaction sa;
    pr_memset(&sa, 0, sizeof(sa));
    sa.handler = &pocket_thread_exit_handler;
    sa.flags = SA_NODEFER;
#if defined(__x86_64__)
    sa.flags |= SA_RESTORER;
    sa.restorer = &pocket_sigreturn_trampoline;
#endif
    raw_sys4(__NR_rt_sigaction, POCKET_EXIT_THREAD_SIG, (long)&sa, 0, 8);

    for (int attempt = 0; attempt < 200; attempt++) {
        int dir_fd = (int)raw_sys4(__NR_openat, AT_FDCWD, (long)"/proc/self/task",
                                   O_RDONLY | O_DIRECTORY | O_CLOEXEC, 0);
        if (dir_fd < 0) break;
        int others = 0;
        char buf[4096];
        for (;;) {
            long n = raw_sys3(__NR_getdents64, dir_fd, (long)buf, sizeof(buf));
            if (n <= 0) break;
            long off = 0;
            while (off < n) {
                struct pocket_linux_dirent64 *d = (struct pocket_linux_dirent64 *)(buf + off);
                off += d->d_reclen;
                if (d->d_name[0] == '.') continue;
                uint64_t tid = 0;
                if (pr_parse_u64(d->d_name, &tid) < 0) continue;
                if ((long)tid != my_tid) {
                    others++;
                    raw_sys3(__NR_tgkill, pid, (long)tid, POCKET_EXIT_THREAD_SIG);
                }
            }
        }
        raw_sys1(__NR_close, dir_fd);
        if (others == 0) break;
        raw_sys0(__NR_sched_yield);
    }
}

static inline void pocket_close_cloexec_fds(int keep1, int keep2) {
    int dir_fd = (int)raw_sys4(__NR_openat, AT_FDCWD, (long)"/proc/self/fd",
                               O_RDONLY | O_DIRECTORY | O_CLOEXEC, 0);
    if (dir_fd < 0) return;

    char buf[4096];
    for (;;) {
        long n = raw_sys3(__NR_getdents64, dir_fd, (long)buf, sizeof(buf));
        if (n <= 0) break;
        long off = 0;
        while (off < n) {
            struct pocket_linux_dirent64 *d = (struct pocket_linux_dirent64 *)(buf + off);
            off += d->d_reclen;
            if (d->d_name[0] == '.') continue;
            uint64_t fdn = 0;
            if (pr_parse_u64(d->d_name, &fdn) < 0) continue;
            int fd = (int)fdn;
            if (fd == dir_fd || fd == keep1 || fd == keep2) continue;
            long flags = raw_sys3(__NR_fcntl, fd, F_GETFD, 0);
            if (flags > 0 && (flags & FD_CLOEXEC)) {
                raw_sys1(__NR_close, fd);
            }
        }
    }
    raw_sys1(__NR_close, dir_fd);
}

static inline void pocket_reset_signals_for_exec(void) {
    for (int sig = 1; sig <= 64; sig++) {
        if (sig == SIGKILL || sig == SIGSTOP || sig == SIGSYS) continue;
        struct pocket_sigaction cur;
        pr_memset(&cur, 0, sizeof(cur));
        if (raw_sys4(__NR_rt_sigaction, sig, 0, (long)&cur, 8) == 0) {
            if ((uintptr_t)cur.handler != (uintptr_t)SIG_IGN &&
                (uintptr_t)cur.handler != (uintptr_t)SIG_DFL) {
                struct pocket_sigaction dfl;
                pr_memset(&dfl, 0, sizeof(dfl));
                dfl.handler = (void (*)(int))SIG_DFL;
                raw_sys4(__NR_rt_sigaction, sig, (long)&dfl, 0, 8);
            }
        }
    }
    g_pocket.guest_sigsys_installed = 0;
    pr_memset(&g_pocket.guest_sigsys_action, 0, sizeof(g_pocket.guest_sigsys_action));
    g_pocket.guest_sigaltstack.ss_sp = NULL;
    g_pocket.guest_sigaltstack.ss_flags = SS_DISABLE;
    g_pocket.guest_sigaltstack.ss_size = 0;
}

static inline int pocket_is_preserved_special_vma(const char *name) {
    if (!name || name[0] != '[') return 0;
    if (pr_strcmp(name, "[vdso]") == 0) return 1;
    if (pr_strcmp(name, "[vvar]") == 0) return 1;
    if (pr_strcmp(name, "[vvar_vclock]") == 0) return 1;
    if (pr_strcmp(name, "[vsyscall]") == 0) return 1;
    if (pr_strcmp(name, "[vectors]") == 0) return 1;
    return 0;
}

static inline void pocket_unmap_old_guest_vmas(void) {
    if (g_pocket.initial_brk != 0) {
        raw_sys1(__NR_brk, (long)g_pocket.initial_brk);
    }

    for (;;) {
        int fd = (int)raw_sys4(__NR_openat, AT_FDCWD, (long)"/proc/self/maps", O_RDONLY | O_CLOEXEC, 0);
        if (fd < 0) return;

        struct pocket_vma to_unmap[256];
        int unmap_count = 0;

        char buf[4096];
        char line[512];
        size_t line_len = 0;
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
                        pr_parse_hex_u64(p + 1, &p, &e) == 0 && e > s) {
                        const char *name = NULL;
                        int spaces = 0;
                        while (*p) {
                            if (*p == ' ') {
                                while (*p == ' ') p++;
                                spaces++;
                                if (spaces == 5) {
                                    name = p;
                                    break;
                                }
                            } else {
                                p++;
                            }
                        }
                        if (!pocket_is_runtime_addr(s, e) &&
                            !pocket_is_thread_alt_range(s, e) &&
                            !pocket_is_preserved_special_vma(name)) {
                            if (unmap_count < 256) {
                                to_unmap[unmap_count].start = s;
                                to_unmap[unmap_count].end = e;
                                unmap_count++;
                            }
                        }
                    }
                    line_len = 0;
                } else {
                    line[line_len++] = c;
                }
            }
        }
        raw_sys1(__NR_close, fd);

        if (unmap_count == 0) break;
        int unmapped = 0;
        for (int i = 0; i < unmap_count; i++) {
            if (raw_sys2(__NR_munmap, (long)to_unmap[i].start, (long)(to_unmap[i].end - to_unmap[i].start)) == 0) {
                unmapped++;
            }
        }
        if (unmapped == 0) break;
    }
}

static inline int pocket_exec_plan_push_str(struct pocket_exec_plan *plan, const char *s, size_t *out_off) {
    if (pocket_bad_user_ptr(s)) return -EFAULT;
    if (plan->str_used >= POCKET_EXEC_SCRATCH_SIZE) return -E2BIG;
    size_t remain = POCKET_EXEC_SCRATCH_SIZE - plan->str_used;
    int len = pocket_copy_user_string((char *)(g_pocket.exec_scratch + plan->str_used), remain, s);
    if (len < 0) return len == -ENAMETOOLONG ? -E2BIG : len;
    *out_off = plan->str_used;
    plan->str_used += (size_t)len + 1;
    return 0;
}

static inline int pocket_read_user_ptr(const char *const *arr, int i, const char **out) {
    const void *slot = (const void *)((const uint8_t *)(const void *)arr + (size_t)i * sizeof(void *));
    void *val = NULL;
    int rc = pocket_copy_from_user(&val, slot, sizeof(val));
    if (rc < 0) return rc;
    *out = (const char *)val;
    return 0;
}

static __attribute__((noinline)) int pocket_prepare_exec(int dirfd, const char *raw_path,
                                                         const char *const *argv, const char *const *envp,
                                                         struct pocket_exec_plan *plan) {
    pr_memset(plan, 0, sizeof(*plan));
    plan->elf_fd = -1;
    plan->interp_fd = -1;

    char *cur_guest = g_shebang_buf.cur_guest;
    char *cur_host = g_shebang_buf.cur_host;
    int shebang_depth = 0;

    int cr = pocket_canonicalize(dirfd, raw_path, 1, cur_guest, PATH_MAX, cur_host, PATH_MAX);
    if (cr < 0) return cr;

    int fd = -1;
    int ifd = -1;
    for (;;) {
        struct pocket_kernel_stat st;
        long sr = raw_sys4(__NR_newfstatat, AT_FDCWD, (long)cur_host, (long)&st, 0);
        if (sr < 0) return (int)sr;
        if ((st.st_mode & S_IFMT) == S_IFDIR) return -EACCES;
        if ((st.st_mode & 0111) == 0) return -EACCES;

        fd = (int)raw_sys4(__NR_openat, AT_FDCWD, (long)cur_host, O_RDONLY | O_CLOEXEC, 0);
        if (fd < 0) return fd;

        char hdr[256];
        long n = pr_pread_all(fd, hdr, sizeof(hdr) - 1, 0);
        if (n < 4) {
            raw_sys1(__NR_close, fd);
            return -ENOEXEC;
        }
        hdr[n] = '\0';

        if (hdr[0] == '#' && hdr[1] == '!') {
            raw_sys1(__NR_close, fd);
            fd = -1;
            if (shebang_depth >= POCKET_MAX_SHEBANG_DEPTH) return -ELOOP;
            char *p = hdr + 2;
            while (*p == ' ' || *p == '\t') p++;
            char *interp_start = p;
            while (*p && *p != ' ' && *p != '\t' && *p != '\n' && *p != '\r') p++;
            size_t ilen = (size_t)(p - interp_start);
            if (ilen == 0 || ilen >= PATH_MAX) return -ENOEXEC;
            pr_memcpy(g_shebang_buf.interp[shebang_depth], interp_start, ilen);
            g_shebang_buf.interp[shebang_depth][ilen] = '\0';

            g_shebang_buf.has_opt[shebang_depth] = 0;
            while (*p == ' ' || *p == '\t') p++;
            if (*p && *p != '\n' && *p != '\r') {
                char *opt_start = p;
                while (*p && *p != '\n' && *p != '\r') p++;
                while (p > opt_start && (p[-1] == ' ' || p[-1] == '\t')) p--;
                size_t olen = (size_t)(p - opt_start);
                if (olen > 0 && olen < PATH_MAX) {
                    pr_memcpy(g_shebang_buf.opt[shebang_depth], opt_start, olen);
                    g_shebang_buf.opt[shebang_depth][olen] = '\0';
                    g_shebang_buf.has_opt[shebang_depth] = 1;
                }
            }
            pr_copy_str(g_shebang_buf.script[shebang_depth], PATH_MAX, cur_guest);
            const char *next_interp = g_shebang_buf.interp[shebang_depth];
            shebang_depth++;

            cr = pocket_canonicalize(AT_FDCWD, next_interp, 1, cur_guest, PATH_MAX, cur_host, PATH_MAX);
            if (cr < 0) return cr;
            continue;
        }

        int ir = pocket_elf_inspect_fd(fd, 1, g_shebang_buf.interp_guest, PATH_MAX);
        if (ir < 0) {
            raw_sys1(__NR_close, fd);
            return ir;
        }
        if (g_shebang_buf.interp_guest[0] != '\0') {
            int icr = pocket_canonicalize(AT_FDCWD, g_shebang_buf.interp_guest, 1,
                                          NULL, 0, g_shebang_buf.interp_host, PATH_MAX);
            if (icr < 0) {
                raw_sys1(__NR_close, fd);
                return icr;
            }
            struct pocket_kernel_stat ist;
            long isr = raw_sys4(__NR_newfstatat, AT_FDCWD, (long)g_shebang_buf.interp_host, (long)&ist, 0);
            if (isr < 0) {
                raw_sys1(__NR_close, fd);
                return (int)isr;
            }
            if ((ist.st_mode & S_IFMT) == S_IFDIR) {
                raw_sys1(__NR_close, fd);
                return -EACCES;
            }
            ifd = (int)raw_sys4(__NR_openat, AT_FDCWD, (long)g_shebang_buf.interp_host, O_RDONLY | O_CLOEXEC, 0);
            if (ifd < 0) {
                raw_sys1(__NR_close, fd);
                return ifd;
            }
            int iir = pocket_elf_inspect_fd(ifd, 0, NULL, 0);
            if (iir < 0) {
                raw_sys1(__NR_close, ifd);
                raw_sys1(__NR_close, fd);
                return iir;
            }
        }
        break;
    }

    plan->elf_fd = fd;
    plan->interp_fd = ifd;
    pr_copy_str(plan->guest_exe, sizeof(plan->guest_exe), cur_guest);
    pr_copy_str(plan->host_exe, sizeof(plan->host_exe), cur_host);

    int rc = 0;
    if (shebang_depth > 0) {
        for (int i = shebang_depth - 1; i >= 0; i--) {
            if (plan->argc >= 4094) { rc = -E2BIG; goto fail; }
            rc = pocket_exec_plan_push_str(plan, g_shebang_buf.interp[i], &plan->argv_offsets[plan->argc++]);
            if (rc < 0) goto fail;
            if (g_shebang_buf.has_opt[i]) {
                rc = pocket_exec_plan_push_str(plan, g_shebang_buf.opt[i], &plan->argv_offsets[plan->argc++]);
                if (rc < 0) goto fail;
            }
        }
        rc = pocket_exec_plan_push_str(plan, g_shebang_buf.script[0], &plan->argv_offsets[plan->argc++]);
        if (rc < 0) goto fail;
        if (argv && !pocket_bad_user_ptr(argv)) {
            const char *arg0 = NULL;
            rc = pocket_read_user_ptr(argv, 0, &arg0);
            if (rc < 0) goto fail;
            if (arg0) {
                for (int i = 1; i < 4095; i++) {
                    const char *arg = NULL;
                    rc = pocket_read_user_ptr(argv, i, &arg);
                    if (rc < 0) goto fail;
                    if (!arg) break;
                    if (plan->argc >= 4095) { rc = -E2BIG; goto fail; }
                    rc = pocket_exec_plan_push_str(plan, arg, &plan->argv_offsets[plan->argc++]);
                    if (rc < 0) goto fail;
                }
            }
        }
    } else if (argv) {
        if (pocket_bad_user_ptr(argv)) { rc = -EFAULT; goto fail; }
        for (int i = 0; i < 4095; i++) {
            const char *arg = NULL;
            rc = pocket_read_user_ptr(argv, i, &arg);
            if (rc < 0) goto fail;
            if (!arg) break;
            if (plan->argc >= 4095) { rc = -E2BIG; goto fail; }
            rc = pocket_exec_plan_push_str(plan, arg, &plan->argv_offsets[plan->argc++]);
            if (rc < 0) goto fail;
        }
    }

    if (envp) {
        if (pocket_bad_user_ptr(envp)) { rc = -EFAULT; goto fail; }
        for (int i = 0; i < 4095; i++) {
            const char *ev = NULL;
            rc = pocket_read_user_ptr(envp, i, &ev);
            if (rc < 0) goto fail;
            if (!ev) break;
            if (plan->envc >= 4095) { rc = -E2BIG; goto fail; }
            rc = pocket_exec_plan_push_str(plan, ev, &plan->envp_offsets[plan->envc++]);
            if (rc < 0) goto fail;
        }
    }
    return 0;

fail:
    if (plan->interp_fd >= 0) raw_sys1(__NR_close, plan->interp_fd);
    if (plan->elf_fd >= 0) raw_sys1(__NR_close, plan->elf_fd);
    plan->elf_fd = -1;
    plan->interp_fd = -1;
    return rc;
}

static inline uint64_t pocket_build_guest_stack(const struct pocket_exec_plan *plan,
                                                const struct pocket_elf_info *main_elf,
                                                uint64_t interp_base) {
    long stack_base = raw_sys6(__NR_mmap, 0, POCKET_GUEST_STACK_SIZE,
                               PROT_READ | PROT_WRITE,
                               MAP_PRIVATE | MAP_ANONYMOUS | MAP_STACK, -1, 0);
    if (stack_base < 0) pr_die_msg("guest stack mmap failed", 92);

    uint8_t *sp = (uint8_t *)(uintptr_t)stack_base + POCKET_GUEST_STACK_SIZE;

    uint8_t rand_bytes[16];
    long gr = raw_sys3(__NR_getrandom, (long)rand_bytes, sizeof(rand_bytes), 0);
    if (gr != 16) {
        for (int i = 0; i < 16; i++) rand_bytes[i] = (uint8_t)(0xA5 ^ (i * 17));
    }
    sp -= 16;
    uint64_t rand_addr = (uint64_t)(uintptr_t)sp;
    pr_memcpy(sp, rand_bytes, 16);

    size_t execfn_len = pr_strlen(plan->guest_exe) + 1;
    sp -= execfn_len;
    uint64_t execfn_addr = (uint64_t)(uintptr_t)sp;
    pr_memcpy(sp, plan->guest_exe, execfn_len);

    uint64_t env_ptrs[4096];
    for (int i = plan->envc - 1; i >= 0; i--) {
        const char *s = (const char *)(g_pocket.exec_scratch + plan->envp_offsets[i]);
        size_t len = pr_strlen(s) + 1;
        sp -= len;
        pr_memcpy(sp, s, len);
        env_ptrs[i] = (uint64_t)(uintptr_t)sp;
    }

    uint64_t arg_ptrs[4096];
    for (int i = plan->argc - 1; i >= 0; i--) {
        const char *s = (const char *)(g_pocket.exec_scratch + plan->argv_offsets[i]);
        size_t len = pr_strlen(s) + 1;
        sp -= len;
        pr_memcpy(sp, s, len);
        arg_ptrs[i] = (uint64_t)(uintptr_t)sp;
    }

    uint64_t auxv[48];
    int ai = 0;
    auxv[ai++] = AT_PHDR;    auxv[ai++] = main_elf->phdr_addr;
    auxv[ai++] = AT_PHENT;   auxv[ai++] = main_elf->phentsize;
    auxv[ai++] = AT_PHNUM;   auxv[ai++] = main_elf->phnum;
    auxv[ai++] = AT_PAGESZ;  auxv[ai++] = g_pocket.page_size;
    auxv[ai++] = AT_BASE;    auxv[ai++] = interp_base;
    auxv[ai++] = AT_FLAGS;   auxv[ai++] = 0;
    auxv[ai++] = AT_ENTRY;   auxv[ai++] = main_elf->entry;
    auxv[ai++] = AT_UID;     auxv[ai++] = g_pocket.fake_id_enabled ? g_pocket.fake_uid : g_pocket.real_uid;
    auxv[ai++] = AT_EUID;    auxv[ai++] = g_pocket.fake_id_enabled ? g_pocket.fake_uid : g_pocket.real_uid;
    auxv[ai++] = AT_GID;     auxv[ai++] = g_pocket.fake_id_enabled ? g_pocket.fake_gid : g_pocket.real_gid;
    auxv[ai++] = AT_EGID;    auxv[ai++] = g_pocket.fake_id_enabled ? g_pocket.fake_gid : g_pocket.real_gid;
    auxv[ai++] = AT_SECURE;  auxv[ai++] = 0;
    auxv[ai++] = AT_RANDOM;  auxv[ai++] = rand_addr;
    auxv[ai++] = AT_EXECFN;  auxv[ai++] = execfn_addr;
    if (g_pocket.aux_sysinfo_ehdr) {
        auxv[ai++] = AT_SYSINFO_EHDR; auxv[ai++] = g_pocket.aux_sysinfo_ehdr;
    }
    if (g_pocket.aux_hwcap) {
        auxv[ai++] = AT_HWCAP; auxv[ai++] = g_pocket.aux_hwcap;
    }
    if (g_pocket.aux_hwcap2) {
        auxv[ai++] = AT_HWCAP2; auxv[ai++] = g_pocket.aux_hwcap2;
    }
    auxv[ai++] = AT_CLKTCK;  auxv[ai++] = g_pocket.aux_clktck ? g_pocket.aux_clktck : 100;
    auxv[ai++] = AT_NULL;    auxv[ai++] = 0;

    size_t words = 1 + (size_t)plan->argc + 1 + (size_t)plan->envc + 1 + (size_t)ai;
    uintptr_t aligned = pr_align_down((uintptr_t)sp, 16);
    if ((words & 1) != 0) aligned -= 8;
    uint64_t *slot = (uint64_t *)(aligned - words * sizeof(uint64_t));
    uint64_t guest_sp = (uint64_t)(uintptr_t)slot;

    *slot++ = (uint64_t)plan->argc;
    for (int i = 0; i < plan->argc; i++) *slot++ = arg_ptrs[i];
    *slot++ = 0;
    for (int i = 0; i < plan->envc; i++) *slot++ = env_ptrs[i];
    *slot++ = 0;
    for (int i = 0; i < ai; i++) *slot++ = auxv[i];

    return guest_sp;
}

static void pocket_commit_exec_on_rt_stack(void *unused) {
    (void)unused;
    struct pocket_exec_plan *plan = &g_pending_exec;

    pocket_terminate_sibling_threads();
    pocket_close_cloexec_fds(plan->elf_fd, plan->interp_fd);
    pocket_reset_signals_for_exec();
    raw_sys1(__NR_set_tid_address, 0);
    raw_sys2(__NR_set_robust_list, 0, 24);

    if (g_pocket.scratch_pool) {
        for (int i = 0; i < POCKET_SCRATCH_SLOTS; i++) {
            __atomic_store_n(&g_pocket.scratch_pool[i].in_use, 0, __ATOMIC_RELAXED);
        }
    }

    pr_copy_str(g_pocket.guest_exe, sizeof(g_pocket.guest_exe), plan->guest_exe);
    pr_copy_str(g_pocket.host_exe, sizeof(g_pocket.host_exe), plan->host_exe);

    const char *base = pr_strrchr(plan->guest_exe, '/');
    base = base ? base + 1 : plan->guest_exe;
    char comm[16];
    size_t clen = pr_strlen(base);
    if (clen > 15) clen = 15;
    pr_memcpy(comm, base, clen);
    comm[clen] = '\0';
    raw_sys2(__NR_prctl, PR_SET_NAME, (long)comm);

    pocket_unmap_old_guest_vmas();

    struct pocket_elf_info main_elf;
    int lr = pocket_load_elf_fd(plan->elf_fd, &main_elf);
    raw_sys1(__NR_close, plan->elf_fd);
    plan->elf_fd = -1;
    if (lr < 0) pr_die_msg("load main elf failed", 127);

    uint64_t interp_base = 0;
    uint64_t jump_entry = main_elf.entry;
    if (plan->interp_fd >= 0) {
        struct pocket_elf_info interp_elf;
        int ilr = pocket_load_elf_fd(plan->interp_fd, &interp_elf);
        raw_sys1(__NR_close, plan->interp_fd);
        plan->interp_fd = -1;
        if (ilr < 0) pr_die_msg("load PT_INTERP failed", 127);
        interp_base = interp_elf.load_bias;
        jump_entry = interp_elf.entry;
    }

    uint64_t guest_sp = pocket_build_guest_stack(plan, &main_elf, interp_base);

    struct pocket_sigaltstack ss;
    ss.ss_sp = g_pocket.altstack;
    ss.ss_flags = 0;
    ss.ss_size = POCKET_ALTSTACK_SIZE;
    raw_sys2(__NR_sigaltstack, (long)&ss, 0);

    for (int i = 0; i < POCKET_MAX_THREAD_ALTS; i++) {
        uint8_t *base = g_pocket.thread_alts[i].base;
        if (base) {
            raw_sys2(__NR_munmap, (long)base, POCKET_THREAD_ALT_TOTAL);
            g_pocket.thread_alts[i].base = NULL;
        }
        g_pocket.thread_alts[i].state = 0;
        g_pocket.thread_alts[i].tid = 0;
    }

    __atomic_store_n(&g_pocket.exec_lock, 0, __ATOMIC_RELEASE);
    pocket_enter_guest(jump_entry, guest_sp);
}

static __attribute__((noinline)) int pocket_do_execve(int dirfd, const char *raw_path,
                                                      const char *const *argv, const char *const *envp) {
    while (__atomic_exchange_n(&g_pocket.exec_lock, 1, __ATOMIC_ACQUIRE) != 0) {
        raw_sys0(__NR_sched_yield);
    }
    int pr = pocket_prepare_exec(dirfd, raw_path, argv, envp, &g_pending_exec);
    if (pr < 0) {
        __atomic_store_n(&g_pocket.exec_lock, 0, __ATOMIC_RELEASE);
        return pr;
    }
    pocket_switch_and_call(g_pocket.exec_stack + POCKET_EXEC_STACK_SIZE,
                           pocket_commit_exec_on_rt_stack, NULL);
}

#endif
