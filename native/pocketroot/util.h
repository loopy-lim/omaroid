#ifndef POCKETROOT_UTIL_H
#define POCKETROOT_UTIL_H

#include "arch.h"

static inline size_t pr_strlen(const char *s) {
    size_t n = 0;
    while (s[n]) n++;
    return n;
}

static inline int pr_strcmp(const char *a, const char *b) {
    while (*a && *a == *b) {
        a++;
        b++;
    }
    return (int)(unsigned char)*a - (int)(unsigned char)*b;
}

static inline int pr_strncmp(const char *a, const char *b, size_t n) {
    for (size_t i = 0; i < n; i++) {
        if (a[i] != b[i] || !a[i]) {
            return (int)(unsigned char)a[i] - (int)(unsigned char)b[i];
        }
    }
    return 0;
}

static inline void *pr_memcpy(void *dst, const void *src, size_t n) {
    uint8_t *d = (uint8_t *)dst;
    const uint8_t *s = (const uint8_t *)src;
    for (size_t i = 0; i < n; i++) d[i] = s[i];
    return dst;
}

static inline void *pr_memmove(void *dst, const void *src, size_t n) {
    uint8_t *d = (uint8_t *)dst;
    const uint8_t *s = (const uint8_t *)src;
    if (d < s) {
        for (size_t i = 0; i < n; i++) d[i] = s[i];
    } else if (d > s) {
        for (size_t i = n; i > 0; i--) d[i - 1] = s[i - 1];
    }
    return dst;
}

static inline void *pr_memset(void *dst, int c, size_t n) {
    uint8_t *d = (uint8_t *)dst;
    for (size_t i = 0; i < n; i++) d[i] = (uint8_t)c;
    return dst;
}

static inline int pr_memcmp(const void *a, const void *b, size_t n) {
    const uint8_t *x = (const uint8_t *)a;
    const uint8_t *y = (const uint8_t *)b;
    for (size_t i = 0; i < n; i++) {
        if (x[i] != y[i]) return (int)x[i] - (int)y[i];
    }
    return 0;
}

static inline const char *pr_strchr(const char *s, int c) {
    while (*s) {
        if ((unsigned char)*s == (unsigned char)c) return s;
        s++;
    }
    return c == 0 ? s : NULL;
}

static inline const char *pr_strrchr(const char *s, int c) {
    const char *last = NULL;
    while (*s) {
        if ((unsigned char)*s == (unsigned char)c) last = s;
        s++;
    }
    return c == 0 ? s : last;
}

static inline int pr_copy_str(char *dst, size_t cap, const char *src) {
    size_t len = pr_strlen(src);
    if (len >= cap) return -ENAMETOOLONG;
    pr_memcpy(dst, src, len + 1);
    return (int)len;
}

static inline int pr_parse_u64(const char *s, uint64_t *out) {
    if (!s || !*s) return -EINVAL;
    uint64_t v = 0;
    while (*s) {
        if (*s < '0' || *s > '9') return -EINVAL;
        uint64_t next = v * 10 + (uint64_t)(*s - '0');
        if (next < v) return -ERANGE;
        v = next;
        s++;
    }
    *out = v;
    return 0;
}

static inline int pr_parse_hex_u64(const char *s, const char **end, uint64_t *out) {
    uint64_t v = 0;
    int digits = 0;
    while (*s) {
        uint64_t d;
        if (*s >= '0' && *s <= '9') d = (uint64_t)(*s - '0');
        else if (*s >= 'a' && *s <= 'f') d = (uint64_t)(*s - 'a' + 10);
        else if (*s >= 'A' && *s <= 'F') d = (uint64_t)(*s - 'A' + 10);
        else break;
        v = (v << 4) | d;
        digits++;
        s++;
    }
    if (!digits) return -EINVAL;
    if (end) *end = s;
    *out = v;
    return 0;
}

static inline size_t pr_fmt_u64(char *buf, uint64_t v) {
    char tmp[24];
    size_t n = 0;
    do {
        tmp[n++] = (char)('0' + (v % 10));
        v /= 10;
    } while (v);
    for (size_t i = 0; i < n; i++) buf[i] = tmp[n - 1 - i];
    buf[n] = '\0';
    return n;
}

static inline void pr_write_str(int fd, const char *s) {
    size_t len = pr_strlen(s);
    size_t off = 0;
    while (off < len) {
        long w = raw_sys3(__NR_write, fd, (long)(s + off), (long)(len - off));
        if (w <= 0) break;
        off += (size_t)w;
    }
}

static inline void pr_die_msg(const char *msg, int code) {
    pr_write_str(2, "pocketroot: ");
    pr_write_str(2, msg);
    pr_write_str(2, "\n");
    raw_sys1(__NR_exit_group, code);
    for (;;) {}
}

static inline uint64_t pr_align_down(uint64_t v, uint64_t a) {
    return v & ~(a - 1);
}

static inline uint64_t pr_align_up(uint64_t v, uint64_t a) {
    return (v + a - 1) & ~(a - 1);
}

static inline long pr_pread_all(int fd, void *buf, size_t len, uint64_t off) {
    uint8_t *p = (uint8_t *)buf;
    size_t done = 0;
    while (done < len) {
        long r = raw_sys4(__NR_pread64, fd, (long)(p + done), (long)(len - done), (long)(off + done));
        if (r == -EINTR) continue;
        if (r < 0) return r;
        if (r == 0) break;
        done += (size_t)r;
    }
    return (long)done;
}

static inline int pr_path_prefix_match(const char *path, const char *prefix, size_t prefix_len) {
    if (prefix_len == 1 && prefix[0] == '/') return path[0] == '/';
    if (pr_strncmp(path, prefix, prefix_len) != 0) return 0;
    return path[prefix_len] == '\0' || path[prefix_len] == '/';
}

#endif
