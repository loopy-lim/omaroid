#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <locale.h>
#include <poll.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <unistd.h>
#include <wchar.h>
#include <wayland-client.h>
#include "input-method.h"

static struct wl_seat *seat;
static struct zwp_input_method_manager_v2 *manager;
static uint32_t seat_id, serial, focus;
static bool active, pending, composing, selection;
static unsigned previous;
static int channel = -1;

static void global(void *data, struct wl_registry *registry, uint32_t id, const char *name, uint32_t version) {
    if (!seat && !strcmp(name, "wl_seat")) {
        seat = wl_registry_bind(registry, id, &wl_seat_interface, 1);
        seat_id = id;
    }
    if (!strcmp(name, "zwp_input_method_manager_v2"))
        manager = wl_registry_bind(registry, id, &zwp_input_method_manager_v2_interface, 1);
}

static void removed(void *data, struct wl_registry *registry, uint32_t id) {
    if (id == seat_id)
        exit(1);
}

static void activate(void *data, struct zwp_input_method_v2 *ime) {
    ++focus;
    active = composing = selection = false;
    pending = true;
    previous = 0;
}

static void deactivate(void *data, struct zwp_input_method_v2 *ime) {
    ++focus;
    active = pending = composing = selection = false;
    previous = 0;
    while (channel >= 0 && recv(channel, NULL, 0, MSG_TRUNC | MSG_DONTWAIT) >= 0) {}
}

static void surrounding(void *data, struct zwp_input_method_v2 *ime, const char *text, uint32_t cursor, uint32_t anchor) {
    previous = 0;
    selection = cursor != anchor;
    if (!cursor || selection || cursor > strlen(text))
        return;
    unsigned start = cursor - 1;
    while (start && (text[start] & 0xc0) == 0x80)
        --start;
    if (mbrlen(text + start, cursor - start, &(mbstate_t){0}) == cursor - start)
        previous = cursor - start;
}

static void cause(void *data, struct zwp_input_method_v2 *ime, uint32_t value) {}
static void content(void *data, struct zwp_input_method_v2 *ime, uint32_t hint, uint32_t purpose) {}

static void done(void *data, struct zwp_input_method_v2 *ime) {
    ++serial;
    active = pending;
}

static void unavailable(void *data, struct zwp_input_method_v2 *ime) {
    fputs("ime: input method unavailable\n", stderr);
    exit(1);
}

static int listener(void) {
    const char *dir = getenv("XDG_RUNTIME_DIR");
    struct sockaddr_un addr = {.sun_family = AF_UNIX};
    struct stat st;
    if (!dir || *dir != '/' || stat(dir, &st) || !S_ISDIR(st.st_mode) || (st.st_mode & 077) ||
        snprintf(addr.sun_path, sizeof(addr.sun_path), "%s/ao-ime", dir) >= (int)sizeof(addr.sun_path)) {
        errno = EINVAL;
        return -1;
    }
    umask(0077);
    int runtime = open(dir, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (runtime < 0)
        return -1;
    int lock = openat(runtime, "ao-ime.lock", O_CREAT | O_RDWR | O_CLOEXEC | O_NOFOLLOW, 0600);
    close(runtime);
    if (lock < 0 || flock(lock, LOCK_EX | LOCK_NB))
        return -1;
    if (lstat(addr.sun_path, &st) == 0) {
        if (!S_ISSOCK(st.st_mode)) {
            errno = EEXIST;
            return -1;
        }
        if (unlink(addr.sun_path))
            return -1;
    }
    int fd = socket(AF_UNIX, SOCK_DGRAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    if (fd < 0 || bind(fd, (struct sockaddr *)&addr, sizeof(addr)))
        return -1;
    return fd;
}

static bool valid(const char *text, size_t bytes) {
    mbstate_t state = {0};
    while (bytes) {
        wchar_t c;
        size_t n = mbrtowc(&c, text, bytes, &state);
        if (!n || n > bytes || c > 0x10ffff)
            return false;
        text += n;
        bytes -= n;
    }
    return true;
}

static void deliver(struct zwp_input_method_v2 *ime, char op, const char *text, unsigned bytes) {
    if (op == 'P' || op == 'C') {
        if (!valid(text, bytes))
            return;
        composing = op == 'P' && bytes;
        selection = false;
        if (op == 'P')
            zwp_input_method_v2_set_preedit_string(ime, text, bytes, bytes);
        else {
            zwp_input_method_v2_set_preedit_string(ime, "", 0, 0);
            zwp_input_method_v2_commit_string(ime, text);
            previous = 0;
        }
    } else if (!bytes && (op == 'R' || op == 'D')) {
        if (op == 'D' && selection) {
            zwp_input_method_v2_commit_string(ime, "");
            selection = false;
        } else if (op == 'D' && !composing) {
            if (!previous)
                return;
            zwp_input_method_v2_delete_surrounding_text(ime, previous, 0);
            previous = 0;
        } else {
            zwp_input_method_v2_set_preedit_string(ime, "", 0, 0);
            composing = false;
        }
    } else
        return;
    zwp_input_method_v2_commit(ime, serial);
}

int main(void) {
    unsetenv("WAYLAND_DEBUG");
    if (!setlocale(LC_CTYPE, "C.UTF-8"))
        return 1;
    struct wl_display *display = wl_display_connect(NULL);
    if (!display)
        return 1;
    struct wl_registry *registry = wl_display_get_registry(display);
    wl_registry_add_listener(registry, &(struct wl_registry_listener){global, removed}, NULL);
    if (wl_display_roundtrip(display) < 0 || !seat || !manager)
        return 1;
    struct zwp_input_method_v2 *ime = zwp_input_method_manager_v2_get_input_method(manager, seat);
    zwp_input_method_v2_add_listener(ime, &(struct zwp_input_method_v2_listener){
        activate, deactivate, surrounding, cause, content, done, unavailable}, NULL);
    if (wl_display_roundtrip(display) < 0)
        return 1;
    channel = listener();
    if (channel < 0) {
        perror("ime: ao-ime");
        return 1;
    }
    puts("READY ime");
    fflush(stdout);
    struct pollfd fds[] = {{wl_display_get_fd(display), POLLIN, 0}, {channel, POLLIN, 0}};
    for (;;) {
        fds[0].events = POLLIN;
        if (wl_display_flush(display) < 0) {
            if (errno != EAGAIN)
                return 1;
            fds[0].events |= POLLOUT;
        }
        if (poll(fds, 2, -1) < 0) {
            if (errno == EINTR)
                continue;
            return 1;
        }
        if ((fds[0].revents & (POLLERR | POLLHUP | POLLNVAL)) || (fds[1].revents & (POLLERR | POLLHUP | POLLNVAL)))
            return 1;
        if ((fds[0].revents & POLLIN) && wl_display_dispatch(display) < 0)
            return 1;
        if (!(fds[1].revents & POLLIN))
            continue;
        char packet[4002];
        ssize_t n = recv(channel, packet, sizeof(packet), 0);
        if (active && n > 0 && n < (ssize_t)sizeof(packet)) {
            uint32_t target = focus;
            if (wl_display_roundtrip(display) < 0)
                return 1;
            if (active && target == focus) {
                packet[n] = 0;
                deliver(ime, packet[0], packet + 1, n - 1);
            }
        }
        explicit_bzero(packet, sizeof(packet));
    }
}
