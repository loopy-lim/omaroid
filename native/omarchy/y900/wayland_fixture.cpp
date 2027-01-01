#include "wayland_fixture.hpp"
#include "xdg-shell.h"
#include "linux-dmabuf.h"
#include <drm_fourcc.h>
#include <cstdlib>
#include <string>
#include <sys/socket.h>
#include <unistd.h>

static R *shell, *toplevel, *frame, *attached;
static bool configured;
std::atomic<int> attachments, presented, damageRequests, lastWidth, lastHeight;

static const struct wl_region_interface regionImpl = {.destroy = destroy,
                                                      .add = [](C *, R *, int32_t, int32_t, int32_t, int32_t) {}};
static const struct wl_surface_interface surfaceImpl = {
    .destroy = destroy,
    .attach =
        [](C *, R *, R *buffer, int32_t, int32_t) {
            attached = buffer;
            if (buffer)
                ++attachments;
        },
    .frame = [](C *c, R *, uint32_t id) { frame = wl_resource_create(c, &wl_callback_interface, 1, id); },
    .set_input_region = [](C *, R *, R *) {},
    .commit =
        [](C *, R *r) {
            if (!configured) {
                wl_array states;
                wl_array_init(&states);
                xdg_toplevel_send_configure(toplevel, 32, 32, &states);
                wl_array_release(&states);
                xdg_surface_send_configure(shell,
                                           wl_display_next_serial(wl_client_get_display(wl_resource_get_client(r))));
                configured = true;
            }
            if (attached) {
                ++presented;
                wl_buffer_send_release(attached);
                attached = nullptr;
            }
            if (frame) {
                wl_callback_send_done(frame, 1);
                wl_resource_destroy(frame);
                frame = nullptr;
            }
        },
    .damage_buffer = [](C *, R *, int32_t, int32_t, int32_t width, int32_t height) {
        ++damageRequests;
        lastWidth = width;
        lastHeight = height;
    },
};
static const struct wl_compositor_interface compositorImpl = {
    .create_surface =
        [](C *c, R *r, uint32_t id) {
            wl_resource_set_implementation(wl_resource_create(c, &wl_surface_interface, wl_resource_get_version(r), id),
                                           &surfaceImpl, nullptr, nullptr);
        },
    .create_region =
        [](C *c, R *, uint32_t id) {
            wl_resource_set_implementation(wl_resource_create(c, &wl_region_interface, 1, id), &regionImpl, nullptr,
                                           nullptr);
        },
};
static const struct xdg_toplevel_interface toplevelImpl = {
    .destroy = destroy,
    .set_title = [](C *, R *, const char *) {},
    .set_app_id = [](C *, R *, const char *) {},
};
static const struct xdg_surface_interface xdgSurfaceImpl = {
    .destroy = destroy,
    .get_toplevel =
        [](C *c, R *r, uint32_t id) {
            toplevel = wl_resource_create(c, &xdg_toplevel_interface, wl_resource_get_version(r), id);
            wl_resource_set_implementation(toplevel, &toplevelImpl, nullptr, nullptr);
        },
    .ack_configure = [](C *, R *, uint32_t) {},
};
static const struct xdg_wm_base_interface xdgImpl = {
    .destroy = destroy,
    .get_xdg_surface =
        [](C *c, R *r, uint32_t id, R *) {
            shell = wl_resource_create(c, &xdg_surface_interface, wl_resource_get_version(r), id);
            wl_resource_set_implementation(shell, &xdgSurfaceImpl, nullptr, nullptr);
        },
};
static const struct wl_buffer_interface bufferImpl = {.destroy = destroy};
static const struct zwp_linux_buffer_params_v1_interface paramsImpl = {
    .destroy = destroy,
    .add = [](C *, R *, int32_t fd, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t) { close(fd); },
    .create_immed =
        [](C *c, R *, uint32_t id, int32_t, int32_t, uint32_t, uint32_t) {
            wl_resource_set_implementation(wl_resource_create(c, &wl_buffer_interface, 1, id), &bufferImpl, nullptr,
                                           nullptr);
        },
};
static const struct zwp_linux_dmabuf_v1_interface dmabufImpl = {
    .destroy = destroy,
    .create_params =
        [](C *c, R *r, uint32_t id) {
            wl_resource_set_implementation(
                wl_resource_create(c, &zwp_linux_buffer_params_v1_interface, wl_resource_get_version(r), id),
                &paramsImpl, nullptr, nullptr);
        },
};

wl_display *createServer() {
    int socks[2];
    assert(socketpair(AF_UNIX, SOCK_STREAM, 0, socks) == 0);
    auto *server = wl_display_create();
    assert(wl_client_create(server, socks[0]));
    assert(
        wl_global_create(server, &wl_compositor_interface, 6, nullptr, [](C *c, void *, uint32_t version, uint32_t id) {
            wl_resource_set_implementation(wl_resource_create(c, &wl_compositor_interface, version, id),
                                           &compositorImpl, nullptr, nullptr);
        }));
    assert(
        wl_global_create(server, &xdg_wm_base_interface, 1, nullptr, [](C *c, void *, uint32_t version, uint32_t id) {
            wl_resource_set_implementation(wl_resource_create(c, &xdg_wm_base_interface, version, id), &xdgImpl,
                                           nullptr, nullptr);
        }));
    assert(wl_global_create(server, &wl_seat_interface, 1, nullptr, [](C *c, void *, uint32_t version, uint32_t id) {
        auto *r = wl_resource_create(c, &wl_seat_interface, version, id);
        wl_seat_send_capabilities(r, 0);
    }));
    assert(wl_display_init_shm(server) == 0);
    assert(wl_global_create(server, &zwp_linux_dmabuf_v1_interface, 3, nullptr,
                            [](C *c, void *, uint32_t version, uint32_t id) {
                                auto *r = wl_resource_create(c, &zwp_linux_dmabuf_v1_interface, version, id);
                                wl_resource_set_implementation(r, &dmabufImpl, nullptr, nullptr);
                                zwp_linux_dmabuf_v1_send_modifier(r, DRM_FORMAT_XRGB8888, 0, 0);
                            }));
    setenv("WAYLAND_SOCKET", std::to_string(socks[1]).c_str(), 1);
    return server;
}
