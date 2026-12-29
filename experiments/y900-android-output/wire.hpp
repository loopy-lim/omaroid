#pragma once
#include <array>
#include <cstddef>
#include <fcntl.h>
#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

namespace bridge {
constexpr uint32_t version = 0x4f4d4107, slots = 3;
struct Hello {
    uint32_t magic, width, height, stride, refresh;
};
struct Damage {
    int32_t x1, y1, x2, y2;
};
struct Frame {
    uint32_t seq, slot, submitted = 0, acquire = 0;
    Damage damage{};
};
enum Kind : int32_t { warp = 1, button, key, wheel, reset, relative, touchDown, touchMove, touchUp, text, externalWarp, touchCancel };
constexpr size_t textLimit = 2048;
struct Input {
    int32_t kind, a, b;
};
struct Fd {
    int n = -1;
    Fd() = default;
    Fd(const Fd&) = delete;
    ~Fd() { clear(); }
    void clear() {
        if (n >= 0) close(n);
        n = -1;
    }
};
inline socklen_t address(sockaddr_un& addr, uid_t host, uint32_t instance) {
    addr.sun_family = AF_UNIX;
    int len = snprintf(addr.sun_path + 1, sizeof(addr.sun_path) - 1, "omaroid.surface.%u.%u", host, instance);
    return offsetof(sockaddr_un, sun_path) + 1 + len;
}
inline bool peer(int fd, uid_t expected) {
    ucred cred{};
    socklen_t size = sizeof(cred);
    timeval timeout{3, 0};
    if (getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &cred, &size) || size != sizeof(cred) || cred.uid != expected) {
        fprintf(stderr, "Surface peer rejected uid=%u expected=%u\n", cred.uid, expected);
        return false;
    }
    return !setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout)) && !setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout));
}
using Rights = std::array<int, slots + 1>;
template<class Packet, size_t Count>
inline bool transfer(int fd, Packet& packet, std::array<int, Count>& rights, bool sending, bool optional = false) {
    alignas(cmsghdr) char ancillary[CMSG_SPACE(sizeof(rights))]{};
    iovec data{&packet, sizeof(packet)};
    msghdr msg{};
    msg.msg_iov = &data;
    msg.msg_iovlen = 1;
    msg.msg_control = ancillary;
    msg.msg_controllen = sizeof(ancillary);
    if (sending) {
        auto c = CMSG_FIRSTHDR(&msg);
        c->cmsg_len = CMSG_LEN(sizeof(rights));
        c->cmsg_level = SOL_SOCKET;
        c->cmsg_type = SCM_RIGHTS;
        memcpy(CMSG_DATA(c), rights.data(), sizeof(rights));
        return sendmsg(fd, &msg, MSG_NOSIGNAL | MSG_DONTWAIT) == sizeof(packet);
    }
    ssize_t count = recvmsg(fd, &msg, MSG_CMSG_CLOEXEC | MSG_DONTWAIT);
    if (count < 0) return false;
    auto c = CMSG_FIRSTHDR(&msg);
    bool valid = count == sizeof(packet) && !(msg.msg_flags & (MSG_TRUNC | MSG_CTRUNC));
    if (!c) return optional && valid;
    if (c->cmsg_level != SOL_SOCKET || c->cmsg_type != SCM_RIGHTS) return false;
    auto bytes = c->cmsg_len - CMSG_LEN(0);
    if (valid && bytes == sizeof(rights)) {
        memcpy(rights.data(), CMSG_DATA(c), bytes);
        return true;
    }
    for (size_t i = 0; i < bytes / sizeof(int); ++i) {
        int extra;
        memcpy(&extra, CMSG_DATA(c) + sizeof(int) * i, sizeof(int));
        close(extra);
    }
    return false;
}
inline bool exchange(int fd, Hello& hello, Rights& rights, bool sending) {
    return transfer(fd, hello, rights, sending);
}
}
