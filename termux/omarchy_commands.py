"""Native host and isolated guest environments for the owned desktop."""
import os
import hashlib
import json
from pathlib import Path
from omarchy_proot import directory, fingerprint, read_file, selection

CONTAINER = 'omaroid'
HYPR = '/opt/omarchy-android/hyprland'
AQUA = '/opt/omarchy-android/aquamarine'
MESA = '/opt/omarchy-android/mesa'
SOCKET = 'wayland-omaroid'
Y900_GUEST = '/run/omaroid-y900'
Y900_FILES = {
    'Hyprland': '74314f93afaedcbb7f01225521ae5b1b5d941c563089b23288b8708495066602',
    'libaquamarine-y900-idle-01.so.13': 'ff0759ce2033c1513983840e806331e7ca10c6103b8ad0901f5365075a3f2689',
    'hyprland.lua': '4f0a5d15b2cae6cab61a7269e19e5df17b8764d154010fffad0e8fa8361b2621',
}
# Bound into the guest as /run/user/1000/omaroid-hyprland (runtime.short).
WATCHDOG = (
    '#!/bin/bash\n'
    '# Omaroid lifecycle wrapper: drained watchdog fd so Hyprland skips the\n'
    '# "launched without start-hyprland" WARN. Omaroid supervise remains the owner.\n'
    'set -euo pipefail\n'
    'exec 3> >(while IFS= read -r _; do :; done)\n'
)
HYPRLAND_WRAPPER = WATCHDOG + f'exec {HYPR}/bin/Hyprland --watchdog-fd 3 "$@"\n'
Y900_WRAPPER = WATCHDOG + f'exec {Y900_GUEST}/Hyprland --watchdog-fd 3 "$@"\n'


SCALES = ('1', '1.25', '1.5', '1.67', '1.75', '2', '2.5')
APP_COMMANDS = {
    'omaroid-vscode': '''unset ELECTRON_RUN_AS_NODE VSCODE_IPC_HOOK_CLI
if [ -z "${ELECTRON_DISABLE_SANDBOX+x}" ] && [ -f /etc/profile.d/electron.sh ] &&
    grep -Fxq 'export ELECTRON_DISABLE_SANDBOX=1' /etc/profile.d/electron.sh; then
    export ELECTRON_DISABLE_SANDBOX=1
fi
exec /usr/local/bin/code --disable-dev-shm-usage "$@"
''',
    'omaroid-launch-webapp': '''case ${1-} in
  https://*|http://*) url=$1; shift ;;
  *) echo 'Expected an HTTP(S) web app URL' >&2; exit 2 ;;
esac
exec chromium --ozone-platform=wayland --ozone-platform-hint=wayland --disable-dev-shm-usage --app="$url" "$@"
''',
    'omarchy-remote': '''mode=${1-}
[ "$#" -ge 2 ] || { echo 'Usage: omarchy-remote ssh|wayland [options] host [command]' >&2; exit 2; }
shift
case $mode in
  ssh) exec ssh "$@" ;;
  wayland)
    if [ "${1-}" = --no-gpu ]; then shift; exec waypipe --no-gpu ssh "$@"; fi
    exec waypipe ssh "$@" ;;
  *) exit 2 ;;
esac
''',
}


def prepare_apps(session, short):
    (short / 'app-tmp').mkdir(mode=0o700)
    folder = session / 'bin'
    folder.mkdir(mode=0o700)
    for name, body in APP_COMMANDS.items():
        with os.fdopen(os.open(folder / name, os.O_CREAT | os.O_EXCL | os.O_WRONLY | os.O_NOFOLLOW, 0o700), 'w') as out:
            out.write('#!/bin/sh\nset -eu\n' + body)
    applications = folder / 'applications'
    applications.mkdir(mode=0o700)
    for name, url in (('Notion', 'https://www.notion.so/'), ('Figma', 'https://www.figma.com/files')):
        with (applications / f'{name}.desktop').open('x') as out:
            out.write(f'[Desktop Entry]\nType=Application\nName={name}\nTerminal=false\n'
                      f'Exec=omaroid-launch-webapp {url}\nIcon=web-browser\nCategories=Office;\n')


def display_scale(root):
    path = root / 'display-scale.json'
    if not os.path.lexists(path):
        return '1.75'
    record = json.loads(read_file(None, path, 0o600, 1024))
    if not isinstance(record, dict) or set(record) != {'schema', 'scale'} or type(record['schema']) is not int \
            or record['schema'] != 1 or record['scale'] not in SCALES:
        raise ValueError('display-scale-invalid')
    return record['scale']


def graphics_profile(root):
    path = root / 'graphics-profile.json'
    if not os.path.lexists(path):
        return 'stock'
    try:
        record = json.loads(read_file(None, path, 0o600, 1024))
    except (OSError, ValueError) as error:
        raise ValueError('graphics-profile-invalid') from error
    if not isinstance(record, dict) or set(record) != {'schema', 'profile'} \
            or type(record['schema']) is not int or record['schema'] != 1 \
            or record['profile'] not in ('stock', 'y900-idle'):
        raise ValueError('graphics-profile-invalid')
    return record['profile']


def verified_y900(root):
    path = root / 'graphics-y900'
    if os.path.lexists(root / 'graphics-ahb/selection.json'):
        raise ValueError('graphics-profile-conflict')
    try:
        fd = directory(path)
        try:
            before = fingerprint(os.fstat(fd))
            if set(os.listdir(fd)) != set(Y900_FILES):
                raise ValueError('inventory')
            for name, expected in Y900_FILES.items():
                data = read_file(fd, name, 0o700 if name == 'Hyprland' else 0o600, 32 * 1024 * 1024)
                if hashlib.sha256(data).hexdigest() != expected:
                    raise ValueError('digest')
            if fingerprint(path.lstat()) != before:
                raise ValueError('directory-changed')
        finally:
            os.close(fd)
    except (OSError, ValueError) as error:
        raise ValueError('graphics-y900-integrity') from error
    return path


def ensure_hyprland_wrapper(runtime, idle=False):
    """Publish the watchdog wrapper into the bound runtime dir; no guest /opt install."""
    path = Path(runtime.short) / 'omaroid-hyprland'
    data = (Y900_WRAPPER if idle else HYPRLAND_WRAPPER).encode()
    if path.is_symlink():
        raise ValueError('hyprland-wrapper-owner')
    if path.exists():
        row = path.lstat()
        if not path.is_file() or row.st_uid != os.getuid() or row.st_mode & 0o022:
            raise ValueError('hyprland-wrapper-owner')
        if path.read_bytes() == data:
            return '/run/user/1000/omaroid-hyprland'
    temporary = path.with_name('.omaroid-hyprland.' + os.urandom(4).hex())
    temporary.write_bytes(data)
    temporary.chmod(0o700)
    os.replace(temporary, path)
    return '/run/user/1000/omaroid-hyprland'


def display_refresh(root):
    """Use a device-tested cadence, keeping other installations at 60 Hz."""
    path = root / 'display-refresh.json'
    if not path.exists():
        return '60000'
    row = path.lstat()
    if path.is_symlink() or not path.is_file() or row.st_uid != os.getuid() or row.st_mode & 0o022:
        raise ValueError('display-refresh-owner')
    value = json.loads(path.read_text())
    refresh = value.get('refreshMhz')
    if value.get('schema') != 1 or type(refresh) is not int or refresh not in (60000, 90000, 120000, 144000):
        raise ValueError('display-refresh-value')
    return str(refresh)


def native_graphics(root, env):
    """Select the explicitly installed, digest-checked native AHB transport."""
    directory = root / 'graphics-ahb'
    manifest = directory / 'selection.json'
    if not manifest.exists():
        return
    value = json.loads(manifest.read_text())
    if value.get('schema') != 1:
        raise ValueError('native-graphics-schema')
    for name in ('libvulkan_freedreno.so', 'icd.json'):
        path = directory / name
        if path.is_symlink() or not path.is_file() or path.stat().st_uid != os.getuid() \
                or path.stat().st_mode & 0o022 \
                or hashlib.sha256(path.read_bytes()).hexdigest() != value.get('sha256', {}).get(name):
            raise ValueError('native-graphics-integrity')
    icd = json.loads((directory / 'icd.json').read_text())
    if icd['ICD']['library_path'] != str(directory / 'libvulkan_freedreno.so'):
        raise ValueError('native-graphics-icd')
    env.update(VK_ICD_FILENAMES=str(directory / 'icd.json'), LOOPY_X11_AHB='1',
               LD_PRELOAD='/system/lib64/libbinder_ndk.so:/system/lib64/libnativewindow.so')


def environment(home, prefix, host):
    env = os.environ.copy()
    for key in ('DISPLAY', 'WAYLAND_DISPLAY', 'XDG_RUNTIME_DIR', 'DBUS_SESSION_BUS_ADDRESS',
                'DBUS_STARTER_ADDRESS', 'XAUTHORITY', 'TERMUX_X11_XSTARTUP', 'I3SOCK',
                'LIBGL_ALWAYS_SOFTWARE', 'MESA_LOADER_DRIVER_OVERRIDE', 'GALLIUM_DRIVER',
                'VK_DRIVER_FILES', 'VK_ICD_FILENAMES', 'VTEST_SOCKET_NAME', 'LD_LIBRARY_PATH',
                'LD_PRELOAD', 'LOOPY_X11_AHB', 'MESA_VK_WSI_PRESENT_MODE', 'vblank_mode',
                'PULSE_SERVER', 'PULSE_COOKIE', 'PULSE_SINK', 'PULSE_SOURCE',
                'PULSE_RUNTIME_PATH', 'PULSE_STATE_PATH', 'PD_PROOT_BIN', 'PROOT_LOADER', 'PROOT_EXITKILL', 'PROOT_TMP_DIR'):
        env.pop(key, None)
    env.update(HOME=str(home), PREFIX=str(prefix), TERMUX__HOME=str(home),
                    TERMUX__PREFIX=str(prefix), PATH=f'{prefix}/bin:/system/bin',
                    TMPDIR=str(prefix / 'tmp'), PROOT_TMP_DIR=str(prefix / 'tmp'), LANG='C.UTF-8', LC_ALL='C.UTF-8',
                    LD_LIBRARY_PATH=f'{host}/lib/weston:{host}/lib:{prefix}/lib')
    return env


def commands(runtime, value):
    display, token = value['display'], value['token']
    refresh = value.get('requestedRefreshMhz')
    if refresh is None:  # Compatibility for older session records and direct callers.
        refresh = int(display_refresh(runtime.root))
    if type(refresh) is not int or refresh not in (60000, 90000, 120000, 144000):
        raise ValueError('session-refresh-value')
    refresh = str(refresh)
    width, height = str(value.get('width', 2560)), str(value.get('height', 1706))
    native = dict(runtime.env, DISPLAY=display, XDG_RUNTIME_DIR=str(runtime.short),
                  MESA_LOADER_DRIVER_OVERRIDE='zink', GALLIUM_DRIVER='zink',
                  VK_ICD_FILENAMES=str(runtime.prefix / 'share/vulkan/icd.d/freedreno_icd.aarch64.json'),
                  WESTON_X11_REFRESH_MHZ=refresh)
    native_graphics(runtime.root, native)
    native['WESTON_MODULE_MAP'] = ';'.join((
        f'x11-backend.so={runtime.root}/weston/x11-backend.so',
        f'gl-renderer.so={runtime.host}/lib/libweston-14/gl-renderer.so',
        f'kiosk-shell.so={runtime.host}/lib/weston/kiosk-shell.so'))
    scale = value.get('requestedScale', '1.75')
    if scale not in SCALES:
        raise ValueError('display-scale-invalid')
    guest = {'XDG_RUNTIME_DIR': '/run/user/1000', 'TMPDIR': '/run/omaroid-tmp', 'WAYLAND_DISPLAY': SOCKET,
             'TMUX_TMPDIR': '/run/omaroid-tmp', 'TMP': '/run/omaroid-tmp', 'TEMP': '/run/omaroid-tmp',
             'PROOT_TMP_DIR': str(runtime.prefix / 'tmp'),
             'PULSE_SERVER': 'unix:/run/user/1000/pulse/native',
             'PULSE_COOKIE': '/run/user/1000/pulse/cookie',
             'XDG_SESSION_TYPE': 'wayland', 'XDG_CURRENT_DESKTOP': 'Hyprland',
             'XDG_SESSION_DESKTOP': 'Hyprland', 'LANG': 'C.UTF-8', 'LC_ALL': 'C.UTF-8',
             'OMARCHY_PROOT': '1', 'OMARCHY_GPU_MODE': 'kgsl', 'OMARCHY_UNLIMITED_PROCS': '1',
             'OMARCHY_OUTPUT_WIDTH': width, 'OMARCHY_OUTPUT_HEIGHT': height,
             'OMARCHY_REFRESH_MHZ': refresh, 'OMARCHY_SCALE': scale,
             'OMARCHY_KEYBOARD_LAYOUT': 'us', 'NO_AT_BRIDGE': '1', 'QT_ACCESSIBILITY': '0',
             'GTK_A11Y': 'none', 'XCURSOR_THEME': 'Adwaita', 'XCURSOR_SIZE': '48',
             'HYPRCURSOR_SIZE': '48', 'XWAYLAND_NO_GLAMOR': '1',
             'MESA_LOADER_DRIVER_OVERRIDE': 'kgsl', 'LIBGL_DRIVERS_PATH': f'{MESA}/root/usr/lib/dri',
             'VK_ICD_FILENAMES': f'{MESA}/freedreno_icd.json',
             'LD_LIBRARY_PATH': f'{MESA}/root/usr/lib:{AQUA}/lib', 'FD_KGSL_ENABLE_DMABUF': '1',
             # Loopy 2026-10-20: mailbox present removes vsync-aligned acquire stalls in
             # ANGLE/Vulkan clients (YouTube 1080p60 presented 28->52.5fps, measured on Y900).
             'MESA_VK_WSI_PRESENT_MODE': 'mailbox',
             'AQ_NO_KMS_REQUIREMENT': '1', 'AQ_SHM_ONLY': '1', 'AQ_ANDROID_DMABUF_HEAP': '0',
             'AQ_ANDROID_DMABUF_GLFINISH': '0', 'AQ_ANDROID_DMABUF_VULKAN': '0',
             'AQ_WAYLAND_REFRESH_MHZ': refresh, 'HYPRLAND_ANDROID_DMABUF': '1',
             'HYPRLAND_SHM_GLFINISH': '0', 'HYPRLAND_SHM_DAMAGE': '1', 'HYPRLAND_SHM_PROFILE': '0',
             'HYPRLAND_GL_DMABUF_EXPORT': '1', 'AQ_NO_MODIFIERS': '1',
             'HYPRLAND_EGL_NO_MODIFIERS': '1', 'HYPRLAND_EGL_SURFACELESS': '1',
             'HYPRLAND_NO_SD_NOTIFY': '1', 'HYPRLAND_NO_SD_VARS': '1', 'HYPRLAND_NO_RT': '1',
             'QT_QPA_PLATFORM': 'wayland', 'GDK_BACKEND': 'wayland', 'SDL_VIDEODRIVER': 'wayland',
             'OMARCHY_PATH': '/usr/share/omarchy',
             'PATH': f'{HYPR}/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/run/omaroid-bin',
             'XDG_DATA_DIRS': f'{HYPR}/share:/usr/local/share:/usr/share:/run/omaroid-bin'}
    proot = [str(runtime.prefix / 'bin/proot-distro'), 'login', '--isolated',
             '--bind', f'{runtime.short}:/run/user/1000', '--bind',
             f'{runtime.short}/app-tmp:/run/omaroid-tmp', '--bind',
             f'{runtime.root}/sessions/{token}/bin:/run/omaroid-bin', '--bind',
             f'{runtime.root}/sessions/{token}/pci-devices:/proc/bus/pci/devices', '--bind',
             f'{runtime.short}/pulse/omarchy_audio_guest.py:/usr/local/lib/loopy-omarchy/omarchy_audio_guest.py',
             '--user', 'omarchy']
    profile = value.get('graphicsProfile', 'stock')
    if profile not in ('stock', 'y900-idle'):
        raise ValueError('graphics-profile-invalid')
    idle = profile == 'y900-idle'
    config = '/home/omarchy/.config/hypr/hyprland.lua'
    if idle:
        bundle = verified_y900(runtime.root)
        proot.extend(('--bind', f'{bundle}:{Y900_GUEST}'))
        guest['LD_LIBRARY_PATH'] = f"{Y900_GUEST}:{guest['LD_LIBRARY_PATH']}"
        config = f'{Y900_GUEST}/hyprland.lua'
    guard = selection(runtime.root)
    if 'prootExitKillRequested' in value and (type(value['prootExitKillRequested']) is not bool
            or value['prootExitKillRequested'] != (guard is not None)):
        raise ValueError('proot-guard-session-changed')
    proot_env = dict(runtime.env)
    if guard is not None:
        proot_env['PD_PROOT_BIN'] = str(guard / 'proot')
        guest.update(PROOT_EXITKILL='1', PROOT_LOADER=str(guard / 'loader'))
    for key, val in guest.items():
        proot.extend(('-e', f'{key}={val}'))
    wrapper = ensure_hyprland_wrapper(runtime, idle)
    proot.extend((CONTAINER, '--', 'dbus-run-session',
                  '--config-file=/home/omarchy/.config/omarchy/proot-session-bus.conf', '--',
                  wrapper, '--config', config))
    return [([str(runtime.prefix / 'bin/termux-x11'), display, '-nolisten', 'tcp'], runtime.env),
            ([str(runtime.host / 'bin/weston'), '-B', 'x11', '--renderer=gl', '--shell=kiosk',
              f'--socket={SOCKET}', f'--width={width}', f'--height={height}', '--scale=1', '--idle-time=0'], native),
            (proot, proot_env)]
