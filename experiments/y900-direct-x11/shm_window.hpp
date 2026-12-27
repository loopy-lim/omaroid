#pragma once

#include <aquamarine/allocator/SHM.hpp>
#include <xcb/shm.h>
#include <array>
#include <optional>

namespace DirectX11 {
using Buffer = Hyprutils::Memory::CSharedPointer<Aquamarine::IBuffer>;

struct Damage {
    int x, y, width, height;
};

class ShmWindow {
  public:
    ShmWindow(xcb_connection_t* connection, int width, int height);
    ~ShmWindow();
    ShmWindow(const ShmWindow&) = delete;
    ShmWindow& operator=(const ShmWindow&) = delete;

    xcb_window_t id() const { return window; }
    bool accepts(const Aquamarine::SSHMAttrs& attrs) const;
    bool present(const Buffer& buffer, Damage damage);
    bool complete(const xcb_generic_event_t& event);

  private:
    struct Slot {
        Buffer buffer;
        xcb_shm_seg_t segment = XCB_NONE;
        std::optional<unsigned> sequence;
        void release();
    };

    Slot* import(const Buffer& buffer, int fd);
    xcb_connection_t* connection;
    const int width, height;
    const xcb_query_extension_reply_t* shm;
    xcb_window_t window;
    xcb_gcontext_t gc;
    std::array<Slot, 2> slots;
};
}
