#define _GNU_SOURCE
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>
#include <wayland-client.h>
#include "xdg-shell.h"

static struct wl_compositor *compositor;
static struct wl_shm *shm;
static struct xdg_wm_base *shell;
static int configured, callbacks, width = 320, height = 240;

static void global(void *data, struct wl_registry *registry, uint32_t id, const char *name, uint32_t version) {
    if (!strcmp(name, "wl_compositor") && version >= 4)
        compositor = wl_registry_bind(registry, id, &wl_compositor_interface, 4);
    if (!strcmp(name, "wl_shm"))
        shm = wl_registry_bind(registry, id, &wl_shm_interface, 1);
    if (!strcmp(name, "xdg_wm_base"))
        shell = wl_registry_bind(registry, id, &xdg_wm_base_interface, 1);
}

static void removed(void *data, struct wl_registry *registry, uint32_t id) {}
static void ping(void *data, struct xdg_wm_base *base, uint32_t serial) { xdg_wm_base_pong(base, serial); }
static void close_window(void *data, struct xdg_toplevel *window) { exit(2); }

static void size(void *data, struct xdg_toplevel *window, int32_t w, int32_t h, struct wl_array *states) {
    if (w > 0 && h > 0) {
        width = w;
        height = h;
    }
}

static void configure(void *data, struct xdg_surface *surface, uint32_t serial) {
    xdg_surface_ack_configure(surface, serial);
    configured = 1;
}

static void done(void *data, struct wl_callback *callback, uint32_t time) {
    wl_callback_destroy(callback);
    ++callbacks;
}

static void paint(struct wl_surface *surface, uint32_t color) {
    if (width > 4096 || height > 4096)
        exit(1);
    const int bytes = width * height * 4;
    int fd = memfd_create("last-frame", MFD_CLOEXEC);
    if (fd < 0 || ftruncate(fd, bytes))
        exit(1);
    uint32_t *pixels = mmap(NULL, bytes, PROT_WRITE | PROT_READ, MAP_SHARED, fd, 0);
    if (pixels == MAP_FAILED)
        exit(1);
    const int split = getenv("OMAROID_PROBE_PARTIAL") ? height / 2 : height;
    for (int i = 0; i < width * height; ++i)
        pixels[i] = i < width * split ? color : 0xff3344cc;
    munmap(pixels, bytes);
    struct wl_shm_pool *pool = wl_shm_create_pool(shm, fd, bytes);
    close(fd);
    struct wl_buffer *buffer = wl_shm_pool_create_buffer(pool, 0, width, height, width * 4, WL_SHM_FORMAT_XRGB8888);
    wl_shm_pool_destroy(pool);
    wl_surface_attach(surface, buffer, 0, 0);
    wl_surface_damage_buffer(surface, 0, 0, width, color == 0xffed7733 ? split : height);
}

int main(void) {
    alarm(20);
    struct wl_display *display = wl_display_connect(NULL);
    if (!display)
        return 1;
    struct wl_registry *registry = wl_display_get_registry(display);
    wl_registry_add_listener(registry, &(struct wl_registry_listener){global, removed}, NULL);
    if (wl_display_roundtrip(display) < 0 || !compositor || !shm || !shell)
        return 1;
#ifdef OMAROID_MOTION
    if (getenv("SURFACE_INPUT")) {
        extern int wait_input(struct wl_display *, unsigned);
        if (!wait_input(display, 0)) return 4;
    }
#endif
    xdg_wm_base_add_listener(shell, &(struct xdg_wm_base_listener){ping}, NULL);
    struct wl_surface *surface = wl_compositor_create_surface(compositor);
    struct xdg_surface *xdg = xdg_wm_base_get_xdg_surface(shell, surface);
    xdg_surface_add_listener(xdg, &(struct xdg_surface_listener){configure}, NULL);
    struct xdg_toplevel *window = xdg_surface_get_toplevel(xdg);
    xdg_toplevel_add_listener(window, &(struct xdg_toplevel_listener){.configure = size, .close = close_window}, NULL);
    xdg_toplevel_set_app_id(window, "org.omaroid.callbackcheck");
    wl_surface_commit(surface);
    while (!configured)
        if (wl_display_dispatch(display) < 0)
            return 1;

    const struct wl_callback_listener listener = {done};
    int w = width, h = height;
    for (int i = 0; i < 123; ++i) {
        if (i == 2) {
#ifdef OMAROID_MOTION
            if (getenv("SURFACE_COMPOSITOR")) {
                extern int motion(struct wl_display *, struct wl_surface *, struct wl_shm *, int, int);
                return motion(display, surface, shm, width, height);
            }
#endif
            puts("mapped: expect green");
            fflush(stdout);
            sleep(3);
        }
        if (i <= 1) {
            w = width;
            h = height;
            paint(surface, 0xff00aa77);
        } else if (i == 122)
            paint(surface, 0xffed7733);
        wl_callback_add_listener(wl_surface_frame(surface), &listener, NULL);
        wl_surface_commit(surface);
        while (callbacks <= i)
            if (wl_display_dispatch(display) < 0)
                return 1;
        if (i >= 1 && (width != w || height != h)) {
#ifdef OMAROID_MOTION
            if (getenv("SURFACE_RESIZE") && i < 122) {
                w = width;
                h = height;
                paint(surface, 0xff00aa77);
                wl_surface_commit(surface);
                continue;
            }
#endif
            fprintf(stderr, "resized during probe: %dx%d -> %dx%d\n", w, h, width, height);
            return 3;
        }
    }
    printf("frame.done=%d callback-only=120 size=%dx%d: expect orange\n", callbacks, width, height);
    fflush(stdout);
    sleep(2);
    wl_display_disconnect(display);
    return 0;
}
