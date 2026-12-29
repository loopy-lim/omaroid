#define _GNU_SOURCE
#include <signal.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>
#include <wayland-client.h>
#include "text-input.h"
#include "xdg-shell.h"

static struct wl_compositor *compositor;
static struct wl_shm *shm;
static struct wl_seat *seat;
static struct xdg_wm_base *shell;
static struct zwp_text_input_manager_v3 *manager;
static struct wl_surface *surface;
static int width = 320, height = 240;
static bool focused, ready, pending_preedit, pending_commit, saw_preedit, passed;

static void fail(const char *reason) {
    fprintf(stderr, "FAIL ime-check: %s\n", reason);
    exit(1);
}

static void timeout(int sig) {
    static const char msg[] = "FAIL ime-check: timeout\n";
    write(STDERR_FILENO, msg, sizeof(msg) - 1);
    _exit(124);
}

static void global(void *data, struct wl_registry *registry, uint32_t id, const char *name, uint32_t version) {
    if (!strcmp(name, "wl_compositor") && version >= 4)
        compositor = wl_registry_bind(registry, id, &wl_compositor_interface, 4);
    if (!strcmp(name, "wl_shm"))
        shm = wl_registry_bind(registry, id, &wl_shm_interface, 1);
    if (!seat && !strcmp(name, "wl_seat"))
        seat = wl_registry_bind(registry, id, &wl_seat_interface, 1);
    if (!strcmp(name, "xdg_wm_base"))
        shell = wl_registry_bind(registry, id, &xdg_wm_base_interface, 1);
    if (!strcmp(name, "zwp_text_input_manager_v3"))
        manager = wl_registry_bind(registry, id, &zwp_text_input_manager_v3_interface, 1);
}

static void removed(void *data, struct wl_registry *registry, uint32_t id) {}
static void ping(void *data, struct xdg_wm_base *base, uint32_t serial) { xdg_wm_base_pong(base, serial); }
static void close_window(void *data, struct xdg_toplevel *window) { fail("closed"); }

static void size(void *data, struct xdg_toplevel *window, int32_t w, int32_t h, struct wl_array *states) {
    if (w > 0 && h > 0) {
        width = w;
        height = h;
    }
}

static void release(void *data, struct wl_buffer *buffer) {
    wl_buffer_destroy(buffer);
}

static void paint(void) {
    static const struct wl_buffer_listener listener = {release};
    if (width > 4096 || height > 4096)
        fail("surface too large");
    int bytes = width * height * 4;
    int fd = memfd_create("ime-check", MFD_CLOEXEC);
    if (fd < 0 || ftruncate(fd, bytes))
        fail("memfd");
    uint32_t *pixels = mmap(NULL, bytes, PROT_WRITE, MAP_SHARED, fd, 0);
    if (pixels == MAP_FAILED)
        fail("mmap");
    for (int i = 0; i < width * height; ++i)
        pixels[i] = ready ? 0xff00aa77 : 0xff3344cc;
    munmap(pixels, bytes);
    struct wl_shm_pool *pool = wl_shm_create_pool(shm, fd, bytes);
    close(fd);
    struct wl_buffer *buffer = wl_shm_pool_create_buffer(pool, 0, width, height, width * 4, WL_SHM_FORMAT_XRGB8888);
    wl_shm_pool_destroy(pool);
    wl_buffer_add_listener(buffer, &listener, NULL);
    wl_surface_attach(surface, buffer, 0, 0);
    wl_surface_damage_buffer(surface, 0, 0, width, height);
    wl_surface_commit(surface);
}

static void configure(void *data, struct xdg_surface *xdg, uint32_t serial) {
    xdg_surface_ack_configure(xdg, serial);
    paint();
}

static void enter(void *data, struct zwp_text_input_v3 *input, struct wl_surface *target) {
    if (target != surface || focused)
        fail("unexpected focus");
    focused = true;
    zwp_text_input_v3_enable(input);
    zwp_text_input_v3_set_surrounding_text(input, "", 0, 0);
    zwp_text_input_v3_set_content_type(input, 0, ZWP_TEXT_INPUT_V3_CONTENT_PURPOSE_NORMAL);
    zwp_text_input_v3_set_cursor_rectangle(input, 10, 10, 1, 20);
    zwp_text_input_v3_commit(input);
}

static void leave(void *data, struct zwp_text_input_v3 *input, struct wl_surface *target) {
    if (!passed)
        fail("lost focus");
}

static void preedit(void *data, struct zwp_text_input_v3 *input, const char *text, int32_t begin, int32_t end) {
    if (!text || !*text)
        return;
    if (!ready || saw_preedit || pending_preedit || strcmp(text, "하") || begin != 3 || end != 3)
        fail("unexpected preedit");
    pending_preedit = true;
}

static void commit(void *data, struct zwp_text_input_v3 *input, const char *text) {
    if (!ready || !saw_preedit || pending_commit || !text || strcmp(text, "한글"))
        fail("unexpected commit");
    pending_commit = true;
}

static void deleted(void *data, struct zwp_text_input_v3 *input, uint32_t before, uint32_t after) {
    fail("unexpected deletion");
}

static void done(void *data, struct zwp_text_input_v3 *input, uint32_t serial) {
    if (!focused || serial != 1)
        fail("unexpected serial");
    if (pending_preedit) {
        pending_preedit = false;
        saw_preedit = true;
    }
    if (pending_commit)
        passed = true;
}

int main(void) {
    unsetenv("WAYLAND_DEBUG");
    signal(SIGALRM, timeout);
    alarm(30);
    struct wl_display *display = wl_display_connect(NULL);
    if (!display)
        fail("display");
    struct wl_registry *registry = wl_display_get_registry(display);
    wl_registry_add_listener(registry, &(struct wl_registry_listener){global, removed}, NULL);
    if (wl_display_roundtrip(display) < 0 || !compositor || !shm || !seat || !shell || !manager)
        fail("required globals missing");
    xdg_wm_base_add_listener(shell, &(struct xdg_wm_base_listener){ping}, NULL);
    surface = wl_compositor_create_surface(compositor);
    struct xdg_surface *xdg = xdg_wm_base_get_xdg_surface(shell, surface);
    xdg_surface_add_listener(xdg, &(struct xdg_surface_listener){configure}, NULL);
    struct xdg_toplevel *window = xdg_surface_get_toplevel(xdg);
    xdg_toplevel_add_listener(window, &(struct xdg_toplevel_listener){.configure = size, .close = close_window}, NULL);
    xdg_toplevel_set_app_id(window, "org.omaroid.imecheck");
    xdg_toplevel_set_title(window, "IME check");
    struct zwp_text_input_v3 *input = zwp_text_input_manager_v3_get_text_input(manager, seat);
    zwp_text_input_v3_add_listener(input, &(struct zwp_text_input_v3_listener){
        .enter = enter, .leave = leave, .preedit_string = preedit, .commit_string = commit,
        .delete_surrounding_text = deleted, .done = done}, NULL);
    wl_surface_commit(surface);
    while (!focused)
        if (wl_display_dispatch(display) < 0)
            fail("waiting for focus");
    if (wl_display_roundtrip(display) < 0)
        fail("enable sync");
    ready = true;
    paint();
    if (wl_display_flush(display) < 0)
        fail("flush");
    puts("READY ime-check");
    fflush(stdout);
    while (!passed)
        if (wl_display_dispatch(display) < 0)
            fail("waiting for input");
    puts("PASS ime-check preedit=1 commit=1");
    wl_display_disconnect(display);
    return 0;
}
