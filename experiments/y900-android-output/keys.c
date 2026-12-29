#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <wayland-client.h>
#include <stdlib.h>
#include "relative.h"
#include "constraints.h"

static struct wl_seat *seat;
static struct wl_keyboard *keyboard;
static unsigned pressed, released, moves;
static struct zwp_relative_pointer_manager_v1 *relative;
static struct wl_pointer *pointer;
static struct zwp_pointer_constraints_v1 *constraints;
static int captured;
static void locked(void *d, struct zwp_locked_pointer_v1 *p) { captured = 1; }
static void unlocked(void *d, struct zwp_locked_pointer_v1 *p) { captured = 0; }

int capture_pointer(struct wl_surface *surface) {
    static const struct zwp_locked_pointer_v1_listener events = {locked, unlocked};
    if (!pointer || !constraints) return 0;
    struct zwp_locked_pointer_v1 *lock = zwp_pointer_constraints_v1_lock_pointer(
        constraints, surface, pointer, NULL, ZWP_POINTER_CONSTRAINTS_V1_LIFETIME_PERSISTENT);
    return lock && !zwp_locked_pointer_v1_add_listener(lock, &events, NULL);
}
static void moved(void *data, struct zwp_relative_pointer_v1 *p, uint32_t hi, uint32_t lo, wl_fixed_t dx, wl_fixed_t dy, wl_fixed_t raw_x, wl_fixed_t raw_y) {
    if (raw_y == 0 && raw_x == (moves % 2 ? -2048 : 2048)) moves++;
}
static const struct zwp_relative_pointer_v1_listener movement = {moved};

static void keymap(void *d, struct wl_keyboard *k, uint32_t fmt, int fd, uint32_t size) { close(fd); }
static void enter(void *d, struct wl_keyboard *k, uint32_t serial, struct wl_surface *s, struct wl_array *keys) {}
static void leave(void *d, struct wl_keyboard *k, uint32_t serial, struct wl_surface *s) {}
static void modifiers(void *d, struct wl_keyboard *k, uint32_t serial, uint32_t down, uint32_t latched, uint32_t locked, uint32_t group) {}
static void key(void *d, struct wl_keyboard *k, uint32_t serial, uint32_t time, uint32_t code, uint32_t state) {
    if (code != (getenv("SURFACE_PAD") ? 105 + released % 2 : 30)) return;
    if (state == WL_KEYBOARD_KEY_STATE_PRESSED) pressed++;
    else released++;
}
static const struct wl_keyboard_listener listener = {keymap, enter, leave, key, modifiers};

static void capabilities(void *d, struct wl_seat *s, uint32_t caps) {
    if (getenv("SURFACE_MOUSE") && !pointer && (caps & WL_SEAT_CAPABILITY_POINTER)) pointer = wl_seat_get_pointer(s);
    if (keyboard || !(caps & WL_SEAT_CAPABILITY_KEYBOARD)) return;
    keyboard = wl_seat_get_keyboard(s);
    wl_keyboard_add_listener(keyboard, &listener, NULL);
}
static const struct wl_seat_listener devices = {capabilities};
static void global(void *d, struct wl_registry *r, uint32_t id, const char *name, uint32_t version) {
    if (!strcmp(name, "zwp_pointer_constraints_v1"))
        constraints = wl_registry_bind(r, id, &zwp_pointer_constraints_v1_interface, 1);
    if (!strcmp(name, "zwp_relative_pointer_manager_v1"))
        relative = wl_registry_bind(r, id, &zwp_relative_pointer_manager_v1_interface, 1);
    if (seat || strcmp(name, "wl_seat")) return;
    seat = wl_registry_bind(r, id, &wl_seat_interface, 1);
    wl_seat_add_listener(seat, &devices, NULL);
}
static void removed(void *d, struct wl_registry *r, uint32_t id) {}

int wait_input(struct wl_display *display, unsigned frame) {
    if (!frame) {
        static const struct wl_registry_listener globals = {global, removed};
        wl_registry_add_listener(wl_display_get_registry(display), &globals, NULL);
        for (int n = 0; n < 3; n++) if (wl_display_roundtrip(display) < 0) return 0;
        if (getenv("SURFACE_MOUSE")) {
            if (!pointer || !relative) return 0;
            struct zwp_relative_pointer_v1 *p = zwp_relative_pointer_manager_v1_get_relative_pointer(relative, pointer);
            return zwp_relative_pointer_v1_add_listener(p, &movement, NULL) == 0;
        }
        return keyboard != NULL;
    }
    if (pointer) {
        while (moves < frame) if (wl_display_dispatch(display) < 0) return 0;
        return moves == frame && (!getenv("SURFACE_LOCK") || captured);
    }
    while (released < frame) if (wl_display_dispatch(display) < 0) return 0;
    return pressed == frame && released == frame;
}
