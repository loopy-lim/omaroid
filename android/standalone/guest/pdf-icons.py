import ctypes as c
import fcntl
import os
from pathlib import Path
import sys
import tempfile

sys.path.insert(0, '/run/ao')
from omarchy_remote_icons import DIRECTORY, cache_bytes


def render(root):
    svg = c.CDLL('librsvg-2.so.2')
    load = svg.rsvg_pixbuf_from_file_at_size
    load.argtypes = [c.c_char_p, c.c_int, c.c_int, c.c_void_p]
    load.restype = c.c_void_p
    pixels = svg.gdk_pixbuf_get_pixels_with_length
    pixels.argtypes = [c.c_void_p, c.POINTER(c.c_uint)]
    pixels.restype = c.c_void_p
    svg.g_object_unref.argtypes = [c.c_void_p]
    svg.g_object_unref.restype = None
    images = {}
    for path in sorted(root.glob('*/*/*.svg')):
        if not path.resolve().is_relative_to(root):
            raise ValueError(path)
        buf = load(bytes(path), 32, 32, None)
        if not buf:
            raise ValueError(path)
        try:
            length = c.c_uint()
            data = pixels(buf, c.byref(length))
            if not data or length.value != 4096:
                raise ValueError(path)
            rgba = c.string_at(data, length.value)
            symbolic = path.parent.parent.name == 'symbolic' or path.stem.endswith('-symbolic')
            if symbolic:
                mask = bytearray(4096)
                mask[3::4] = rgba[3::4]
                rgba = bytes(mask)
            images[path.stem] = (rgba, symbolic)
        finally:
            svg.g_object_unref(buf)
    return cache_bytes(images)


def write_theme(theme, source, name):
    data = render(source)
    (theme/DIRECTORY).mkdir(parents=True, exist_ok=True)
    (theme/'index.theme').write_text(f'[Icon Theme]\nName={name}\nDirectories={DIRECTORY}\n\n[{DIRECTORY}]\nSize=32\nType=Scalable\nMinSize=8\nMaxSize=256\n')
    (theme/'icon-theme.cache').write_bytes(data)


if len(sys.argv) == 2:
    theme = Path(sys.argv[1])/'usr/share/gimp/3.0/icons/Default'
    write_theme(theme, theme, 'Default')
    sys.exit(0)

icons = Path(os.environ['XDG_RUNTIME_DIR'])/'pdf/icons'
icons.mkdir(parents=True, exist_ok=True)
with (icons/'cache.lock').open('w') as lock, tempfile.TemporaryDirectory(dir=icons) as work:
    fcntl.flock(lock, fcntl.LOCK_EX)
    if (icons/'Adwaita/icon-theme.cache').is_file():
        sys.exit(0)
    theme = Path(work)/'Adwaita'
    write_theme(theme, Path('/usr/share/icons/Adwaita'), 'Adwaita')
    theme.rename(icons/'Adwaita')
