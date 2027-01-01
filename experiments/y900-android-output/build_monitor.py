"""Relink the pinned ARM64 build for negotiated modes and locked pointer input."""
import hashlib
from pathlib import Path
import shlex
import subprocess
import sys


CHANGES = {
    'output/Monitor.cpp': (
        'effe24356a003a36458bf31401d42a63a1974f6228660cf81a9d2a7d6fd0f26c',
        '        if (SIZE == rule.m_resolution)\n            return;',
        '''        if (m_name == "ANDROID-1" && m_output->preferredMode()) {
            rule.m_refreshRate = m_output->preferredMode()->refreshRate / 1000.f;
            rule.m_scale = SIZE.x >= 3840 ? 2.f : 1.6f;
        } else if (SIZE == rule.m_resolution)
            return;'''),
    'managers/input/InputManager.cpp': (
        '07de27ef0f4c9a5c3bf14f42c07af29574d428a7b02412f785f90db30b03125e',
        '    Pointer::mgr()->move(DELTA);',
        '''    const auto LOCKED = isLocked() && !g_layoutManager->dragController()->target();
    const auto SURF = LOCKED ? Desktop::View::CWLSurface::fromResource(Desktop::focusState()->surface()) : nullptr;
    const auto LOCK = SURF ? SURF->constraint() : nullptr;
    if (!LOCK || getMouseCoordsInternal() != LOCK->logicPositionHint())
        Pointer::mgr()->move(DELTA);'''),
}


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def build(base, out, library):
    original = base / 'Hyprland'
    if digest(original) != '74314f93afaedcbb7f01225521ae5b1b5d941c563089b23288b8708495066602':
        raise ValueError('expected pinned y900-idle Hyprland')
    commands = subprocess.check_output(['ninja', '-t', 'commands', 'Hyprland'], cwd=base, text=True).splitlines()
    link = shlex.split(commands[-1])
    if link[-2:] != ['-o', 'Hyprland']:
        raise ValueError('unexpected link recipe')
    link[-1] = str(out / 'Hyprland')
    subprocess.run(link, cwd=base, check=True)
    if digest(out / 'Hyprland') != digest(original):
        raise ValueError('cached object files differ from pinned binary')
    for path, (pin, old, new) in CHANGES.items():
        source = base / 'Hyprland-src/src' / path
        code = source.read_text()
        if digest(source) != pin or code.count(old) != 1:
            raise ValueError(f'unexpected source: {path}')
        name = 'obj/src_' + path.replace('/', '_') + '.o'
        compile_cmd, = [shlex.split(line) for line in commands if line.endswith(' -o ' + name)]
        if compile_cmd[-4:] != ['-c', str(source), '-o', name] or link.count(name) != 1:
            raise ValueError('unexpected compile recipe')
        modified = out / source.name
        obj = modified.with_suffix('.o')
        modified.write_text(code.replace(old, new))
        subprocess.run([*compile_cmd[:-4], '-iquote', source.parent, '-c', modified, '-o', obj], cwd=base, check=True)
        link[link.index(name)] = str(obj)
    link[link.index('-l:libaquamarine-y900-idle-01.so.13')] = str(out / library)
    subprocess.run(link, cwd=base, check=True)


if __name__ == '__main__':
    build(Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve(), sys.argv[3])
