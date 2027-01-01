#include "wire.hpp"
#include <aquamarine/backend/Backend.hpp>
#include <aquamarine/allocator/Swapchain.hpp>
#include <aquamarine/input/Input.hpp>
#include <aquamarine/output/Output.hpp>
#include <cassert>
#include <csignal>
#include <poll.h>
#include <sys/mman.h>

using namespace Aquamarine;
using namespace Hyprutils::Memory;
using namespace bridge;

static volatile std::sig_atomic_t terminated = 0;

static auto start(int fd) {
    setenv("AQ_ANDROID_FD", std::to_string(fd).c_str(), 1);
    SBackendImplementationOptions request;
    auto backend = CBackend::create({request}, SBackendOptions{});
    assert(backend->getImplementations().size() == 1);
    assert(backend->getImplementations()[0]->type() == AQ_BACKEND_ANDROID);
    return backend;
}

int main() {
    alarm(10);
    unsetenv("AQ_ANDROID_EXIT_ON_DISCONNECT");
    int link[2], keys[2];
    assert(socketpair(AF_UNIX, SOCK_SEQPACKET, 0, link) == 0);
    assert(socketpair(AF_UNIX, SOCK_SEQPACKET, 0, keys) == 0);
    Hello h{version, 48, 24, 256, 120000};
    Rights fds{};
    fds.back() = keys[1];
    for (unsigned i = 0; i < slots; ++i) {
        fds[i] = memfd_create("fake-plane", MFD_CLOEXEC);
        assert(fds[i] >= 0 && !ftruncate(fds[i], h.stride * h.height));
    }
    for (auto bad : {Hello{version, 65, 24, 256, 120000}, Hello{version, 48, 25, 256, 120000}, Hello{version, 48, 24, 256, 0}, Hello{0, 48, 24, 256, 120000}}) {
        assert(bridge::exchange(link[0], bad, fds, true));
        assert(!start(dup(link[1]))->start());
    }
    auto repeated = fds;
    repeated[1] = repeated[0];
    assert(bridge::exchange(link[0], h, repeated, true));
    assert(!start(dup(link[1]))->start());
    int rescue[2];
    assert(socketpair(AF_UNIX, SOCK_SEQPACKET, 0, rescue) == 0);
    setenv("AQ_ANDROID_RESCUE_FD", std::to_string(rescue[1]).c_str(), 1);
    assert(bridge::exchange(link[0], h, fds, true));
    auto core = start(dup(link[1]));
    CSharedPointer<IOutput> output;
    CSharedPointer<IKeyboard> keyboard;
    CSharedPointer<IPointer> pointer;
    CSharedPointer<ITouch> touch;
    auto onTouch = core->events.newTouch.listen([&](auto t) { touch = t; });
    auto onOutput = core->events.newOutput.listen([&](auto o) { output = o; });
    auto onKey = core->events.newKeyboard.listen([&](auto k) { keyboard = k; });
    auto onMouse = core->events.newPointer.listen([&](auto p) { pointer = p; });
    assert(core->start() && !getenv("AQ_ANDROID_FD"));
    auto pump = [&] {
        auto callbacks = core->getPollFDs();
        std::vector<pollfd> pollers;
        for (auto& p : callbacks) pollers.push_back({p->fd, POLLIN, 0});
        assert(poll(pollers.data(), pollers.size(), 500) > 0);
        for (unsigned i = 0; i < callbacks.size(); ++i) if (pollers[i].revents) callbacks[i]->onSignal();
    };
    pump();
    assert(output && keyboard && pointer && output->name == "ANDROID-1");
    unsigned frames = 0, shown = 0, down = 0, up = 0, warps = 0;
    auto frame = output->events.frame.listen([&] { ++frames; });
    auto present = output->events.present.listen([&](auto e) { shown += e.presented; });
    auto keyEvent = keyboard->events.key.listen([&](auto e) { assert(e.key == 66); e.pressed ? ++down : ++up; });
    auto warpEvent = pointer->events.warp.listen([&](auto e) { assert(e.absolute.x == 1 && e.absolute.y == 0); ++warps; });
    pump();
    assert(frames == 1);
    auto chain = output->swapchain;
    assert(!chain->reconfigure({.length = 3, .size = {49, 24}, .format = DRM_FORMAT_XRGB8888}));
    assert(chain->reconfigure({.length = 3, .size = {48, 24}, .format = DRM_FORMAT_XRGB8888}));
    output->state->setEnabled(true);
    output->state->setMode(output->preferredMode());
    output->state->setFormat(DRM_FORMAT_XRGB8888);
    CSharedPointer<IBuffer> last;
    for (unsigned i = 1; i <= 8; ++i) {
        int age;
        auto image = chain->next(&age);
        assert(image && image != last && !image->locked() && image->dmabuf().strides[0] == 256);
        output->state->setBuffer(image);
        assert(output->commit() && image->locked() && output->pendingPageFlip());
        output->state->setBuffer(image);
        assert(!output->commit());
        Frame msg{};
        assert(recv(link[0], &msg, sizeof(msg), 0) == sizeof(msg));
        assert(msg.slot < slots && msg.seq == i);
        msg.submitted = i != 4;
        assert(send(link[0], &msg, sizeof(msg), 0) == sizeof(msg));
        pump();
        assert(!output->pendingPageFlip() && image->locked() && (!last || !last->locked()));
        last = image;
        pump();
    }
    assert(frames == 9 && shown == 7);
    auto idle = chain->next(nullptr);
    output->state->setBuffer(idle);
    output->state->clearDamage();
    output->state->setExplicitInFence(-1);
    assert(output->commit() && !output->pendingPageFlip() && last->locked() && !idle->locked());
    pump();
    assert(frames == 10 && shown == 7);
    pollfd quiet{link[0], POLLIN, 0};
    assert(poll(&quiet, 1, 0) == 0);
    for (auto e : {Input{key, 66, 1}, Input{key, 66, 1}, Input{warp, 65535, 0}, Input{reset}}) {
        assert(send(keys[0], &e, sizeof(e), 0) == sizeof(e));
        pump();
    }
    assert(down == 1 && up == 1 && warps == 1);
    unsigned contacts = 0, moves = 0, cancels = 0, released = 0, deltas = 0;
    auto pressed = touch->events.down.listen([&](auto e) { assert(e.pos.y == 1); ++contacts; });
    auto moved = touch->events.move.listen([&](auto e) { assert(e.touchID == 31); ++moves; });
    auto canceled = touch->events.cancel.listen([&](auto e) { assert(e.touchID == 31); ++cancels; });
    auto lifted = touch->events.up.listen([&](auto e) { assert(e.touchID == 0); ++released; });
    auto relativeMove = pointer->events.move.listen([&](auto e) { assert(e.unaccel.x == -1.5 && e.delta.y == .25); ++deltas; });
    for (auto e : {Input{touchDown, 0, 65535}, Input{touchDown, 31, 65535}, Input{touchDown, 0, 0}, Input{touchMove, 31, 3},
                   Input{touchDown, 32, 0}, Input{touchUp, 0, 0}, Input{touchCancel}, Input{touchUp, 31, 0}, Input{relative, -384, 64}, Input{relative, INT_MIN, 0}})
        assert(send(keys[0], &e, sizeof(e), 0) == sizeof(e));
    pump();
    assert(contacts == 2 && moves == 1 && cancels == 1 && released == 1 && deltas == 1);
    unsigned changes = 0;
    auto changed = core->events.pollFDsChanged.listen([&] { ++changes; });
    auto registered = core->getPollFDs();
    assert(registered.size() == 4);
    Frame unsolicited{};
    assert(send(link[0], &unsolicited, sizeof(unsolicited), 0) == sizeof(unsolicited));
    pump();
    assert(!output->test());
    pump();
    assert(changes == 1 && core->getPollFDs().size() == 2);
    char notice = 0;
    assert(recv(rescue[0], &notice, 1, 0) == 1 && notice == 'L');
    int replacement[2];
    assert(socketpair(AF_UNIX, SOCK_SEQPACKET, 0, replacement) == 0);
    char resume = 'R';
    std::array<int, 1> endpoint{replacement[1]};
    auto incompatible = h;
    incompatible.width = 32;
    assert(bridge::exchange(replacement[0], incompatible, fds, true));
    assert(transfer(rescue[0], resume, endpoint, true));
    pump();
    pump();
    assert(!output->test() && recv(rescue[0], &notice, 1, 0) == 1 && notice == 'L');
    assert(bridge::exchange(replacement[0], h, fds, true));
    assert(transfer(rescue[0], resume, endpoint, true));
    pump();
    pump();
    assert(changes == 2 && output->swapchain != chain && !last->locked() && output->test());
    int age = -1;
    auto fresh = output->swapchain->next(&age);
    assert(fresh && age == 0);
    output->state->setBuffer(fresh);
    output->state->clearDamage();
    assert(output->commit() && output->pendingPageFlip());
    Frame restored{};
    assert(recv(replacement[0], &restored, sizeof(restored), 0) == sizeof(restored) && restored.seq == 1);
    assert(send(replacement[0], &restored, sizeof(restored), 0) == sizeof(restored));
    pump();
    assert(!output->pendingPageFlip());
    assert(transfer(replacement[0], restored, endpoint, true));
    std::array<int, 1> received{-1};
    assert(transfer(replacement[1], restored, received, false, true));
    assert(received[0] >= 0 && (fcntl(received[0], F_GETFD) & FD_CLOEXEC));
    close(received[0]);
    std::signal(SIGTERM, [](int) { terminated = 1; });
    setenv("AQ_ANDROID_EXIT_ON_DISCONNECT", "1", 1);
    close(replacement[0]);
    pump();
    pump();
    assert(!terminated && recv(rescue[0], &notice, 1, 0) == 1 && notice == 'L');
    close(rescue[0]);
    pump();
    pump();
    assert(terminated && core->getPollFDs().size() == 1);
    int ext[2], primary[2], aux[2];
    assert(socketpair(AF_UNIX, SOCK_SEQPACKET, 0, ext) == 0);
    assert(socketpair(AF_UNIX, SOCK_SEQPACKET, 0, primary) == 0);
    assert(socketpair(AF_UNIX, SOCK_SEQPACKET, 0, aux) == 0);
    setenv("AQ_ANDROID_EXT_FD", std::to_string(ext[1]).c_str(), 1);
    setenv("AQ_ANDROID_DYNAMIC", "1", 1);
    assert(bridge::exchange(primary[0], h, fds, true));
    core = start(primary[1]);
    CSharedPointer<IOutput> second;
    auto extra = core->events.newOutput.listen([&](auto o) { if (o->name == "ANDROID-2") second = o; });
    assert(core->start());
    pump();
    char attach = 'E';
    endpoint[0] = aux[1];
    assert(transfer(ext[0], attach, endpoint, true));
    pump();
    assert(!second && recv(ext[0], &notice, 1, MSG_DONTWAIT) == 1 && notice == 'D');
    assert(bridge::exchange(aux[0], incompatible, fds, true));
    assert(transfer(ext[0], attach, endpoint, true));
    pump();
    pump();
    assert(second && second->preferredMode()->pixelSize.x == 32 && core->getPollFDs().size() == 6);
    int removed = 0;
    auto detached = second->events.destroy.listen([&] { ++removed; });
    close(aux[0]);
    pump();
    pump();
    assert(removed == 1 && recv(ext[0], &notice, 1, MSG_DONTWAIT) == 1 && notice == 'D');
    assert(core->getPollFDs().size() == 5);
    close(ext[0]);
    pump();
    pump();
    assert(core->getPollFDs().size() == 4);
    puts("Android backend: ring, touch, relative input, detached ACK, reconnect, fence FD, rescue HUP and hotplug passed");
}
