#pragma once
#ifdef NDEBUG
#error This probe needs assertions enabled
#endif
#include <wayland-server.h>
#include <atomic>
#include <cassert>

using R = wl_resource;
using C = wl_client;

extern std::atomic<int> attachments, presented, damageRequests, lastWidth, lastHeight;
inline void destroy(C *, R *r) { wl_resource_destroy(r); }
wl_display *createServer();
