"""Check probe_last_frame's two colors at the nested X11 output, not the Android screen."""
import ctypes as c
import os
import re
import signal
import sys
import time


def matches(pixel, expected):
    return all(abs(((pixel >> shift) & 255) - channel) < 12
               for shift, channel in zip((16, 8, 0), expected))


def verify(lines, sample):
    for marker, color in (('mapped: expect green', (0, 170, 119)),
                          ('frame.done=123 callback-only=120 size=1128x718: expect orange', (237, 119, 51))):
        if lines.readline().rstrip('\n') != marker:
            return False
        time.sleep(.45)
        if not matches(sample(), color):
            return False
    return not lines.read(1)


def check(display, lines):
    if not re.fullmatch(r':[2-9][0-9]', display):
        raise ValueError('expected the owned outer X11 display, e.g. :20')
    x = c.CDLL('libX11.so')
    ptr, integer, uint, word = c.c_void_p, c.c_int, c.c_uint, c.c_ulong

    def bind(name, result, *args):
        function = getattr(x, name)
        function.argtypes, function.restype = args, result
        return function

    connect = bind('XOpenDisplay', ptr, c.c_char_p)
    close = bind('XCloseDisplay', integer, ptr)
    root = bind('XDefaultRootWindow', word, ptr)
    width = bind('XDisplayWidth', integer, ptr, integer)
    height = bind('XDisplayHeight', integer, ptr, integer)
    image = bind('XGetImage', ptr, ptr, word, integer, integer, uint, uint, word, integer)
    pixel = bind('XGetPixel', word, ptr, integer, integer)
    destroy = bind('XDestroyImage', integer, ptr)
    connection = connect(display.encode())
    if not connection:
        raise ValueError('X11 unavailable')

    def sample():
        if (width(connection, 0), height(connection, 0)) != (1920, 1280):
            raise ValueError('expected 1920x1280')
        data = image(connection, root(connection), 850, 550, 1, 1, 0xffffffff, 2)
        if not data:
            raise ValueError('X11 readback unavailable')
        try:
            return pixel(data, 0, 0)
        finally:
            destroy(data)

    try:
        return verify(lines, sample)
    finally:
        close(connection)


if __name__ == '__main__':
    signal.alarm(25)
    if not check(os.environ.get('DISPLAY', ''), sys.stdin):
        sys.exit('probe incomplete or X11 color mismatch')
    print('X11 green -> orange confirmed')
