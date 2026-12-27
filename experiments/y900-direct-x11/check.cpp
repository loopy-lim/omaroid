#ifdef NDEBUG
#error Build this probe with assertions enabled
#endif

#include "shm_window.hpp"
#include <aquamarine/allocator/Swapchain.hpp>
#include <aquamarine/backend/Backend.hpp>
#include <array>
#include <cassert>
#include <climits>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <sys/eventfd.h>
#include <unistd.h>

using namespace Aquamarine;
using namespace DirectX11;

namespace {
constexpr int width = 73, height = 47;
constexpr Damage full{0, 0, width, height};
using Image = std::array<uint32_t, width * height>;

uint32_t pixel(int frame, int x, int y) {
    return (((frame * 37 + x) & 255) << 16) | ((y * 3 + frame) << 8) | ((x * 5 + y + frame) & 255);
}

void paint(const Buffer& buffer, int frame) {
    assert(!buffer->locked() && !buffer->lockedByBackend);
    auto [bytes, format, size] = buffer->beginDataPtr(0);
    assert(bytes && format == DRM_FORMAT_XRGB8888 && size == sizeof(Image));
    auto* data = reinterpret_cast<uint32_t*>(bytes);
    for (int y = 0; y < height; ++y)
        for (int x = 0; x < width; ++x)
            data[y * width + x] = pixel(frame, x, y);
    buffer->endDataPtr();
}

void verify(xcb_connection_t* c, const ShmWindow& window, Image& expected, int frame, Damage d) {
    for (int y = d.y; y < d.y + d.height; ++y)
        for (int x = d.x; x < d.x + d.width; ++x)
            expected[y * width + x] = pixel(frame, x, y);
    auto request = xcb_get_image(c, XCB_IMAGE_FORMAT_Z_PIXMAP, window.id(), 0, 0, width, height, 0xffffff);
    auto* image = xcb_get_image_reply(c, request, nullptr);
    assert(image && image->depth == 24 && xcb_get_image_data_length(image) == sizeof(Image));
    Image actual;
    memcpy(actual.data(), xcb_get_image_data(image), sizeof(actual));
    free(image);
    for (size_t i = 0; i < actual.size(); ++i) {
        if ((actual[i] & 0xffffff) != expected[i]) {
            fprintf(stderr, "frame=%d at %zu,%zu: RGB=%06x expected=%06x\n", frame, i % width, i / width,
                    actual[i] & 0xffffff, expected[i]);
            abort();
        }
    }
    printf("frame=%d damage=%d,%d+%dx%d exact-rgb=%zu\n", frame, d.x, d.y, d.width, d.height, actual.size());
}

void reject(ShmWindow& window, CSHMAllocator& allocator, const Buffer& buffer) {
    auto attrs = buffer->shm();
    assert(window.accepts(attrs));
    attrs.stride += 4;
    assert(!window.accepts(attrs));
    attrs = buffer->shm();
    attrs.offset = 4;
    assert(!window.accepts(attrs));
    attrs = buffer->shm();
    attrs.fd = -1;
    assert(!window.accepts(attrs));
    auto argb = allocator.acquire({.size = {width, height}, .format = DRM_FORMAT_ARGB8888}, nullptr);
    auto small = allocator.acquire({.size = {width, height - 1}}, nullptr);
    assert(argb && !window.present(argb, full));
    assert(small && !window.present(small, full));
    attrs = buffer->shm();
    attrs.fd = small->shm().fd;
    assert(!window.accepts(attrs));
    assert(!window.present(buffer, {-1, 0, 1, 1}));
    assert(!window.present(buffer, {0, height, 1, 1}));
    assert(!window.present(buffer, {1, 0, INT_MAX, 1}));
    assert(!window.present(buffer, {0, 0, 1, 0}));
    const int fence = eventfd(0, EFD_CLOEXEC);
    assert(fence >= 0 && buffer->setPresentationAcquireFence(fence));
    assert(!window.present(buffer, full) && buffer->takePresentationAcquireFence() == fence);
    close(fence);
    assert(!buffer->locked() && !buffer->lockedByBackend && !argb->locked() && !small->locked());
}

xcb_generic_event_t completion(xcb_connection_t* c) {
    auto* event = xcb_wait_for_event(c);
    assert(event && event->response_type != 0);
    auto result = *event;
    free(event);
    return result;
}

void exercise(xcb_connection_t* c) {
    SBackendImplementationOptions options;
    options.backendType = AQ_BACKEND_HEADLESS;
    auto core = CBackend::create({options}, SBackendOptions{});
    auto allocator = CSHMAllocator::create(core);
    auto chain = CSwapchain::create(allocator, core->getImplementations().at(0));
    assert(chain->reconfigure({.length = 2, .size = {width, height}, .format = DRM_FORMAT_XRGB8888,
                               .scanoutOutput = {}}));
    auto a = chain->next(nullptr);
    assert(a);
    {
        ShmWindow window(c, width, height);
        Image expected{};
        reject(window, *allocator, a);
        auto submit = [&](const Buffer& buffer, int frame, Damage d) {
            paint(buffer, frame);
            assert(window.present(buffer, d));
            assert(buffer->locked() && buffer->lockedByBackend && !window.present(buffer, d));
            verify(c, window, expected, frame, d);
        };
        submit(a, 1, full);
        auto b = chain->next(nullptr);
        assert(b && a != b && a->shm().fd != b->shm().fd);
        submit(b, 2, full);
        assert(!chain->next(nullptr));
        auto first = completion(c);
        auto synthetic = first;
        synthetic.response_type |= 0x80;
        assert(!window.complete(synthetic) && a->locked() && b->locked());
        assert(window.complete(first) && !a->locked() && b->locked());
        assert(chain->next(nullptr) == a);
        submit(a, 3, {9, 7, 31, 13});
        assert(!window.complete(first) && !chain->next(nullptr));
        assert(window.complete(completion(c)) && a->locked() && !b->locked());
        assert(chain->next(nullptr) == b);
        submit(b, 4, {width - 1, height - 1, 1, 1});
        assert(window.complete(completion(c)) && !a->locked() && b->locked());
        assert(window.complete(completion(c)) && !a->locked() && !b->locked());
        assert(!xcb_poll_for_event(c));
        assert(chain->next(nullptr) == a);
        submit(a, 5, full);
    }
    assert(!a->locked() && !a->lockedByBackend && !xcb_connection_has_error(c));
    auto* barrier = xcb_get_input_focus_reply(c, xcb_get_input_focus(c), nullptr);
    assert(barrier);
    free(barrier);
    auto last = completion(c);
    assert(last.response_type == xcb_get_extension_data(c, &xcb_shm_id)->first_event + XCB_SHM_COMPLETION);
    assert(!xcb_poll_for_event(c));
    puts("PASS: A/B/A/B/A, ring exhaustion, completion/reuse, teardown, malformed inputs rejected");
}
}

int main(int argc, char** argv) {
    assert(argc == 2);
    char name[] = "MIT-MAGIC-COOKIE-1", cookie[16];
    assert(fread(cookie, 1, sizeof(cookie), stdin) == sizeof(cookie));
    xcb_auth_info_t auth{sizeof(name) - 1, name, sizeof(cookie), cookie};
    auto* connection = xcb_connect_to_fd(atoi(argv[1]), &auth);
    assert(connection && !xcb_connection_has_error(connection));
    exercise(connection);
    xcb_disconnect(connection);
}
