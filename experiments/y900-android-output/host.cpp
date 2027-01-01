#include "wire.hpp"
#include <android/hardware_buffer.h>
#include <android/native_window_jni.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>
#include <dlfcn.h>
#include <linux/dma-buf.h>
#include <linux/sync_file.h>
#include <algorithm>
#include <poll.h>
#include <sys/eventfd.h>
#include <sys/syscall.h>
#include <linux/fs.h>
#include <limits.h>
#include <fcntl.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <atomic>
#include <condition_variable>
#include <mutex>
#include <utility>

namespace {
using namespace bridge;
#define REQUIRE(x) do { if (!(x)) { fprintf(stderr, "Surface failure line=%d errno=%d egl=%x gl=%x\n", __LINE__, errno, eglGetError(), glGetError()); return false; } } while (0)

struct NativeHandle { int version, numFds, numInts, data[1]; };
struct Image {
    AHardwareBuffer* buffer = nullptr;
    EGLImageKHR image = EGL_NO_IMAGE_KHR;
    GLuint texture = 0;
    bool create(EGLDisplay display, Hello& h, int& fd) {
        AHardwareBuffer_Desc d{};
        d.width = h.width;
        d.height = h.height;
        d.layers = 1;
        d.format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
        d.usage = AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN | AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN |
                  AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | AHARDWAREBUFFER_USAGE_GPU_FRAMEBUFFER;
        REQUIRE(!AHardwareBuffer_allocate(&d, &buffer));
        AHardwareBuffer_describe(buffer, &d);
        REQUIRE(d.stride >= h.width && d.stride <= 8192 && (!h.stride || h.stride == d.stride * 4));
        h.stride = d.stride * 4;
        static auto lib = dlopen("libnativewindow.so", RTLD_NOW | RTLD_LOCAL);
        static auto handle = reinterpret_cast<const NativeHandle* (*)(const AHardwareBuffer*)>(lib ? dlsym(lib, "AHardwareBuffer_getNativeHandle") : nullptr);
        REQUIRE(handle);
        auto native = handle(buffer);
        REQUIRE(native && native->numFds > 0);
        fd = native->data[0];
        struct stat info{};
        size_t bytes = h.stride * h.height;
        REQUIRE(!fstat(fd, &info) && info.st_size >= off_t(bytes));
        void* pixels = nullptr;
        REQUIRE(!AHardwareBuffer_lock(buffer, AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, nullptr, &pixels));
        memset(pixels, 0, bytes);
        size_t last = size_t(d.height - 1) * d.stride + d.width - 1;
        static_cast<uint32_t*>(pixels)[0] = 0x12345678;
        static_cast<uint32_t*>(pixels)[last] = 0x87654321;
        REQUIRE(!AHardwareBuffer_unlock(buffer, nullptr));
        auto mapped = static_cast<uint32_t*>(mmap(nullptr, bytes, PROT_READ, MAP_SHARED, fd, 0));
        REQUIRE(mapped != MAP_FAILED);
        dma_buf_sync sync{DMA_BUF_SYNC_START | DMA_BUF_SYNC_READ};
        bool ok = !ioctl(fd, DMA_BUF_IOCTL_SYNC, &sync);
        if (ok) {
            ok = mapped[0] == 0x12345678 && mapped[last] == 0x87654321;
            sync.flags = DMA_BUF_SYNC_END | DMA_BUF_SYNC_READ;
            if (ioctl(fd, DMA_BUF_IOCTL_SYNC, &sync)) ok = false;
        }
        munmap(mapped, bytes);
        REQUIRE(ok);
        auto client = reinterpret_cast<PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC>(eglGetProcAddress("eglGetNativeClientBufferANDROID"));
        auto create = reinterpret_cast<PFNEGLCREATEIMAGEKHRPROC>(eglGetProcAddress("eglCreateImageKHR"));
        auto target = reinterpret_cast<PFNGLEGLIMAGETARGETTEXTURE2DOESPROC>(eglGetProcAddress("glEGLImageTargetTexture2DOES"));
        REQUIRE(client && create && target);
        const EGLint attrs[] = {EGL_IMAGE_PRESERVED_KHR, EGL_TRUE, EGL_NONE};
        image = create(display, EGL_NO_CONTEXT, EGL_NATIVE_BUFFER_ANDROID, client(buffer), attrs);
        REQUIRE(image != EGL_NO_IMAGE_KHR);
        glGenTextures(1, &texture);
        glBindTexture(GL_TEXTURE_2D, texture);
        target(GL_TEXTURE_2D, image);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        REQUIRE(glGetError() == GL_NO_ERROR);
        return true;
    }
};

struct Renderer {
    EGLDisplay display = EGL_NO_DISPLAY;
    EGLSurface surface = EGL_NO_SURFACE, scratch = EGL_NO_SURFACE;
    EGLContext context = EGL_NO_CONTEXT;
    EGLConfig config{};
    GLuint program = 0;
    Image images[slots];
    int last = -1;
    GLsync reading = nullptr;
    Damage history[4]{};
    unsigned recorded = 0, imports = 0, fallback = 0, partial = 0, draws = 0;
    bool bufferAge = false;
    PFNEGLSETDAMAGEREGIONKHRPROC setDamage = nullptr;
    PFNEGLSWAPBUFFERSWITHDAMAGEKHRPROC swapDamage = nullptr;
    int sourceWidth = 0, sourceHeight = 0, lastWidth = 0, lastHeight = 0;
    bool acquire(Fd& fd) {
        if (fd.n < 0) { ++fallback; return true; }
        static auto create = reinterpret_cast<PFNEGLCREATESYNCKHRPROC>(eglGetProcAddress("eglCreateSyncKHR"));
        static auto destroy = reinterpret_cast<PFNEGLDESTROYSYNCKHRPROC>(eglGetProcAddress("eglDestroySyncKHR"));
        static auto wait = reinterpret_cast<PFNEGLWAITSYNCKHRPROC>(eglGetProcAddress("eglWaitSyncKHR"));
        if (create && destroy && wait) {
            Fd copy;
            copy.n = fcntl(fd.n, F_DUPFD_CLOEXEC, 0);
            if (copy.n < 0) return false;
            const EGLint attrs[] = {EGL_SYNC_NATIVE_FENCE_FD_ANDROID, copy.n, EGL_NONE};
            auto sync = create(display, EGL_SYNC_NATIVE_FENCE_ANDROID, attrs);
            if (sync) {
                copy.n = -1;
                bool ok = wait(display, sync, 0) == EGL_TRUE;
                destroy(display, sync);
                if (ok) { ++imports; return true; }
            }
        }
        ++fallback;
        pollfd ready{fd.n, POLLIN, 0};
        sync_file_info info{};
        return poll(&ready, 1, 1000) == 1 && ready.revents == POLLIN && !ioctl(fd.n, SYNC_IOC_FILE_INFO, &info) && info.status == 1;
    }
    bool releasePrevious() {
        if (!reading) return true;
        auto result = glClientWaitSync(reading, GL_SYNC_FLUSH_COMMANDS_BIT, 1000000000ULL);
        glDeleteSync(reading);
        reading = nullptr;
        return result == GL_ALREADY_SIGNALED || result == GL_CONDITION_SATISFIED;
    }
    ~Renderer() {
        if (display == EGL_NO_DISPLAY) return;
        fprintf(stderr, "Surface draws=%u gpuWait=%u fallback=%u partial=%u\n", draws, imports, fallback, partial);
        releasePrevious();
        auto destroy = reinterpret_cast<PFNEGLDESTROYIMAGEKHRPROC>(eglGetProcAddress("eglDestroyImageKHR"));
        for (auto& i : images) {
            if (i.texture) glDeleteTextures(1, &i.texture);
            if (i.image && destroy) destroy(display, i.image);
            if (i.buffer) AHardwareBuffer_release(i.buffer);
        }
        if (program) glDeleteProgram(program);
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (surface) eglDestroySurface(display, surface);
        if (scratch) eglDestroySurface(display, scratch);
        if (context) eglDestroyContext(display, context);
        eglTerminate(display);
        eglReleaseThread();
    }
    bool shader(GLenum type, const char* src) {
        auto shader = glCreateShader(type);
        glShaderSource(shader, 1, &src, nullptr);
        glCompileShader(shader);
        GLint success;
        glGetShaderiv(shader, GL_COMPILE_STATUS, &success);
        glAttachShader(program, shader);
        glDeleteShader(shader);
        return success;
    }
    bool init(Hello& h, Rights& fds) {
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        REQUIRE(display && eglInitialize(display, nullptr, nullptr));
        const EGLint attrs[] = {EGL_SURFACE_TYPE, EGL_WINDOW_BIT | EGL_PBUFFER_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE};
        EGLint count;
        REQUIRE(eglChooseConfig(display, attrs, &config, 1, &count) && count == 1);
        const EGLint ctx[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
        context = eglCreateContext(display, config, EGL_NO_CONTEXT, ctx);
        const EGLint size[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
        scratch = eglCreatePbufferSurface(display, config, size);
        REQUIRE(context && scratch && eglMakeCurrent(display, scratch, scratch, context));
        fprintf(stderr, "Surface renderer: %s\n", glGetString(GL_RENDERER));
        sourceWidth = h.width;
        sourceHeight = h.height;
        const auto extensions = eglQueryString(display, EGL_EXTENSIONS);
        bufferAge = extensions && (strstr(extensions, "EGL_EXT_buffer_age") || strstr(extensions, "EGL_KHR_partial_update"));
        if (extensions && strstr(extensions, "EGL_KHR_partial_update"))
            setDamage = reinterpret_cast<PFNEGLSETDAMAGEREGIONKHRPROC>(eglGetProcAddress("eglSetDamageRegionKHR"));
        if (extensions && strstr(extensions, "EGL_KHR_swap_buffers_with_damage"))
            swapDamage = reinterpret_cast<PFNEGLSWAPBUFFERSWITHDAMAGEKHRPROC>(eglGetProcAddress("eglSwapBuffersWithDamageKHR"));
        program = glCreateProgram();
        REQUIRE(shader(GL_VERTEX_SHADER, R"(#version 300 es
out vec2 uv;
void main() {
    vec2 pos = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
    gl_Position = vec4(pos * 2.0 - 1.0, 0, 1);
    uv = vec2(pos.x, 1.0 - pos.y);
})"));
        REQUIRE(shader(GL_FRAGMENT_SHADER, R"(#version 300 es
precision highp float;
in vec2 uv;
uniform sampler2D desktop;
out vec4 color;
void main() { color = vec4(texture(desktop, uv).bgr, 1.0); }
)"));
        glLinkProgram(program);
        GLint ok;
        glGetProgramiv(program, GL_LINK_STATUS, &ok);
        REQUIRE(ok);
        glUseProgram(program);
        for (unsigned i = 0; i < slots; ++i) REQUIRE(images[i].create(display, h, fds[i]));
        return true;
    }
    bool attach(ANativeWindow* window) {
        recorded = 0;
        REQUIRE(releasePrevious());
        REQUIRE(eglMakeCurrent(display, scratch, scratch, context));
        if (surface) eglDestroySurface(display, surface);
        surface = EGL_NO_SURFACE;
        if (!window) return true;
        surface = eglCreateWindowSurface(display, config, window, nullptr);
        REQUIRE(surface && eglMakeCurrent(display, surface, surface, context));
        return last < 0 || draw(last);
    }
    bool draw(unsigned slot, Damage damage = {}) {
        last = slot;
        if (!surface) return releasePrevious();
        EGLint width, height;
        REQUIRE(eglQuerySurface(display, surface, EGL_WIDTH, &width) && eglQuerySurface(display, surface, EGL_HEIGHT, &height));
        if (lastWidth != width || lastHeight != height) recorded = 0;
        lastWidth = width;
        lastHeight = height;
        const Damage full{0, 0, sourceWidth, sourceHeight};
        if (damage.x1 < 0 || damage.y1 < 0 || damage.x2 > sourceWidth || damage.y2 > sourceHeight || damage.x1 >= damage.x2 || damage.y1 >= damage.y2) damage = full;
        Damage updated = damage;
        EGLint age = 0;
        EGLint region[4] = {0, 0, width, height};
        if (recorded && bufferAge && width == sourceWidth && height == sourceHeight &&
            (damage.x2 - damage.x1 < width || damage.y2 - damage.y1 < height) &&
            eglQuerySurface(display, surface, EGL_BUFFER_AGE_EXT, &age) && age > 0 && age <= int(recorded + 1)) {
            for (int i = 0; i < age - 1; ++i) {
                updated.x1 = std::min(updated.x1, history[i].x1);
                updated.y1 = std::min(updated.y1, history[i].y1);
                updated.x2 = std::max(updated.x2, history[i].x2);
                updated.y2 = std::max(updated.y2, history[i].y2);
            }
            region[0] = updated.x1;
            region[1] = height - updated.y2;
            region[2] = updated.x2 - updated.x1;
            region[3] = updated.y2 - updated.y1;
            if (setDamage && !setDamage(display, surface, region, 1)) setDamage = nullptr;
            glEnable(GL_SCISSOR_TEST);
            glScissor(region[0], region[1], region[2], region[3]);
            if (region[2] < width || region[3] < height) ++partial;
        }
        glViewport(0, 0, width, height);
        glBindTexture(GL_TEXTURE_2D, images[slot].texture);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glDisable(GL_SCISSOR_TEST);
        REQUIRE(releasePrevious());
        reading = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        REQUIRE(reading && glGetError() == GL_NO_ERROR);
        ++draws;
        std::move_backward(history, history + 3, history + 4);
        history[0] = damage;
        recorded = std::min(recorded + 1, 4U);
        if (!(swapDamage ? swapDamage(display, surface, region, 1) : eglSwapBuffers(display, surface))) {
            auto error = eglGetError();
            if (error == EGL_BAD_SURFACE || error == EGL_BAD_NATIVE_WINDOW) return attach(nullptr);
            return false;
        }
        return true;
    }
};

struct Host {
    Fd wake, listener, connection, input;
    std::mutex lock;
    std::condition_variable changed;
    uint64_t requested = 0, applied = 0;
    bool stop = false, finished = false;
    std::atomic_bool resetPending = false;
    std::atomic<uint64_t> frameCounts{0}, fenceCounts{0};
    ANativeWindow* next = nullptr;
    ~Host() { if (next) ANativeWindow_release(next); }
    void notify() { eventfd_write(wake.n, 1); }
    bool listenFor(uint32_t instance) {
        wake.n = eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK);
        listener.n = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
        sockaddr_un addr{};
        auto len = address(addr, getuid(), instance);
        return wake.n >= 0 && listener.n >= 0 && !bind(listener.n, (sockaddr*)&addr, len) && !listen(listener.n, 1);
    }
    bool run(uid_t uid, Hello h) {
        Renderer renderer;
        Rights fds{};
        REQUIRE(renderer.init(h, fds));
        uint32_t seq = 0;
        for (;;) {
            pollfd events[] = {{wake.n, POLLIN, 0}, {connection.n < 0 ? listener.n : connection.n, POLLIN, 0},
                               {resetPending ? input.n : -1, POLLOUT, 0}};
            int count = poll(events, 3, -1);
            if (count < 0 && errno == EINTR) continue;
            REQUIRE(count > 0);
            if (events[2].revents) {
                Input release{reset, 0, 0};
                if (send(input.n, &release, sizeof(release), MSG_NOSIGNAL | MSG_DONTWAIT) == sizeof(release)) resetPending = false;
                else if (errno != EAGAIN && errno != EINTR) return false;
            }
            if (events[0].revents) {
                eventfd_t value;
                ANativeWindow* window;
                uint64_t generation;
                {
                    std::lock_guard guard(lock);
                    REQUIRE(!eventfd_read(wake.n, &value));
                    if (stop) return true;
                    if (requested == applied) continue;
                    window = std::exchange(next, nullptr);
                    generation = requested;
                }
                bool ok = renderer.attach(window);
                if (window) ANativeWindow_release(window);
                REQUIRE(ok);
                std::lock_guard guard(lock);
                applied = generation;
                changed.notify_all();
            }
            if (!events[1].revents) continue;
            if (connection.n < 0) {
                connection.n = accept4(listener.n, nullptr, nullptr, SOCK_CLOEXEC);
                if (connection.n < 0 || !peer(connection.n, uid)) { connection.clear(); continue; }
                listener.clear();
                int pair[2];
                REQUIRE(!socketpair(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0, pair));
                Fd end;
                end.n = fds.back() = pair[1];
                std::lock_guard guard(lock);
                input.n = pair[0];
                REQUIRE(bridge::exchange(connection.n, h, fds, true));
                continue;
            }
            Frame frame{};
            std::array<int, 1> rights{-1};
            if (!transfer(connection.n, frame, rights, false, true)) return (events[1].revents & (POLLHUP | POLLERR)) != 0;
            Fd fence;
            fence.n = rights[0];
            REQUIRE(frame.acquire == unsigned(fence.n >= 0) && !frame.submitted && frame.slot < slots && frame.seq == ++seq && int(frame.slot) != renderer.last);
            REQUIRE(renderer.acquire(fence));
            REQUIRE(renderer.draw(frame.slot, frame.damage));
            frameCounts.store((uint64_t(renderer.partial)<<32) | renderer.draws, std::memory_order_relaxed);
            fenceCounts.store((uint64_t(renderer.imports)<<32) | renderer.fallback, std::memory_order_relaxed);
            frame.submitted = renderer.surface != EGL_NO_SURFACE;
            auto written = send(connection.n, &frame, sizeof(frame), MSG_NOSIGNAL);
            if (written < 0 && (errno == ECONNRESET || errno == EPIPE)) return true;
            REQUIRE(written == sizeof(frame));
        }
    }
};
}

#define JNI(name) extern "C" JNIEXPORT name JNICALL
JNI(jboolean) Java_org_omaroid_surface_Exchange_publish(JNIEnv* env, jclass, jbyteArray from, jbyteArray to) {
    char paths[2][PATH_MAX]{};
    int i = 0;
    for (auto bytes : {from, to}) {
        const jsize n = env->GetArrayLength(bytes);
        if (n <= 0 || n >= PATH_MAX) return false;
        env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte*>(paths[i++]));
        if (env->ExceptionCheck()) return false;
    }
    return syscall(SYS_renameat2, AT_FDCWD, paths[0], AT_FDCWD, paths[1], RENAME_NOREPLACE) == 0;
}
JNI(jlong) Java_org_omaroid_surface_Host_counts(JNIEnv*, jclass, jlong ptr, jboolean fences) {
    auto& host = *reinterpret_cast<Host*>(ptr);
    return (fences ? host.fenceCounts : host.frameCounts).load(std::memory_order_relaxed);
}
JNI(jlong) Java_org_omaroid_surface_Host_create(JNIEnv*, jclass, jint instance) {
    auto host = new Host;
    if (host->listenFor(instance)) return reinterpret_cast<jlong>(host);
    delete host;
    return 0;
}
JNI(jboolean) Java_org_omaroid_surface_Host_run(JNIEnv*, jclass, jlong ptr, jint uid, jint width, jint height, jint refresh) {
    auto& host = *reinterpret_cast<Host*>(ptr);
    bool ok = host.run(uid, {bridge::version, uint32_t(width), uint32_t(height), 0, uint32_t(refresh)});
    std::lock_guard guard(host.lock);
    host.finished = true;
    host.changed.notify_all();
    return ok;
}
JNI(void) Java_org_omaroid_surface_Host_surface(JNIEnv* env, jclass, jlong ptr, jobject surface) {
    auto& host = *reinterpret_cast<Host*>(ptr);
    std::unique_lock guard(host.lock);
    if (host.finished) return;
    if (host.next) ANativeWindow_release(host.next);
    host.next = surface ? ANativeWindow_fromSurface(env, surface) : nullptr;
    auto generation = ++host.requested;
    host.notify();
    if (!surface) host.changed.wait(guard, [&] { return host.applied >= generation || host.finished; });
}
static bool sendInput(Host& host, const bridge::Input& e, void* data = nullptr, size_t size = 0) {
    std::lock_guard guard(host.lock);
    if (host.finished || host.resetPending || host.input.n < 0) return false;
    iovec parts[] = {{const_cast<bridge::Input*>(&e), sizeof(e)}, {data, size}};
    msghdr message{};
    message.msg_iov = parts;
    message.msg_iovlen = size ? 2 : 1;
    if (sendmsg(host.input.n, &message, MSG_NOSIGNAL | MSG_DONTWAIT) == ssize_t(sizeof(e) + size)) return true;
    if (errno == EAGAIN || errno == EINTR) host.resetPending = true;
    else host.stop = true;
    host.notify();
    return false;
}
JNI(jboolean) Java_org_omaroid_surface_Host_input(JNIEnv*, jclass, jlong ptr, jint kind, jint a, jint b) {
    return sendInput(*reinterpret_cast<Host*>(ptr), {kind, a, b});
}
JNI(jboolean) Java_org_omaroid_surface_Host_compose(JNIEnv* env, jclass, jlong ptr, jint action, jbyteArray bytes) {
    int n = env->GetArrayLength(bytes);
    jbyte data[bridge::textLimit];
    if (n < 0 || n > int(sizeof(data))) return false;
    env->GetByteArrayRegion(bytes, 0, n, data);
    return !env->ExceptionCheck() && sendInput(*reinterpret_cast<Host*>(ptr), {bridge::text, action, n}, data, n);
}
JNI(void) Java_org_omaroid_surface_Host_stop(JNIEnv*, jclass, jlong ptr) {
    auto& host = *reinterpret_cast<Host*>(ptr);
    std::lock_guard guard(host.lock);
    host.stop = true;
    host.notify();
}
JNI(void) Java_org_omaroid_surface_Host_destroy(JNIEnv*, jclass, jlong ptr) { delete reinterpret_cast<Host*>(ptr); }
