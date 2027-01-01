#ifndef POCKETROOT_PATH_H
#define POCKETROOT_PATH_H

#include "state.h"

#define POCKET_MAX_SYMLINK_DEPTH 40

static inline int pocket_parse_proc_subpath(const char *guest_path, int *is_self_out, const char **sub_out) {
    if (pr_strncmp(guest_path, "/proc/", 6) != 0) return 0;
    const char *p = guest_path + 6;
    const char *slash = pr_strchr(p, '/');
    if (!slash || slash == p) return 0;
    size_t id_len = (size_t)(slash - p);
    int is_self = 0;
    if ((id_len == 4 && pr_strncmp(p, "self", 4) == 0) ||
        (id_len == 11 && pr_strncmp(p, "thread-self", 11) == 0)) {
        is_self = 1;
    } else {
        for (size_t i = 0; i < id_len; i++) {
            if (p[i] < '0' || p[i] > '9') return 0;
        }
        long pid = raw_sys0(__NR_getpid);
        char pid_buf[24];
        size_t plen = pr_fmt_u64(pid_buf, (uint64_t)pid);
        if (id_len == plen && pr_strncmp(p, pid_buf, plen) == 0) is_self = 1;
    }
    const char *sub = slash + 1;
    if (pr_strncmp(sub, "task/", 5) == 0) {
        const char *tidp = sub + 5;
        const char *tslash = pr_strchr(tidp, '/');
        if (tslash && tslash != tidp) {
            size_t tid_len = (size_t)(tslash - tidp);
            int digits = 1;
            for (size_t i = 0; i < tid_len; i++) {
                if (tidp[i] < '0' || tidp[i] > '9') { digits = 0; break; }
            }
            if (digits) {
                long tid = raw_sys0(__NR_gettid);
                char tid_buf[24];
                size_t tl = pr_fmt_u64(tid_buf, (uint64_t)tid);
                if (tid_len == tl && pr_strncmp(tidp, tid_buf, tl) == 0) is_self = 1;
                sub = tslash + 1;
            }
        }
    }
    if (is_self_out) *is_self_out = is_self;
    if (sub_out) *sub_out = sub;
    return 1;
}

static inline int pocket_is_proc_self_exe(const char *guest_path) {
    int is_self = 0;
    const char *sub = NULL;
    if (!pocket_parse_proc_subpath(guest_path, &is_self, &sub)) return 0;
    return is_self && pr_strcmp(sub, "exe") == 0;
}

static inline int pocket_is_proc_any_exe(const char *guest_path) {
    const char *sub = NULL;
    if (!pocket_parse_proc_subpath(guest_path, NULL, &sub)) return 0;
    return pr_strcmp(sub, "exe") == 0;
}

static inline int pocket_is_proc_any_root(const char *guest_path) {
    const char *sub = NULL;
    if (!pocket_parse_proc_subpath(guest_path, NULL, &sub)) return 0;
    return pr_strcmp(sub, "root") == 0;
}

static inline int pocket_is_proc_any_cwd(const char *guest_path) {
    const char *sub = NULL;
    if (!pocket_parse_proc_subpath(guest_path, NULL, &sub)) return 0;
    return pr_strcmp(sub, "cwd") == 0;
}

static inline int pocket_is_proc_any_fd(const char *guest_path) {
    const char *sub = NULL;
    if (!pocket_parse_proc_subpath(guest_path, NULL, &sub)) return 0;
    return pr_strncmp(sub, "fd/", 3) == 0 && sub[3] != '\0' && pr_strchr(sub + 3, '/') == NULL;
}

static inline int pocket_is_proc_any_mem(const char *guest_path) {
    const char *sub = NULL;
    if (!pocket_parse_proc_subpath(guest_path, NULL, &sub)) return 0;
    return pr_strcmp(sub, "mem") == 0;
}

static inline int pocket_is_proc_magic_link(const char *guest_path) {
    return pocket_is_proc_any_root(guest_path) ||
           pocket_is_proc_any_cwd(guest_path) ||
           pocket_is_proc_any_fd(guest_path);
}

static inline int pocket_map_guest_to_host(const char *guest_abs, char *host_out, size_t cap, int *is_magic_out) {
    if (is_magic_out) *is_magic_out = 0;
    for (int i = 0; i < g_pocket.mount_count; i++) {
        const struct pocket_mount *m = &g_pocket.mounts[i];
        if (pr_path_prefix_match(guest_abs, m->guest, m->guest_len)) {
            const char *rest = (m->guest_len == 1) ? guest_abs : (guest_abs + m->guest_len);
            if (*rest == '/' && m->host_len == 1 && m->host[0] == '/') rest++;
            size_t rlen = pr_strlen(rest);
            if (m->host_len + rlen >= cap) return -ENAMETOOLONG;
            pr_memcpy(host_out, m->host, m->host_len);
            pr_memcpy(host_out + m->host_len, rest, rlen + 1);
            if (is_magic_out) *is_magic_out = m->passthrough_magic;
            return 0;
        }
    }
    if (g_pocket.rootfs_len == 1 && g_pocket.rootfs[0] == '/') {
        return pr_copy_str(host_out, cap, guest_abs) < 0 ? -ENAMETOOLONG : 0;
    }
    size_t glen = pr_strlen(guest_abs);
    if (g_pocket.rootfs_len + glen >= cap) return -ENAMETOOLONG;
    pr_memcpy(host_out, g_pocket.rootfs, g_pocket.rootfs_len);
    pr_memcpy(host_out + g_pocket.rootfs_len, guest_abs, glen + 1);
    return 0;
}

static inline int pocket_detranslate_host_to_guest(const char *host_abs, char *guest_out, size_t cap) {
    const struct pocket_mount *best = NULL;
    size_t best_len = 0;
    for (int i = 0; i < g_pocket.mount_count; i++) {
        const struct pocket_mount *m = &g_pocket.mounts[i];
        if (m->host_len > best_len && pr_path_prefix_match(host_abs, m->host, m->host_len)) {
            best = m;
            best_len = m->host_len;
        }
    }
    if (best && (!pr_path_prefix_match(host_abs, g_pocket.rootfs, g_pocket.rootfs_len) ||
                 best->host_len >= g_pocket.rootfs_len)) {
        const char *rest = (best->host_len == 1) ? host_abs : (host_abs + best->host_len);
        if (best->guest_len == 1 && best->guest[0] == '/') {
            if (*rest == '\0') return pr_copy_str(guest_out, cap, "/") < 0 ? -ENAMETOOLONG : 0;
            return pr_copy_str(guest_out, cap, rest) < 0 ? -ENAMETOOLONG : 0;
        }
        size_t rlen = pr_strlen(rest);
        if (best->guest_len + rlen >= cap) return -ENAMETOOLONG;
        pr_memcpy(guest_out, best->guest, best->guest_len);
        pr_memcpy(guest_out + best->guest_len, rest, rlen + 1);
        return 0;
    }
    if (pr_path_prefix_match(host_abs, g_pocket.rootfs, g_pocket.rootfs_len)) {
        const char *rest = (g_pocket.rootfs_len == 1) ? host_abs : (host_abs + g_pocket.rootfs_len);
        if (*rest == '\0') return pr_copy_str(guest_out, cap, "/") < 0 ? -ENAMETOOLONG : 0;
        return pr_copy_str(guest_out, cap, rest) < 0 ? -ENAMETOOLONG : 0;
    }
    return pr_copy_str(guest_out, cap, host_abs) < 0 ? -ENAMETOOLONG : 0;
}

static inline int pocket_get_base_dir_guest(int dirfd, char *guest_base, size_t cap, char *scratch) {
    if (dirfd == AT_FDCWD) {
        long r = raw_sys2(__NR_getcwd, (long)scratch, PATH_MAX);
        if (r < 0) return (int)r;
        return pocket_detranslate_host_to_guest(scratch, guest_base, cap);
    }
    if (dirfd < 0) return -EBADF;
    char proc_fd[64];
    pr_memcpy(proc_fd, "/proc/self/fd/", 14);
    pr_fmt_u64(proc_fd + 14, (uint64_t)(unsigned int)dirfd);
    long n = raw_sys4(__NR_readlinkat, AT_FDCWD, (long)proc_fd, (long)scratch, PATH_MAX - 1);
    if (n < 0) return (int)n;
    scratch[n] = '\0';
    return pocket_detranslate_host_to_guest(scratch, guest_base, cap);
}

static inline int pocket_splice_pending(char *pending, size_t p_off, const char *target, size_t target_len, char *tmp) {
    size_t rem_len = pr_strlen(pending + p_off);
    size_t total = target_len + (rem_len ? 1 + rem_len : 0);
    if (total >= PATH_MAX) return -ENAMETOOLONG;
    if (target_len > 0) pr_memcpy(tmp, target, target_len);
    if (rem_len > 0) {
        if (target_len > 0) {
            tmp[target_len] = '/';
            pr_memcpy(tmp + target_len + 1, pending + p_off, rem_len + 1);
        } else {
            pr_memcpy(tmp, pending + p_off, rem_len + 1);
            total = rem_len;
        }
    } else {
        tmp[target_len] = '\0';
    }
    pr_memcpy(pending, tmp, total + 1);
    return 0;
}

static __attribute__((noinline)) int pocket_canonicalize_in_slot(struct pocket_scratch_slot *slot,
                                                                  int dirfd, const char *raw_path,
                                                                  int follow_final, int no_symlinks,
                                                                  char *guest_out, size_t guest_cap,
                                                                  char *host_out, size_t host_cap) {
    if (pocket_bad_user_ptr(raw_path)) return -EFAULT;

    char *pending = slot->pending;
    char *cur = slot->cur;
    char *tmp_host = slot->tmp;
    char *link_buf = slot->link_buf;
    int rc = 0;

    int raw_len = pocket_copy_user_string(slot->raw, PATH_MAX, raw_path);
    if (raw_len < 0) { rc = raw_len; goto out; }
    const char *path = slot->raw;
    if (path[0] == '\0') { rc = -ENOENT; goto out; }

    if (path[0] == '/') {
        cur[0] = '/';
        cur[1] = '\0';
        if (pr_copy_str(pending, PATH_MAX, path + 1) < 0) { rc = -ENAMETOOLONG; goto out; }
    } else {
        rc = pocket_get_base_dir_guest(dirfd, cur, PATH_MAX, tmp_host);
        if (rc < 0) goto out;
        if (pr_copy_str(pending, PATH_MAX, path) < 0) { rc = -ENAMETOOLONG; goto out; }
    }

    int trailing_slash = 0;
    if (raw_len > 1 && path[raw_len - 1] == '/') trailing_slash = 1;

    int depth = 0;
    size_t p_off = 0;

    while (pending[p_off]) {
        while (pending[p_off] == '/') p_off++;
        if (!pending[p_off]) break;

        size_t seg_start = p_off;
        while (pending[p_off] && pending[p_off] != '/') p_off++;
        size_t seg_len = p_off - seg_start;
        while (pending[p_off] == '/') p_off++;
        int is_last = (pending[p_off] == '\0');

        if (seg_len == 1 && pending[seg_start] == '.') {
            continue;
        }
        if (seg_len == 2 && pending[seg_start] == '.' && pending[seg_start + 1] == '.') {
            size_t clen = pr_strlen(cur);
            if (clen > 1) {
                while (clen > 1 && cur[clen - 1] != '/') clen--;
                if (clen > 1) clen--;
                cur[clen] = '\0';
            }
            continue;
        }

        size_t clen = pr_strlen(cur);
        size_t need = (clen == 1 ? 1 : clen + 1) + seg_len;
        if (need >= PATH_MAX) { rc = -ENAMETOOLONG; goto out; }
        if (clen > 1) cur[clen++] = '/';
        pr_memcpy(cur + clen, pending + seg_start, seg_len);
        cur[clen + seg_len] = '\0';

        if (pocket_is_proc_any_mem(cur)) {
            rc = -EACCES;
            goto out;
        }

        if (!is_last || follow_final || trailing_slash) {
            if (pocket_is_proc_any_root(cur)) {
                if (no_symlinks) { rc = -ELOOP; goto out; }
                if (is_last && !follow_final && !trailing_slash) break;
                if (++depth > POCKET_MAX_SYMLINK_DEPTH) { rc = -ELOOP; goto out; }
                cur[0] = '/';
                cur[1] = '\0';
                continue;
            }

            if (pocket_is_proc_self_exe(cur)) {
                if (no_symlinks) { rc = -ELOOP; goto out; }
                if (g_pocket.guest_exe[0] != '\0') {
                    if (is_last && !follow_final && !trailing_slash) break;
                    if (++depth > POCKET_MAX_SYMLINK_DEPTH) { rc = -ELOOP; goto out; }
                    rc = pocket_splice_pending(pending, p_off, g_pocket.guest_exe + 1,
                                               pr_strlen(g_pocket.guest_exe + 1), tmp_host);
                    if (rc < 0) goto out;
                    cur[0] = '/';
                    cur[1] = '\0';
                    p_off = 0;
                    continue;
                }
            }

            if (pocket_is_proc_any_cwd(cur) || (pocket_is_proc_any_fd(cur) && (!is_last || trailing_slash))) {
                if (no_symlinks) { rc = -ELOOP; goto out; }
                int mr = pocket_map_guest_to_host(cur, tmp_host, PATH_MAX, NULL);
                if (mr < 0) { rc = mr; goto out; }
                long lr = raw_sys4(__NR_readlinkat, AT_FDCWD, (long)tmp_host, (long)link_buf, PATH_MAX - 1);
                if (lr > 0) {
                    link_buf[lr] = '\0';
                    if (link_buf[0] == '/') {
                        if (++depth > POCKET_MAX_SYMLINK_DEPTH) { rc = -ELOOP; goto out; }
                        rc = pocket_detranslate_host_to_guest(link_buf, tmp_host, PATH_MAX);
                        if (rc < 0) goto out;
                        const char *rel = tmp_host[0] == '/' ? tmp_host + 1 : tmp_host;
                        rc = pocket_splice_pending(pending, p_off, rel, pr_strlen(rel), link_buf);
                        if (rc < 0) goto out;
                        cur[0] = '/';
                        cur[1] = '\0';
                        p_off = 0;
                        continue;
                    }
                }
            }

            int is_magic = 0;
            int mr = pocket_map_guest_to_host(cur, tmp_host, PATH_MAX, &is_magic);
            if (mr < 0) { rc = mr; goto out; }

            if (!is_magic) {
                long lr = raw_sys4(__NR_readlinkat, AT_FDCWD, (long)tmp_host,
                                   (long)link_buf, PATH_MAX - 1);
                if (lr > 0) {
                    if (no_symlinks) { rc = -ELOOP; goto out; }
                    if (++depth > POCKET_MAX_SYMLINK_DEPTH) { rc = -ELOOP; goto out; }
                    link_buf[lr] = '\0';
                    if (link_buf[0] == '/') {
                        cur[0] = '/';
                        cur[1] = '\0';
                        rc = pocket_splice_pending(pending, p_off, link_buf + 1, (size_t)lr - 1, tmp_host);
                    } else {
                        size_t cur_len = pr_strlen(cur);
                        while (cur_len > 1 && cur[cur_len - 1] != '/') cur_len--;
                        if (cur_len > 1) cur_len--;
                        cur[cur_len] = '\0';
                        rc = pocket_splice_pending(pending, p_off, link_buf, (size_t)lr, tmp_host);
                    }
                    if (rc < 0) goto out;
                    p_off = 0;
                    continue;
                }
            }
        }
    }

    if (no_symlinks) {
        int is_magic = 0;
        int mr = pocket_map_guest_to_host(cur, tmp_host, PATH_MAX, &is_magic);
        if (mr < 0) { rc = mr; goto out; }
        if (!is_magic) {
            long lr = raw_sys4(__NR_readlinkat, AT_FDCWD, (long)tmp_host, (long)link_buf, 1);
            if (lr > 0) { rc = -ELOOP; goto out; }
        } else if (pocket_is_proc_magic_link(cur) || pocket_is_proc_any_exe(cur)) {
            rc = -ELOOP;
            goto out;
        }
    }

    if (guest_out) {
        if (pr_copy_str(guest_out, guest_cap, cur) < 0) { rc = -ENAMETOOLONG; goto out; }
    }
    if (host_out) {
        int mr = pocket_map_guest_to_host(cur, host_out, host_cap, NULL);
        if (mr < 0) { rc = mr; goto out; }
        if (trailing_slash) {
            size_t hlen = pr_strlen(host_out);
            if (hlen > 1 && host_out[hlen - 1] != '/') {
                if (hlen + 1 >= host_cap) { rc = -ENAMETOOLONG; goto out; }
                host_out[hlen] = '/';
                host_out[hlen + 1] = '\0';
            }
        }
    }

out:
    return rc;
}

static inline int pocket_canonicalize_slot(struct pocket_scratch_slot *slot, int dirfd, const char *raw_path,
                                           int follow_final, char *guest_out, size_t guest_cap,
                                           char *host_out, size_t host_cap) {
    return pocket_canonicalize_in_slot(slot, dirfd, raw_path, follow_final, 0,
                                       guest_out, guest_cap, host_out, host_cap);
}

static inline int pocket_canonicalize_flags(int dirfd, const char *raw_path, int follow_final, int no_symlinks,
                                            char *guest_out, size_t guest_cap,
                                            char *host_out, size_t host_cap) {
    struct pocket_scratch_slot *slot = pocket_acquire_scratch();
    if (!slot) return -ENOMEM;
    int rc = pocket_canonicalize_in_slot(slot, dirfd, raw_path, follow_final, no_symlinks,
                                         guest_out, guest_cap, host_out, host_cap);
    pocket_release_scratch(slot);
    return rc;
}

static inline int pocket_canonicalize(int dirfd, const char *raw_path, int follow_final,
                                      char *guest_out, size_t guest_cap,
                                      char *host_out, size_t host_cap) {
    return pocket_canonicalize_flags(dirfd, raw_path, follow_final, 0,
                                     guest_out, guest_cap, host_out, host_cap);
}

#endif
