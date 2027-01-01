#include "wayland_fixture.hpp"
#include "DamageRing.hpp"
#include <aquamarine/backend/Wayland.hpp>
#include <aquamarine/allocator/SHM.hpp>
#include <cstdio>
#include <string_view>
#include <sys/eventfd.h>
#include <thread>
#include <unistd.h>

using namespace Aquamarine;
using namespace Hyprutils::Memory;

struct OutputOwner {
    CSharedPointer<CWaylandOutput> m_output;
    uint32_t m_drmFormat = DRM_FORMAT_XRGB8888;
};

struct CMonitorState {
    OutputOwner *m_owner;
    void ensureBufferPresent();
};

#include "ensure-buffer.inc"

int main(int argc, char **argv) {
    assert(argc == 2);
    const std::string_view mode(argv[1]);
    const bool idle = mode == "idle";
    assert(idle || mode == "damage");
    auto *server = createServer();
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
    OutputOwner owner{backend->outputs.at(0)};
    CMonitorState monitor{&owner};
    auto &out = owner.m_output;
    auto *display = backend->waylandState.display;
    assert(wl_display_roundtrip(display) >= 0 && out->waylandState.configured);
    const Vector2D size{32, 32};
    assert(out->modes.front()->pixelSize == size);
    assert(out->swapchain->reconfigure({.length = 3, .size = size, .format = owner.m_drmFormat}));
    out->state->setEnabled(true);
    out->state->setMode(out->modes.front());
    out->state->setFormat(owner.m_drmFormat);
    Monitor::CDamageRing ring;
    ring.setSize(size);
    int callbacks = 0;
    auto listener = out->events.frame.listen([&] { ++callbacks; });
    auto submit = [&](bool attach, int width, bool known = true, bool gpu = true) {
        int age = -1;
        auto buffer = out->swapchain->next(&age);
        assert(buffer && !buffer->locked());
        if (!gpu)
            buffer->clearPresentationDMABUF();
        else if (!buffer->presentationDMABUF().success) {
            auto shm = buffer->shm();
            assert(buffer->setPresentationDMABUF({.success = true, .size = size, .format = shm.format,
                                                  .modifier = DRM_FORMAT_MOD_LINEAR, .strides = {128}, .fds = {shm.fd}}));
        }
        const auto damage = ring.getBufferDamage(age);
        ring.rotate();
        out->state->setBuffer(buffer);
        if (known)
            out->state->addDamage(damage);
        monitor.ensureBufferPresent();
        assert(out->state->state().buffer == buffer);
        const int before = attachments, rects = damageRequests, frames = callbacks;
        assert(out->commit() && out->pendingPageFlip());
        assert(buffer->locked() == attach && buffer->lockedByBackend == attach);
        assert(wl_display_roundtrip(display) >= 0);
        assert(callbacks == frames + 1 && !out->pendingPageFlip());
        assert(!buffer->locked() && !buffer->lockedByBackend);
        assert(attachments == before + attach && presented == attachments);
        assert(damageRequests == rects + (width > 0));
        if (width)
            assert(lastWidth == width && lastHeight == (width == 32 ? 32 : 3));
        assert(buffer->presentationDMABUFActive() == gpu);
    };
    for (int i = 0; i < 3; ++i)
        submit(true, 32);
    const int fence = eventfd(1, EFD_CLOEXEC);
    assert(fence >= 0);
    for (int i = 0; i < 120; ++i) {
        if (i % 2)
            out->state->setExplicitInFence(fence);
        else
            out->state->resetExplicitFences();
        submit(!idle, 0);
    }
    out->state->resetExplicitFences();
    assert(close(fence) == 0);
    out->state->enableExplicitOutFenceForNextCommit();
    submit(true, 0);
    assert(ring.damage(CBox{2, 4, 5, 3}));
    for (int i = 0; i < 3; ++i)
        submit(true, 5);
    submit(!idle, 0);
    submit(true, 32, false);
    out->state->setEnabled(true);
    submit(true, 32);
    submit(true, 32, true, false);
    submit(true, 32, false);
    auto held = out->state->state().buffer;
    held->lock();
    submit(!idle, 0);
    submit(true, 32);
    for (int i = 0; i < 6; ++i)
        submit(!idle, 0);
    held->unlock();
    assert(ring.damage(CBox{2, 4, 5, 3}));
    submit(true, 32);
    assert(out->state->state().buffer == held);
    held.reset();
    printf("%s: callbacks=%d attachments=%d damage=%d\n", argv[1], callbacks, attachments.load(), damageRequests.load());
    listener.reset();
    out.reset();
    backend.reset();
    core.reset();
    dispatch.request_stop();
    dispatch.join();
    wl_display_destroy_clients(server);
    wl_display_destroy(server);
}
