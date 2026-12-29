#define _GNU_SOURCE
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <time.h>
#include <unistd.h>
#include <wayland-client.h>

enum { WARMUP = 60, COUNT = 360, END = WARMUP + COUNT, SLOTS = 3 };
struct page {
    struct wl_buffer *buffer;
    uint32_t *pixels;
    int busy;
};

static void released(void *data, struct wl_buffer *buffer) { ((struct page *)data)->busy = 0; }
static void presented(void *data, struct wl_callback *cb, uint32_t time) {
    wl_callback_destroy(cb);
    *(int *)data = 1;
}
static int64_t ns(clockid_t id) {
    struct timespec ts;
    if (clock_gettime(id, &ts)) exit(2);
    return (int64_t)ts.tv_sec * 1000000000 + ts.tv_nsec;
}
static long ticks(const char *pid) {
    char path[80], line[4096];
    snprintf(path, sizeof(path), "/proc/%s/stat", pid);
    FILE *f = fopen(path, "r");
    if (!f || !fgets(line, sizeof(line), f)) exit(3);
    fclose(f);
    char *field = strtok(strrchr(line, ')') + 2, " ");
    for (int i = 3; i < 14; i++) field = strtok(NULL, " ");
    long user = atol(field);
    return user + atol(strtok(NULL, " "));
}

int motion(struct wl_display *display, struct wl_surface *surface, struct wl_shm *shm, int width, int height) {
    if (width < 120 || height < 100 || width > 4096 || height > 4096) return 1;
    static const struct wl_buffer_listener release = {released};
    static const struct wl_callback_listener done = {presented};
    struct page pages[SLOTS] = {};
    int bytes = width * height * 4;
    int fd = memfd_create("motion", MFD_CLOEXEC);
    if (fd < 0 || ftruncate(fd, bytes * SLOTS)) return 1;
    uint8_t *mem = mmap(NULL, bytes * SLOTS, PROT_WRITE | PROT_READ, MAP_SHARED, fd, 0);
    if (mem == MAP_FAILED) return 1;
    struct wl_shm_pool *pool = wl_shm_create_pool(shm, fd, bytes * SLOTS);
    close(fd);
    for (int i = 0; i < SLOTS; ++i) {
        pages[i].pixels = (uint32_t *)(mem + i * bytes);
        pages[i].buffer = wl_shm_pool_create_buffer(pool, i * bytes, width, height, width * 4, WL_SHM_FORMAT_XRGB8888);
        wl_buffer_add_listener(pages[i].buffer, &release, pages + i);
    }
    wl_shm_pool_destroy(pool);
    int64_t stamp[END + 1], cpu = 0;
    long compositor = 0, host = 0;
    const char *hp = getenv("SURFACE_COMPOSITOR"), *rp = getenv("SURFACE_HOST");
    if (!hp || !rp) return 2;
    int partial = getenv("SURFACE_PARTIAL") != NULL;
    const char *weston = getenv("SURFACE_WESTON");
    usleep(500000);
    long idleH = ticks(hp), idleR = ticks(rp), idleW = weston ? ticks(weston) : 0;
    int64_t idle = ns(CLOCK_MONOTONIC);
    sleep(2);
    printf("IDLE %lld %ld %ld %ld\n", (long long)(ns(CLOCK_MONOTONIC) - idle), ticks(hp) - idleH, ticks(rp) - idleR, weston ? ticks(weston) - idleW : 0);
    long westonStart = 0, guestTicks = 0, rendererTicks = 0;
    if (partial) for (int i = 0; i < SLOTS; ++i)
        for (int j = 0; j < width * height; ++j) pages[i].pixels[j] = 0xff3344cc;
    const int changed = partial ? height / 2 : height;
    const int interactive = getenv("SURFACE_INPUT") != NULL;
    extern int wait_input(struct wl_display *, unsigned);
    extern int capture_pointer(struct wl_surface *);
    if (getenv("SURFACE_LOCK") && !capture_pointer(surface)) return 4;
    for (int i = 0; i <= END; ++i) {
        if (interactive && i && !wait_input(display, i)) return 4;
        struct page *p = &pages[i % SLOTS];
        while (p->busy) if (wl_display_dispatch(display) < 0) return 1;
        unsigned color = 0xff000060 | ((16 + (i % 24) * 9) << 16) | ((16 + (i / 24) * 9) << 8);
        for (int j = 0; j < width * changed; ++j) p->pixels[j] = color;
        p->busy = 1;
        int ready = 0;
        wl_surface_attach(surface, p->buffer, 0, 0);
        wl_surface_damage_buffer(surface, 0, 0, width, i ? changed : height);
        wl_callback_add_listener(wl_surface_frame(surface), &done, &ready);
        if (i == WARMUP) {
            if (weston) westonStart = ticks(weston);
            compositor = ticks(hp);
            host = ticks(rp);
            cpu = ns(CLOCK_PROCESS_CPUTIME_ID);
        }
        if (i == END) {
            guestTicks = ticks(hp) - compositor;
            rendererTicks = ticks(rp) - host;
            if (weston) fprintf(stderr, "WESTON %ld\n", ticks(weston) - westonStart);
            cpu = ns(CLOCK_PROCESS_CPUTIME_ID) - cpu;
        }
        stamp[i] = ns(CLOCK_MONOTONIC);
        wl_surface_commit(surface);
        while (!ready) if (wl_display_dispatch(display) < 0) return 1;
    }
    printf("MOTION %d %d %ld %ld %ld %lld\n", width, height, sysconf(_SC_CLK_TCK), guestTicks, rendererTicks, (long long)cpu);
    for (int i = WARMUP; i <= END; ++i) printf("S %d %lld\n", i, (long long)stamp[i]);
    fflush(stdout);
    usleep(weston ? 900000 : 300000);
    wl_display_disconnect(display);
    return 0;
}
