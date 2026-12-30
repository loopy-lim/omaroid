import ipaddress
import os
import re
import select
import socket


def public_endpoint(request):
    match = re.fullmatch(rb'CONNECT ([A-Za-z0-9.-]{1,253}):443 HTTP/1\.[01]', request)
    if not match:
        return None
    host = match[1].decode('ascii')
    for _, _, _, _, endpoint in socket.getaddrinfo(host, 443, socket.AF_INET, socket.SOCK_STREAM):
        address = ipaddress.IPv4Address(endpoint[0])
        if address.is_global and not address.is_multicast and not address.is_reserved:
            return endpoint
    return None


def connect():
    data = b''
    while b'\r\n\r\n' not in data:
        if len(data) >= 16384 or not select.select([0], [], [], 10)[0]:
            return
        chunk = os.read(0, 4096)
        if not chunk:
            return
        data += chunk
    headers, pending = data.split(b'\r\n\r\n', 1)
    endpoint = public_endpoint(headers.split(b'\r\n', 1)[0])
    if endpoint is None:
        os.write(1, b'HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n')
        return
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as remote:
        remote.settimeout(15)
        remote.connect(endpoint)
        os.write(1, b'HTTP/1.1 200 Connection established\r\n\r\n')
        remote.sendall(pending)
        while ready := select.select([0, remote], [], [], 90)[0]:
            if 0 in ready:
                chunk = os.read(0, 65536)
                if not chunk:
                    return
                remote.sendall(chunk)
            if remote in ready:
                chunk = memoryview(remote.recv(65536))
                if not chunk:
                    return
                while chunk:
                    chunk = chunk[os.write(1, chunk):]


if __name__ == '__main__':
    try:
        connect()
    except OSError:
        raise SystemExit(1)
