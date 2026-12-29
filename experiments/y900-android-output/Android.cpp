#include "wire.hpp"
#include <aquamarine/backend/Backend.hpp>
#include <aquamarine/allocator/Swapchain.hpp>
#include <aquamarine/input/Input.hpp>
#include <aquamarine/output/Output.hpp>
#include <GLES2/gl2.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <sys/timerfd.h>
#include <sys/stat.h>
#include <charconv>
#include <csignal>
#include <bitset>
#include <utility>

namespace Aquamarine {
using namespace Hyprutils::Memory;
using namespace Hyprutils::Math;
using namespace bridge;
template<typename T> using Ptr = CSharedPointer<T>;

struct AndroidBuffer final : IBuffer {
    Fd fd;
    SDMABUFAttrs attrs;
    uint32_t slot;
    AndroidBuffer(int source, uint32_t index, const Hello& h) : slot(index) {
        fd.n = fcntl(source, F_DUPFD_CLOEXEC, 0);
        size = Vector2D(int(h.width), int(h.height));
        opaque = true;
        attrs = {.success = fd.n >= 0, .size = size, .format = DRM_FORMAT_XRGB8888, .modifier = DRM_FORMAT_MOD_LINEAR};
        attrs.strides[0] = h.stride;
        attrs.fds[0] = fd.n;
    }
    ~AndroidBuffer() override { events.destroy.emit(); }
    eBufferCapability caps() override { return BUFFER_CAPABILITY_NONE; }
    eBufferType type() override { return BUFFER_TYPE_DMABUF; }
    void update(const CRegion&) override {}
    bool isSynchronous() override { return false; }
    bool good() override { return attrs.success; }
    SDMABUFAttrs dmabuf() override { return attrs; }
};

struct AndroidPool final : IAllocator {
    CWeakPointer<CBackend> core;
    Hello hello{};
    Fd planes[slots];
    CWeakPointer<IBuffer> owners[slots];
    Ptr<IBuffer> acquire(const SAllocatorBufferParams& p, Ptr<CSwapchain>) override {
        if (p.cursor || p.size != Vector2D(int(hello.width), int(hello.height)) || (p.format && p.format != DRM_FORMAT_XRGB8888)) return {};
        for (unsigned i = 0; i < slots; ++i) {
            if (!owners[i].expired()) continue;
            Ptr<IBuffer> image = makeShared<AndroidBuffer>(planes[i].n, i, hello);
            if (!image->good()) return {};
            owners[i] = image;
            return image;
        }
        return {};
    }
    Ptr<CBackend> getBackend() override { return core.lock(); }
    int drmFD() override { return -1; }
    eAllocatorType type() override { return AQ_ALLOCATOR_TYPE_ANDROID; }
};

template<typename Base> struct AndroidDevice final : Base {
    std::string name;
    explicit AndroidDevice(std::string n) : name(n) {}
    const std::string& getName() override { return name; }
};

static int acquireFence() {
    auto display = eglGetCurrentDisplay();
    if (display == EGL_NO_DISPLAY || eglGetCurrentContext() == EGL_NO_CONTEXT) return -1;
    static auto create = reinterpret_cast<PFNEGLCREATESYNCKHRPROC>(eglGetProcAddress("eglCreateSyncKHR"));
    static auto destroy = reinterpret_cast<PFNEGLDESTROYSYNCKHRPROC>(eglGetProcAddress("eglDestroySyncKHR"));
    static auto duplicate = reinterpret_cast<PFNEGLDUPNATIVEFENCEFDANDROIDPROC>(eglGetProcAddress("eglDupNativeFenceFDANDROID"));
    if (!create || !destroy || !duplicate) return -1;
    auto sync = create(display, EGL_SYNC_NATIVE_FENCE_ANDROID, nullptr);
    if (!sync) return -1;
    glFlush();
    int fd = duplicate(display, sync);
    destroy(display, sync);
    return fd;
}

struct AndroidOutput final : IOutput {
    CWeakPointer<IBackendImplementation> impl;
    Fd wire, timer;
    Ptr<IBuffer> front, pending;
    Frame sent{};
    bool armed = false, detached = false;
    int64_t period = 0, last = 0;
    static int64_t now() {
        timespec ts{};
        clock_gettime(CLOCK_MONOTONIC, &ts);
        return int64_t(ts.tv_sec) * 1000000000 + ts.tv_nsec;
    }
    static void release(Ptr<IBuffer>& buffer) {
        if (!buffer) return;
        buffer->lockedByBackend = false;
        buffer->unlock();
        buffer->events.backendRelease.emit();
        buffer.reset();
    }
    ~AndroidOutput() override { release(front); release(pending); }
    bool replacePool(Ptr<AndroidPool> pool) {
        auto next = CSwapchain::create(pool, impl.lock());
        auto options = swapchain->currentOptions();
        const auto& h = pool->hello;
        options.size = Vector2D(int(h.width), int(h.height));
        if (!next || !next->reconfigure(options)) return false;
        if (modes.front()->pixelSize != options.size || period != 1000000000000LL / h.refresh) {
            modes.front() = makeShared<SOutputMode>(options.size, h.refresh, true);
            state->setMode(modes.front());
            period = 1000000000000LL / h.refresh;
        }
        release(front);
        release(pending);
        state->setBuffer({});
        state->onCommit();
        swapchain = next;
        sent = {};
        last = 0;
        armed = detached = false;
        return true;
    }
    Ptr<IBackendImplementation> getBackend() override { return impl.lock(); }
    std::vector<SDRMFormat> getRenderFormats() override { return impl->getRenderFormats(); }
    bool pendingPageFlip() override { return !!pending; }
    bool pendingIdleFrame() override { return armed; }
    void arm() {
        if (armed || pending || wire.n < 0) return;
        int64_t ns = std::max<int64_t>(1, last + (detached ? 66666667 : period) - now());
        itimerspec spec{};
        spec.it_value.tv_nsec = ns;
        armed = !timerfd_settime(timer.n, 0, &spec, nullptr);
    }
    void scheduleFrame(scheduleFrameReason) override { needsFrame = true; arm(); }
    void tick() {
        uint64_t count;
        if (read(timer.n, &count, sizeof(count)) != sizeof(count)) return;
        armed = false;
        if (pending || wire.n < 0) return;
        last = now();
        events.frame.emit();
    }
    bool test() override {
        const auto& s = state->state();
        auto mode = s.customMode ? s.customMode : s.mode;
        return wire.n >= 0 && (!s.enabled || (mode && mode->pixelSize == modes.front()->pixelSize && mode->refreshRate == modes.front()->refreshRate &&
               s.drmFormat == DRM_FORMAT_XRGB8888 &&
               (!s.buffer || swapchain->contains(s.buffer))));
    }
    bool commit() override {
        if (!test()) return false;
        const auto& s = state->state();
        if (s.enabled && (s.committed & COutputState::AQ_OUTPUT_STATE_BUFFER)) {
            if (!s.buffer || pending || s.buffer->locked()) return false;
            auto* image = dynamic_cast<AndroidBuffer*>(s.buffer.get());
            if (!image) return false;
            const auto changes = s.committed & ~COutputState::AQ_OUTPUT_STATE_EXPLICIT_IN_FENCE;
            if (front && enabled && changes == (COutputState::AQ_OUTPUT_STATE_BUFFER | COutputState::AQ_OUTPUT_STATE_DAMAGE) && s.damage.empty()) {
                arm();
            } else {
                sent = {sent.seq + 1, image->slot};
                auto damage = state->presentationDamage(front && enabled);
                auto rect = pixman_region32_extents(damage.pixman());
                sent.damage = {rect->x1, rect->y1, rect->x2, rect->y2};
                Fd fence;
                fence.n = acquireFence();
                if (fence.n >= 0) {
                    sent.acquire = 1;
                    std::array<int, 1> rights{fence.n};
                    if (!transfer(wire.n, sent, rights, true)) return false;
                } else {
                    glFinish();
                    if (send(wire.n, &sent, sizeof(sent), MSG_NOSIGNAL | MSG_DONTWAIT) != sizeof(sent)) return false;
                }
                pending = s.buffer;
                pending->lock();
                pending->lockedByBackend = true;
            }
        }
        enabled = s.enabled;
        events.commit.emit();
        state->onCommit();
        needsFrame = false;
        return true;
    }
    bool complete() {
        Frame reply{};
        if (recv(wire.n, &reply, sizeof(reply), MSG_TRUNC | MSG_DONTWAIT) != sizeof(reply) || !pending || reply.seq != sent.seq || reply.slot != sent.slot || reply.submitted > 1) return false;
        release(front);
        front = std::move(pending);
        detached = !reply.submitted;
        events.present.emit(SPresentEvent{.presented = !detached});
        arm();
        return true;
    }
};

struct AndroidBackend final : IBackendImplementation {
    CWeakPointer<CBackend> core;
    CWeakPointer<IBackendImplementation> self;
    Ptr<AndroidPool> pool = makeShared<AndroidPool>();
    Ptr<AndroidOutput> output = makeShared<AndroidOutput>();
    Ptr<IKeyboard> keyboard = makeShared<AndroidDevice<IKeyboard>>("android-keyboard");
    Ptr<IPointer> pointer = makeShared<AndroidDevice<IPointer>>("android-pointer");
    Ptr<ITouch> touch = makeShared<AndroidDevice<ITouch>>("android-touch");
    std::bitset<768> held;
    std::bitset<32> contacts;
    Fd input, rescue, extension, ime;
    Ptr<AndroidBackend> secondary;
    bool waiting = false, external = false, dynamic = false;
    static bool number(const char* key, uint32_t& n) {
        auto p = getenv(key);
        if (!p) return false;
        auto end = p + strlen(p);
        auto result = std::from_chars(p, end, n);
        return result.ec == std::errc() && result.ptr == end;
    }
    static bool inherit(const char* name, Fd& target) {
        uint32_t inherited;
        if (!number(name, inherited) || inherited < 4 || inherited > INT_MAX) return false;
        target.n = fcntl(inherited, F_DUPFD_CLOEXEC, 4);
        if (target.n < 0) return false;
        close(inherited);
        unsetenv(name);
        return true;
    }
    bool receivePool(int fd) {
        auto next = makeShared<AndroidPool>();
        next->core = core;
        auto& h = next->hello;
        Rights rights{};
        if (!bridge::exchange(fd, h, rights, false)) return false;
        Fd channel;
        channel.n = rights.back();
        for (unsigned i = 0; i < slots; ++i) next->planes[i].n = rights[i];
        if (h.magic != version || !h.width || h.width > 4096 || !h.height || h.height > 4096 || h.stride < h.width * 4 || h.stride > 32768 || h.stride % 4 || h.refresh < 30000 || h.refresh > 240000) return false;
        if (!dynamic && pool->hello.magic && (pool->hello.width != h.width || pool->hello.height != h.height || pool->hello.refresh != h.refresh)) return false;
        int type;
        socklen_t length = sizeof(type);
        if (getsockopt(channel.n, SOL_SOCKET, SO_TYPE, &type, &length) || type != SOCK_SEQPACKET) return false;
        std::array<ino_t, slots> ids{};
        for (unsigned i = 0; i < slots; ++i) {
            struct stat st{};
            if (fstat(next->planes[i].n, &st) || st.st_size < int64_t(h.stride) * h.height) return false;
            for (unsigned j = 0; j < i; ++j) if (ids[j] == st.st_ino) return false;
            ids[i] = st.st_ino;
        }
        input.n = std::exchange(channel.n, -1);
        pool = next;
        return true;
    }
    bool start() override {
        dynamic = getenv("AQ_ANDROID_DYNAMIC") != nullptr;
        if (getenv("AQ_ANDROID_EXT_FD") && !inherit("AQ_ANDROID_EXT_FD", extension)) return false;
        if (getenv("AQ_ANDROID_RESCUE_FD") && !inherit("AQ_ANDROID_RESCUE_FD", rescue)) return false;
        return inherit("AQ_ANDROID_FD", output->wire) && setup();
    }
    bool setup() {
        if (!receivePool(output->wire.n)) return false;
        output->timer.n = timerfd_create(CLOCK_MONOTONIC, TFD_NONBLOCK | TFD_CLOEXEC);
        output->period = 1000000000000LL / pool->hello.refresh;
        return output->timer.n >= 0;
    }
    void onReady() override {
        auto h = pool->hello;
        output->name = external ? "ANDROID-2" : "ANDROID-1";
        output->description = "Android GPU Surface";
        output->impl = self;
        output->modes.push_back(makeShared<SOutputMode>(Vector2D(int(h.width), int(h.height)), h.refresh, true));
        output->swapchain = CSwapchain::create(pool, self.lock());
        core->addIdleEvent(makeShared<std::function<void()>>([this, keep = self.lock()] {
            if (output->wire.n < 0) return;
            core->events.newOutput.emit(Ptr<IOutput>(output));
            if (!external) {
                core->events.newKeyboard.emit(keyboard);
                core->events.newPointer.emit(pointer);
                core->events.newTouch.emit(touch);
            }
            output->scheduleFrame(IOutput::AQ_SCHEDULE_NEW_CONNECTOR);
        }));
    }
    void compose(char action, const char* data, size_t size) {
        auto dir = getenv("XDG_RUNTIME_DIR");
        if (!dir || !action || !strchr("PCDR", action) || size > textLimit) return;
        if (ime.n < 0) {
            sockaddr_un addr{};
            addr.sun_family = AF_UNIX;
            if (snprintf(addr.sun_path, sizeof(addr.sun_path), "%s/ao-ime", dir) >= int(sizeof(addr.sun_path))) return;
            ime.n = socket(AF_UNIX, SOCK_DGRAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
            if (ime.n < 0 || connect(ime.n, reinterpret_cast<sockaddr*>(&addr), sizeof(addr))) {
                ime.clear();
                return;
            }
        }
        std::string payload(1, action);
        if (size) payload.append(data, size);
        if (send(ime.n, payload.data(), payload.size(), MSG_NOSIGNAL) < 0 && errno != EAGAIN) ime.clear();
    }
    void cancelTouches() {
        if (contacts.none()) return;
        auto time = uint32_t(AndroidOutput::now() / 1000000);
        for (int i = 0; i < 32; ++i) if (contacts[i]) touch->events.cancel.emit({time, i});
        contacts.reset();
        touch->events.frame.emit();
    }
    void event(const Input& e) {
        auto time = uint32_t(AndroidOutput::now() / 1000000);
        if (e.kind == touchCancel) return cancelTouches();
        if (e.kind == reset) {
            cancelTouches();
            compose('R', nullptr, 0);
            for (int k = 1; k < 768; ++k) if (held[k]) event({k >= 272 && k <= 276 ? button : key, k, 0});
            return;
        }
        if (e.kind >= touchDown && e.kind <= touchUp && unsigned(e.a) < 32) {
            Vector2D pos((uint32_t(e.b) >> 16) / 65535., (e.b & 65535) / 65535.);
            if (e.kind == touchDown && !contacts[e.a]) {
                contacts.set(e.a);
                touch->events.down.emit({time, e.a, pos});
            } else if (e.kind == touchMove && contacts[e.a]) touch->events.move.emit({time, e.a, pos});
            else if (e.kind == touchUp && contacts[e.a]) {
                contacts.reset(e.a);
                touch->events.up.emit({time, e.a});
            } else return;
            touch->events.frame.emit();
            return;
        }
        if (e.kind == key || e.kind == button) {
            if (e.a <= 0 || e.a >= 768 || (e.a >= 272 && e.a <= 276) != (e.kind == button) || held[e.a] == bool(e.b)) return;
            held[e.a] = e.b;
            if (e.kind == key) { keyboard->events.key.emit({time, uint32_t(e.a), bool(e.b)}); return; }
            pointer->events.button.emit({time, uint32_t(e.a), bool(e.b)});
        } else if (e.kind == relative && std::abs(int64_t(e.a)) <= 16777216 && std::abs(int64_t(e.b)) <= 16777216) {
            Vector2D delta(e.a / 256., e.b / 256.);
            pointer->events.move.emit({time, delta, delta});
        } else if ((e.kind == warp || (e.kind == externalWarp && secondary)) && unsigned(e.a) <= 65535 && unsigned(e.b) <= 65535) {
            pointer->events.warp.emit({time, {e.a / 65535., e.b / 65535.}, Ptr<IOutput>(e.kind == warp ? output : secondary->output)});
        } else if (e.kind == wheel && e.b >= -12000 && e.b <= 12000) {
            pointer->events.axis.emit({.timeMs = time, .axis = e.a ? IPointer::AQ_POINTER_AXIS_HORIZONTAL : IPointer::AQ_POINTER_AXIS_VERTICAL, .delta = e.b / 8., .discrete = double(e.b)});
        } else return;
        pointer->events.frame.emit();
    }
    static void exitIfUnsupervised() {
        const auto exit = getenv("AQ_ANDROID_EXIT_ON_DISCONNECT");
        if (exit && !strcmp(exit, "1")) raise(SIGTERM);
    }
    void requestReplacement() {
        if (waiting && send(rescue.n, "L", 1, MSG_DONTWAIT | MSG_NOSIGNAL) == 1) return;
        waiting = false;
        rescue.clear();
        core->events.pollFDsChanged.emit();
        exitIfUnsupervised();
    }
    void disconnect() {
        if (output->wire.n < 0) return;
        output->wire.clear();
        input.clear();
        event({reset});
        core->log(AQ_LOG_ERROR, "Android Surface transport lost");
        core->addIdleEvent(makeShared<std::function<void()>>([this] {
            waiting = rescue.n >= 0;
            core->events.pollFDsChanged.emit();
            if (waiting) requestReplacement();
            else exitIfUnsupervised();
        }));
    }
    void reconnect() {
        char token = 0;
        std::array<int, 1> rights{};
        if (!transfer(rescue.n, token, rights, false)) {
            waiting = false;
            rescue.clear();
            core->addIdleEvent(makeShared<std::function<void()>>([this] {
                core->events.pollFDsChanged.emit();
                exitIfUnsupervised();
            }));
            return;
        }
        Fd candidate;
        candidate.n = rights[0];
        auto previous = pool;
        if (token != 'R' || !receivePool(candidate.n) || !output->replacePool(pool)) {
            pool = previous;
            input.clear();
            core->addIdleEvent(makeShared<std::function<void()>>([this] { requestReplacement(); }));
            return;
        }
        waiting = false;
        core->primaryAllocator = pool;
        output->wire.n = std::exchange(candidate.n, -1);
        core->addIdleEvent(makeShared<std::function<void()>>([this, previous] {
            core->events.pollFDsChanged.emit();
            if (previous->hello.width != pool->hello.width || previous->hello.height != pool->hello.height || previous->hello.refresh != pool->hello.refresh)
                output->events.state.emit({output->modes.front()->pixelSize});
            output->events.needsFrame.emit();
            output->scheduleFrame(IOutput::AQ_SCHEDULE_NEEDS_FRAME);
        }));
    }
    void readInput() {
        struct Packet { Input e; char bytes[textLimit]; } packet;
        for (int n = 0; n < 64; ++n) {
            auto count = recv(input.n, &packet, sizeof(packet), MSG_TRUNC | MSG_DONTWAIT);
            if (count < 0 && (errno == EAGAIN || errno == EINTR)) return;
            auto& e = packet.e;
            if (count == sizeof(Input) && e.kind != text) event(e);
            else if (count >= int(sizeof(Input)) && e.kind == text && unsigned(e.b) <= textLimit && count == int(sizeof(Input)) + e.b)
                compose(e.a, packet.bytes, e.b);
            else return disconnect();
        }
    }
    void plug() {
        char tag = 0;
        std::array<int, 1> rights{};
        if (!transfer(extension.n, tag, rights, false)) {
            extension.clear();
            core->addIdleEvent(makeShared<std::function<void()>>([this] { core->events.pollFDsChanged.emit(); }));
            return;
        }
        auto child = makeShared<AndroidBackend>();
        child->output->wire.n = rights[0];
        child->core = core;
        child->external = true;
        child->self = Ptr<IBackendImplementation>(child);
        if (tag != 'E' || !child->setup()) {
            send(extension.n, "D", 1, MSG_NOSIGNAL | MSG_DONTWAIT);
            return;
        }
        secondary = child;
        child->onReady();
        core->addIdleEvent(makeShared<std::function<void()>>([this] { core->events.pollFDsChanged.emit(); }));
    }
    void unplug() {
        if (!secondary || secondary->output->wire.n < 0) return;
        secondary->output->wire.clear();
        core->addIdleEvent(makeShared<std::function<void()>>([this] {
            secondary->output->events.destroy.emit();
            secondary.reset();
            core->events.pollFDsChanged.emit();
            send(extension.n, "D", 1, MSG_NOSIGNAL | MSG_DONTWAIT);
        }));
    }
    std::vector<Ptr<SPollFD>> pollFDs() override {
        std::vector<Ptr<SPollFD>> fds;
        if (waiting) fds.push_back(makeShared<SPollFD>(rescue.n, [this] { reconnect(); }));
        if (output->wire.n >= 0) {
            fds.push_back(makeShared<SPollFD>(output->timer.n, [this] { output->tick(); }));
            fds.push_back(makeShared<SPollFD>(output->wire.n, [this] { if (!output->complete()) disconnect(); }));
            fds.push_back(makeShared<SPollFD>(input.n, [this] { readInput(); }));
        }
        if (secondary) {
            auto screen = secondary->output;
            fds.push_back(makeShared<SPollFD>(screen->timer.n, [screen] { screen->tick(); }));
            if (screen->wire.n >= 0) fds.push_back(makeShared<SPollFD>(screen->wire.n, [this, screen] { if (!screen->complete()) unplug(); }));
        } else if (extension.n >= 0) fds.push_back(makeShared<SPollFD>(extension.n, [this] { plug(); }));
        return fds;
    }
    eBackendType type() override { return AQ_BACKEND_ANDROID; }
    int drmFD() override { return -1; }
    int drmRenderNodeFD() override { return -1; }
    uint32_t capabilities() override { return 0; }
    bool dispatchEvents() override { return output->wire.n >= 0; }
    bool createOutput(const std::string&) override { return false; }
    std::vector<SDRMFormat> getRenderFormats() override { return {{DRM_FORMAT_XRGB8888, {DRM_FORMAT_MOD_LINEAR}}}; }
    std::vector<SDRMFormat> getCursorFormats() override { return {}; }
    Ptr<IAllocator> preferredAllocator() override { return pool; }
    std::vector<Ptr<IAllocator>> getAllocators() override { return {pool}; }
    CWeakPointer<IBackendImplementation> getPrimary() override { return {}; }
};

Ptr<IBackendImplementation> androidBackend(Ptr<CBackend> core) {
    auto backend = makeShared<AndroidBackend>();
    backend->core = backend->pool->core = core;
    backend->self = Ptr<IBackendImplementation>(backend);
    return backend;
}
}
