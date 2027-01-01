#include "../../native/omarchy/y900/wayland_fixture.hpp"
#include <aquamarine/backend/Wayland.hpp>
#include <aquamarine/allocator/SHM.hpp>
namespace wire {
using ::wl_client;
using ::wl_resource;
#include "explicit-sync.h"
}
#include <cstdarg>
#include <fcntl.h>
#include <sys/eventfd.h>
#include <sys/epoll.h>
#include <sys/ioctl.h>
#include <linux/sync_file.h>
#include <sys/syscall.h>
#include <string_view>
#include <thread>
#include <unistd.h>

using namespace Aquamarine;
using namespace Hyprutils::Memory;

static int injectedBadFence = -1;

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
    auto *server = createServer();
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
