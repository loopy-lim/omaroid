#ifdef NDEBUG
#error This probe needs assertions enabled
#endif
#include <aquamarine/backend/Wayland.hpp>
#include <aquamarine/allocator/SHM.hpp>
#include <wayland-server.h>
namespace wire {
using ::wl_client;
using ::wl_resource;
#include "xdg-shell.h"
#include "linux-dmabuf.h"
#include "explicit-sync.h"
}
using wire::xdg_surface_send_configure;
using wire::xdg_toplevel_send_configure;
using wire::zwp_linux_dmabuf_v1_send_modifier;
#include <cassert>
#include <atomic>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <fcntl.h>
#include <sys/eventfd.h>
#include <sys/epoll.h>
#include <sys/ioctl.h>
#include <linux/sync_file.h>
#include <sys/socket.h>
#include <sys/syscall.h>
#include <string_view>
#include <thread>
#include <unistd.h>

using namespace Aquamarine;
using namespace Hyprutils::Memory;
using R = wl_resource;
using C = wl_client;

static R *shell, *toplevel, *frame, *attached;
static bool configured;
static int injectedBadFence = -1;
static std::atomic<int> attachments, presented;

extern "C" int ioctl(int fd, unsigned long request, ...) noexcept {
    va_list args;
    va_start(args, request);
    if (request == SYNC_IOC_FILE_INFO) {
        auto *info = va_arg(args, sync_file_info *);
        va_end(args);
        info->status = fd == injectedBadFence ? -EIO : 1;
        return 0;
    }
    void *arg = va_arg(args, void *);
    va_end(args);
    return syscall(SYS_ioctl, fd, request, arg);
}
static auto destroy = +[](C *, R *r) { wl_resource_destroy(r); };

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
    .damage_buffer = [](C *, R *, int32_t, int32_t, int32_t, int32_t) {},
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
static const struct wire::xdg_toplevel_interface toplevelImpl = {
    .destroy = destroy,
    .set_title = [](C *, R *, const char *) {},
    .set_app_id = [](C *, R *, const char *) {},
};
static const struct wire::xdg_surface_interface xdgSurfaceImpl = {
    .destroy = destroy,
    .get_toplevel =
        [](C *c, R *r, uint32_t id) {
            toplevel = wl_resource_create(c, &xdg_toplevel_interface, wl_resource_get_version(r), id);
            wl_resource_set_implementation(toplevel, &toplevelImpl, nullptr, nullptr);
        },
    .ack_configure = [](C *, R *, uint32_t) {},
};
static const struct wire::xdg_wm_base_interface xdgImpl = {
    .destroy = destroy,
    .get_xdg_surface =
        [](C *c, R *r, uint32_t id, R *) {
            shell = wl_resource_create(c, &xdg_surface_interface, wl_resource_get_version(r), id);
            wl_resource_set_implementation(shell, &xdgSurfaceImpl, nullptr, nullptr);
        },
};
static const struct wl_buffer_interface bufferImpl = {.destroy = destroy};
static const struct wire::zwp_linux_buffer_params_v1_interface paramsImpl = {
    .destroy = destroy,
    .add = [](C *, R *, int32_t fd, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t) { close(fd); },
    .create_immed =
        [](C *c, R *, uint32_t id, int32_t, int32_t, uint32_t, uint32_t) {
            wl_resource_set_implementation(wl_resource_create(c, &wl_buffer_interface, 1, id), &bufferImpl, nullptr,
                                           nullptr);
        },
};
static const struct wire::zwp_linux_dmabuf_v1_interface dmabufImpl = {
    .destroy = destroy,
    .create_params =
        [](C *c, R *r, uint32_t id) {
            wl_resource_set_implementation(
                wl_resource_create(c, &zwp_linux_buffer_params_v1_interface, wl_resource_get_version(r), id),
                &paramsImpl, nullptr, nullptr);
        },
};

static std::atomic<int> receivedFences;
static const struct wire::zwp_linux_surface_synchronization_v1_interface syncSurfaceImpl = {
    .destroy = destroy,
    .set_acquire_fence =
        [](C *, R *, int fd) {
            eventfd_t value;
            assert(eventfd_read(fd, &value) == 0 && value == 7);
            close(fd);
            assert(attachments == 1);
            ++receivedFences;
        },
};
static const struct wire::zwp_linux_explicit_synchronization_v1_interface syncImpl = {
    .destroy = destroy,
    .get_synchronization =
        [](C *c, R *r, uint32_t id, R *) {
            auto *surface =
                wl_resource_create(c, &zwp_linux_surface_synchronization_v1_interface, wl_resource_get_version(r), id);
            wl_resource_set_implementation(surface, &syncSurfaceImpl, nullptr, nullptr);
        },
};

int main(int argc, char **argv) {
    assert(argc == 2);
    const std::string_view mode(argv[1]);
    const bool errorScenario = mode == "error", explicitSync = mode == "explicit";
    assert(errorScenario || explicitSync || mode == "late");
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
    if (explicitSync)
        assert(wl_global_create(server, &zwp_linux_explicit_synchronization_v1_interface, 2, nullptr,
                                [](C *c, void *, uint32_t version, uint32_t id) {
                                    auto *r = wl_resource_create(c, &zwp_linux_explicit_synchronization_v1_interface,
                                                                 version, id);
                                    wl_resource_set_implementation(r, &syncImpl, nullptr, nullptr);
                                }));
    std::jthread dispatch([&](std::stop_token stop) {
        while (!stop.stop_requested()) {
            wl_event_loop_dispatch(wl_display_get_event_loop(server), 10);
            wl_display_flush_clients(server);
        }
    });
    setenv("WAYLAND_SOCKET", std::to_string(socks[1]).c_str(), 1);
    auto core = CBackend::create({SBackendImplementationOptions{}}, SBackendOptions{});
    core->primaryAllocator = CSHMAllocator::create(core);
    core->ready = true;
    auto backend = dynamicPointerCast<CWaylandBackend>(core->getImplementations().at(0));
    assert(backend && backend->start());
    auto out = backend->outputs.at(0);
    auto *display = backend->waylandState.display;
    assert(wl_display_roundtrip(display) >= 0 && out->waylandState.configured);
    assert(bool(out->waylandState.surfaceSync) == explicitSync);
    assert(out->swapchain->reconfigure({.length = 3, .size = {32, 32}, .format = DRM_FORMAT_XRGB8888}));
    auto buffer = out->swapchain->next(nullptr);
    auto shm = buffer->shm();
    assert(buffer->setPresentationDMABUF({.success = true,
                                          .size = {32, 32},
                                          .format = DRM_FORMAT_XRGB8888,
                                          .modifier = DRM_FORMAT_MOD_LINEAR,
                                          .strides = {128},
                                          .fds = {shm.fd}}));
    out->state->setBuffer(buffer);
    out->state->setMode(out->modes.front());
    out->state->setFormat(DRM_FORMAT_XRGB8888);
    assert(!buffer->canHandoffPresentationFence());
    if (explicitSync) {
        assert(out->commit() && wl_display_roundtrip(display) >= 0);
        assert(buffer->canHandoffPresentationFence() && !buffer->locked());
        assert(attachments == 1 && presented == 1 && receivedFences == 0);
        assert(buffer->setPresentationAcquireFence(eventfd(7, EFD_CLOEXEC)));
        assert(out->commit() && wl_display_roundtrip(display) >= 0);
        assert(attachments == 2 && presented == 2 && receivedFences == 1 && !buffer->locked());
        assert(buffer->takePresentationAcquireFence() == -1);
        buffer->clearPresentationDMABUF();
        assert(!buffer->canHandoffPresentationFence());
        puts("explicit: commits=2 fences=1 reset=ok");
    } else {
        int ready = eventfd(1, EFD_CLOEXEC);
        int late = eventfd(errorScenario ? 1 : 0, EFD_CLOEXEC);
        int sender = dup(late);
        assert(ready >= 0 && late >= 0 && sender >= 0);
        if (errorScenario)
            injectedBadFence = late;

        assert(buffer->setPresentationAcquireFence(ready));
        assert(out->commit());
        assert(buffer->presentationDMABUFActive() && !buffer->canHandoffPresentationFence());
        assert(out->pendingPageFlip());
        int frames = 0;
        bool result = true;
        auto listener = out->events.frame.listen([&] {
            ++frames;
            if (frames == 1) {
                assert(buffer->setPresentationAcquireFence(late));
                result = out->commit();
            } else if (frames == 2) {
                if (errorScenario) {
                    auto fresh = out->swapchain->next(nullptr);
                    assert(fresh != buffer);
                    auto mem = fresh->shm();
                    assert(fresh->setPresentationDMABUF({.success = true,
                                                         .size = {32, 32},
                                                         .format = DRM_FORMAT_XRGB8888,
                                                         .modifier = DRM_FORMAT_MOD_LINEAR,
                                                         .strides = {128},
                                                         .fds = {mem.fd}}));
                    assert(fresh->setPresentationAcquireFence(eventfd(1, EFD_CLOEXEC)));
                    out->state->setBuffer(fresh);
                }
                result = out->commit();
            }
        });
        assert(wl_display_roundtrip(display) >= 0);
        assert(frames == 1 && !result);
        assert(!out->pendingPageFlip() && !out->pendingIdleFrame() && !buffer->locked());
        assert(core->idle.pending.empty());
        assert(attachments == 1 && presented == 1);
        int ep = epoll_create1(EPOLL_CLOEXEC);
        assert(ep >= 0);
        epoll_event event{.events = EPOLLIN | EPOLLONESHOT, .data = {.fd = late}};
        assert(epoll_ctl(ep, EPOLL_CTL_ADD, late, &event) == 0);
        if (!errorScenario) {
            assert(epoll_wait(ep, &event, 1, 0) == 0);
            assert(eventfd_write(sender, 1) == 0);
        }
        close(sender);
        assert(epoll_wait(ep, &event, 1, 500) == 1 && event.data.fd == late);
        assert(epoll_ctl(ep, EPOLL_CTL_DEL, late, nullptr) == 0);
        for (int i = 0; i < 3; ++i)
            assert(wl_display_roundtrip(display) >= 0);
        assert(frames == 1 && attachments == 1 && presented == 1 && core->idle.pending.empty());
        sync_file_info info{};
        assert(ioctl(late, SYNC_IOC_FILE_INFO, &info) == 0);
        assert(info.status == (errorScenario ? -EIO : 1));
        if (info.status < 0) {
            buffer->clearPresentationAcquireFence();
            injectedBadFence = -1;
        }
        out->scheduleFrame(IOutput::AQ_SCHEDULE_NEEDS_FRAME);
        assert(out->pendingIdleFrame() && core->idle.pending.size() == 1);
        event = {.events = EPOLLIN | EPOLLONESHOT, .data = {.fd = core->idle.fd}};
        assert(epoll_ctl(ep, EPOLL_CTL_ADD, core->idle.fd, &event) == 0);
        assert(epoll_wait(ep, &event, 1, 500) == 1 && event.data.fd == core->idle.fd);
        core->dispatchIdle();
        assert(result && frames == 2);
        assert(wl_display_roundtrip(display) >= 0);
        printf("%s: commits=%d frame-events=%d attach=%d pending=%zu\n", errorScenario ? "redraw" : "late",
               presented.load(), frames, attachments.load(), core->idle.pending.size());
        assert(frames == 3 && presented == 2 && attachments == 2 && core->idle.pending.empty());
        assert(epoll_wait(ep, &event, 1, 0) == 0);
        close(ep);
        listener.reset();
    }
    out.reset();
    backend.reset();
    core.reset();
    dispatch.request_stop();
    dispatch.join();
    wl_display_destroy_clients(server);
    wl_display_destroy(server);
}
