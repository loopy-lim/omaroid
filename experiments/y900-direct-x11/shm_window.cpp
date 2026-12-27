#include "shm_window.hpp"

#include <bit>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <stdexcept>
#include <sys/stat.h>

namespace DirectX11 {
namespace {
void check(xcb_connection_t* connection, xcb_void_cookie_t cookie) {
    if (auto* error = xcb_request_check(connection, cookie)) {
        const int code = error->error_code;
        free(error);
        throw std::runtime_error("X11 request error " + std::to_string(code));
    }
    if (xcb_connection_has_error(connection))
        throw std::runtime_error("X11 connection lost");
}

bool xrgb(const xcb_setup_t* setup, const xcb_screen_t* screen) {
    if (std::endian::native != std::endian::little || setup->image_byte_order != XCB_IMAGE_ORDER_LSB_FIRST ||
        screen->root_depth != 24)
        return false;
    bool packed = false;
    for (auto f = xcb_setup_pixmap_formats_iterator(setup); f.rem; xcb_format_next(&f))
        if (f.data->depth == 24 && f.data->bits_per_pixel == 32 && f.data->scanline_pad == 32)
            packed = true;
    for (auto d = xcb_screen_allowed_depths_iterator(screen); d.rem; xcb_depth_next(&d)) {
        for (auto v = xcb_depth_visuals_iterator(d.data); v.rem; xcb_visualtype_next(&v)) {
            if (v.data->visual_id == screen->root_visual)
                return packed && v.data->_class == XCB_VISUAL_CLASS_TRUE_COLOR && v.data->red_mask == 0xff0000 &&
                       v.data->green_mask == 0xff00 && v.data->blue_mask == 0xff;
        }
    }
    return false;
}
}

ShmWindow::ShmWindow(xcb_connection_t* c, int w, int h) : connection(c), width(w), height(h) {
    if (!c || xcb_connection_has_error(c) || w <= 0 || h <= 0 || w > INT16_MAX || h > INT16_MAX)
        throw std::invalid_argument("invalid X11 target");
    const auto* setup = xcb_get_setup(c);
    auto screens = xcb_setup_roots_iterator(setup);
    const auto* screen = screens.data;
    if (!screens.rem || w > screen->width_in_pixels || h > screen->height_in_pixels || !xrgb(setup, screen))
        throw std::runtime_error("need a visible XRGB8888 target");

    shm = xcb_get_extension_data(c, &xcb_shm_id);
    if (!shm || !shm->present)
        throw std::runtime_error("no MIT-SHM");
    auto* version = xcb_shm_query_version_reply(c, xcb_shm_query_version(c), nullptr);
    const bool attachFd = version && version->major_version == 1 && version->minor_version >= 2;
    free(version);
    if (!attachFd)
        throw std::runtime_error("need MIT-SHM 1.2");

    window = xcb_generate_id(c);
    gc = xcb_generate_id(c);
    check(c, xcb_create_window_checked(c, 24, window, screen->root, 0, 0, w, h, 0, XCB_WINDOW_CLASS_INPUT_OUTPUT,
                                       screen->root_visual, 0, nullptr));
    try {
        check(c, xcb_map_window_checked(c, window));
        check(c, xcb_create_gc_checked(c, gc, window, 0, nullptr));
    } catch (...) {
        xcb_destroy_window(c, window);
        throw;
    }
}

ShmWindow::~ShmWindow() {
    for (auto& slot : slots) {
        if (slot.segment)
            xcb_shm_detach(connection, slot.segment);
        if (slot.sequence)
            slot.release();
    }
    xcb_free_gc(connection, gc);
    xcb_destroy_window(connection, window);
    xcb_flush(connection);
}

bool ShmWindow::accepts(const Aquamarine::SSHMAttrs& attrs) const {
    struct stat info {};
    return attrs.success && attrs.format == DRM_FORMAT_XRGB8888 && attrs.size.x == width && attrs.size.y == height &&
           attrs.stride == width * 4 && attrs.offset == 0 && fstat(attrs.fd, &info) == 0 && S_ISREG(info.st_mode) &&
           info.st_size == static_cast<off_t>(attrs.stride) * height;
}

ShmWindow::Slot* ShmWindow::import(const Buffer& buffer, int fd) {
    Slot* available = nullptr;
    for (auto& slot : slots) {
        if (slot.buffer == buffer)
            return &slot;
        if (!slot.sequence && (!available || !slot.buffer))
            available = &slot;
    }
    if (!available)
        return nullptr;
    const auto segment = xcb_generate_id(connection);
    const int copy = fcntl(fd, F_DUPFD_CLOEXEC, 0);
    if (copy < 0)
        return nullptr;
    check(connection, xcb_shm_attach_fd_checked(connection, segment, copy, true));
    if (available->segment)
        xcb_shm_detach(connection, available->segment);
    available->segment = segment;
    available->buffer = buffer;
    return available;
}

bool ShmWindow::present(const Buffer& buffer, Damage d) {
    if (!buffer || !dynamic_cast<Aquamarine::CSHMBuffer*>(buffer.get()) || !buffer->good() || buffer->locked() ||
        buffer->lockedByBackend || buffer->presentationDMABUF().success || d.x < 0 || d.y < 0 || d.width <= 0 ||
        d.height <= 0 || d.x > width - d.width || d.y > height - d.height)
        return false;
    const auto attrs = buffer->shm();
    if (!accepts(attrs) || buffer->size != attrs.size)
        return false;
    if (const int fence = buffer->takePresentationAcquireFence(); fence >= 0) {
        buffer->setPresentationAcquireFence(fence);
        return false;
    }
    auto* slot = import(buffer, attrs.fd);
    if (!slot || slot->sequence)
        return false;
    buffer->lock();
    buffer->lockedByBackend = true;
    auto cookie = xcb_shm_put_image_checked(connection, window, gc, width, height, d.x, d.y, d.width, d.height,
                                             d.x, d.y, 24, XCB_IMAGE_FORMAT_Z_PIXMAP, true, slot->segment, 0);
    slot->sequence = cookie.sequence;
    try {
        check(connection, cookie);
    } catch (...) {
        slot->release();
        throw;
    }
    return true;
}

void ShmWindow::Slot::release() {
    sequence.reset();
    buffer->lockedByBackend = false;
    buffer->unlock();
}

bool ShmWindow::complete(const xcb_generic_event_t& event) {
    if (event.response_type != shm->first_event + XCB_SHM_COMPLETION)
        return false;
    xcb_shm_completion_event_t done;
    std::memcpy(&done, &event, sizeof(done));
    if (done.drawable != window || done.major_event != shm->major_opcode || done.minor_event != XCB_SHM_PUT_IMAGE ||
        done.offset != 0)
        return false;
    for (auto& slot : slots) {
        if (slot.segment == done.shmseg && slot.sequence == event.full_sequence) {
            slot.release();
            return true;
        }
    }
    return false;
}
}
