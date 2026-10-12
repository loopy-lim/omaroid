"""Original LibreOffice GUI witness in the owned product compositor's PRoot tree."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
import zipfile

sys.path.insert(0, '/usr/share/loopy/omarchy-bridge')
from hyprland_actions import Hyprland

folder = Path(sys.argv[1])
assert folder.parent == Path('/run/loopy') and re.fullmatch(r'writer-[0-9]{2}', folder.name)
menu_launch = len(sys.argv) > 2 and sys.argv[2] in {'menu', 'menu-cold', 'menu-render', 'menu-render-cold'}
cold_menu = menu_launch and sys.argv[2].endswith('cold')
render_probe = menu_launch and sys.argv[2].startswith('menu-render')
report = {'uid': os.getuid(), 'physical_device': False, 'app': 'original LibreOffice Writer',
          'keyboard_source': 'synthetic Android KeyEvent', 'mouse_source': 'synthetic Android mouse'}
WITNESS = 'OMARCHY_WRITER_ANDROID_INPUT_OK'
ns = {'text': 'urn:oasis:names:tc:opendocument:xmlns:text:1.0'}

def publish(name, record):
    target = folder / name
    temporary = target.with_suffix('.new')
    temporary.write_text(json.dumps(record, indent=2))
    temporary.rename(target)


def paragraphs():
    with zipfile.ZipFile(folder / 'public-input.odt') as doc:
        tree = ET.fromstring(doc.read('content.xml'))
        return [''.join(p.itertext()) for p in tree.findall('.//text:p', ns)]


def first_run_notices():
    home = Path.home()
    markers = home / '.local/state/loopy/omarchy-first-run-notices'
    result = {'markers': {}, 'welcome_popup_files': [],
              'first_run_user_complete': (home / '.local/state/omarchy/done/first-run-user').exists()}
    for name in ['welcome', 'wifi', 'update']:
        path = markers / (name + '.done')
        if path.is_file(): result['markers'][name] = path.read_text()
    for path in (home / '.local/state/omarchy/notifications').glob('*.json'):
        try:
            if path.stat().st_size > 65536: raise AssertionError('Unexpected public notification size')
            data = json.loads(path.read_text())
        except FileNotFoundError:
            continue  # The original dismiss queue can archive an entry between enumeration and read.
        if data.get('summary') == 'Learn Keybindings':
            result['welcome_popup_files'].append(path.name)
    result['welcome_popup_files'].sort()
    return result


process = None
try:
    with zipfile.ZipFile(folder / 'public-input.odt', 'x') as doc:
        doc.writestr('mimetype', 'application/vnd.oasis.opendocument.text')
        doc.writestr('content.xml', '''<?xml version="1.0" encoding="UTF-8"?>
<office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
 xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" office:version="1.2">
 <office:body><office:text><text:p>OWNED_PUBLIC_WRITER_INPUT</text:p></office:text></office:body>
</office:document-content>''')
        doc.writestr('META-INF/manifest.xml', '''<?xml version="1.0" encoding="UTF-8"?>
<manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.2">
 <manifest:file-entry manifest:full-path="/" manifest:media-type="application/vnd.oasis.opendocument.text"/>
 <manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/>
</manifest:manifest>''')
    report['proc_checks'] = []
    for path in ['/proc/version', '/proc/self/status', '/proc/self/maps']:
        check = {'path': path}
        try: check.update(stat_ok=True, mode=Path(path).stat().st_mode)
        except OSError as error: check.update(stat_ok=False, errno=error.errno)
        report['proc_checks'].append(check)
    before = paragraphs()
    control = Path(os.environ['XDG_RUNTIME_DIR']) / 'hypr' / os.environ['HYPRLAND_INSTANCE_SIGNATURE'] / '.socket.sock'
    compositor = Hyprland(control)
    report['before_paragraphs'] = before
    report['executable_sha256'] = hashlib.sha256(Path('/usr/lib/libreoffice/program/soffice.bin').read_bytes()).hexdigest()
    command = ['/usr/share/loopy/omarchy-bridge/loopy-app-launch', '--', '/usr/bin/gtk-launch', 'libreoffice-writer.desktop', str(folder / 'public-input.odt')]
    environment = dict(os.environ)
    assert environment.get('SAL_USE_VCLPLUGIN') == 'qt6', 'Ordinary Omarchy session must supply the verified backend'
    report['launch_style'] = 'Android session exec adapter and genuine installed desktop entry; inherited product environment'
    report['inherited_backend'] = {key: environment.get(key) for key in ('SAL_USE_VCLPLUGIN', 'QT_QPA_PLATFORM')}
    if menu_launch:
        if cold_menu:
            check = subprocess.run(['/usr/bin/bash', '/usr/share/omarchy/bin/omarchy-shell', 'shell', 'listPlugins'],
                                   capture_output=True, text=True, timeout=5)
            plugins = json.loads(check.stdout) if check.returncode == 0 else None
            assert isinstance(plugins, list), 'Cold comparison requires original shell IPC already accepting requests'
            ids = [item['id'] for item in plugins]
            publish('shell-before-shortcut.json', {'plugin_ids': ids, 'exit': check.returncode, 'monotonic': time.monotonic()})
            assert 'omarchy.menu' not in ids, 'Cold comparison must precede original menu registration'
            report['menu_precondition'] = 'One original listPlugins observation before the only shortcut; omarchy.menu absent'
        else:
            ready_started = time.monotonic()
            deadline = ready_started + 60
            attempts = []
            while time.monotonic() < deadline:
                try:
                    check = subprocess.run(['/usr/bin/bash', '/usr/share/omarchy/bin/omarchy-shell', 'shell', 'listPlugins'],
                                           capture_output=True, text=True, timeout=5)
                    plugins = json.loads(check.stdout) if check.returncode == 0 else []
                    ids = [item['id'] for item in plugins] if isinstance(plugins, list) else []
                    attempts.append({'exit': check.returncode, 'plugin_count': len(ids)})
                    if 'omarchy.menu' in ids:
                        publish('shell-ready.json', {'plugin_ids': ids, 'attempts': attempts,
                            'wait_ms': round((time.monotonic()-ready_started)*1000)})
                        break
                except (ValueError, subprocess.TimeoutExpired): attempts.append({'query_failed': True})
                time.sleep(1)
            else: raise AssertionError('Original menu plugin did not register before the readiness comparison')
            report['menu_precondition'] = 'Original read-only listPlugins confirms omarchy.menu before shortcut'
        report['launch_style'] = 'Synthetic Alt+Space, original Apps search and Enter; no guest app launch command'
        publish('menu-ready.json', report)
        requested_at = time.monotonic()
        first_geometry = None
        deadline = time.monotonic() + 60
        while time.monotonic() < deadline:
            layers = json.loads(compositor._request('j/layers'))
            visible = [layer for monitor in layers.values() for group in monitor.get('levels', {}).values()
                       for layer in group if layer.get('namespace') == 'omarchy-menu'
                       and layer.get('w', 0) > 1 and layer.get('h', 0) > 1]
            if visible:
                if first_geometry is None:
                    first_geometry = {'layers': visible, 'after_ms': round((time.monotonic()-requested_at)*1000)}
                if visible[0].get('alpha', 0) >= .99:
                    check = subprocess.run(['/usr/bin/bash', '/usr/share/omarchy/bin/omarchy-shell',
                        'shell', 'call', 'omarchy.menu', 'availableRowsHeight', ''],
                        capture_output=True, text=True, timeout=5)
                    if check.returncode == 0 and re.fullmatch(r'[0-9]+(?:\.[0-9]+)?', check.stdout.strip()):
                        publish('menu-visible.json', {'layers': visible, 'first_geometry': first_geometry,
                            'original_available_rows_height': float(check.stdout.strip()),
                            'responsive_after_ms': round((time.monotonic()-requested_at)*1000)}); break
            time.sleep(.2)
        else: raise AssertionError('Original Apps menu did not map after the Android launcher shortcut')
        if render_probe:
            stages = []
            expires = time.monotonic() + 180
            commands = {
                'dismiss_notifications': ['notifications', 'dismissAll'],
                'hide_menu': ['shell', 'hide', 'omarchy.menu'],
                'open_menu': ['shell', 'summon', 'omarchy.menu', '{"menu":"apps"}'],
            }
            for index in range(1, 9):
                command_file = folder / ('render-command-' + str(index) + '.json')
                while not command_file.exists():
                    if time.monotonic() > expires: raise AssertionError('Render comparison deadline')
                    time.sleep(.2)
                request = json.loads(command_file.read_text())
                assert set(request) == {'operation'}
                operation = request['operation']
                assert operation in {'snapshot', 'done', 'notify', 'repeat_welcome', *commands}
                stage = {'operation': operation, 'index': index, 'monotonic': time.monotonic()}
                if operation in commands:
                    result = subprocess.run(['/usr/bin/bash', '/usr/share/omarchy/bin/omarchy-shell', *commands[operation]],
                        capture_output=True, text=True, timeout=5)
                    stage['original_ipc'] = {'exit': result.returncode, 'stdout': result.stdout, 'stderr': result.stderr}
                    assert result.returncode == 0 and result.stdout.strip() == 'ok'
                if operation == 'notify':
                    result = subprocess.run(['/usr/bin/bash', '/usr/share/omarchy/bin/omarchy-notification-send',
                        '--app-name', 'Loopy public render probe', '-u', 'normal', '-t', '30000',
                        'OWNED_RENDER_NOTIFICATION', 'Public overlay coexistence check'],
                        capture_output=True, text=True, timeout=5)
                    stage['original_notify'] = {'exit': result.returncode, 'stdout': result.stdout, 'stderr': result.stderr}
                    assert result.returncode == 0
                if operation == 'repeat_welcome':
                    stage['before_repeat'] = first_run_notices()
                    assert stage['before_repeat']['markers'].get('welcome') == 'notifier-exited-successfully-v1\n'
                    assert stage['before_repeat']['welcome_popup_files'], 'Real initial notification must be persisted first'
                    stage['repeat_exit_codes'] = []
                    for repeat in range(2):
                        call = subprocess.run(['/usr/bin/bash', '/usr/share/omarchy/install/user/first-run/welcome.sh'],
                            capture_output=True, text=True, timeout=20)
                        stage['repeat_exit_codes'].append(call.returncode)
                        assert call.returncode == 0, call.stderr
                    time.sleep(1)
                    stage['after_repeat'] = first_run_notices()
                    assert stage['after_repeat'] == stage['before_repeat'], 'Successful notice repeated or full setup state changed'
                time.sleep(.5)
                stage['layers'] = json.loads(compositor._request('j/layers'))
                stage['activewindow'] = compositor.query('activewindow')
                stage['first_run_notices'] = first_run_notices()
                stage['menu_geometry'] = {}
                for method in ['availableRowsHeight', 'rowListHeight', 'rowHeightForDetail']:
                    observation = subprocess.run(['/usr/bin/bash', '/usr/share/omarchy/bin/omarchy-shell',
                        'shell', 'call', 'omarchy.menu', method, ''], capture_output=True, text=True, timeout=5)
                    stage['menu_geometry'][method] = {'exit': observation.returncode, 'value': observation.stdout.strip(),
                                                     'stderr': observation.stderr}
                publish('render-stage-' + str(index) + '.json', stage)
                stages.append(stage)
                if operation == 'done': break
            else: raise AssertionError('Render comparison must explicitly finish')
            report.update(status='passed', diagnostic_only=True, stages=stages, scope='Observed original layer state and IPC operations only; no visual acceptance')
            publish('render-done.json', report)
            publish('result.json', report)
            sys.exit(0)
        deadline = time.monotonic() + 90
        while not (folder / 'menu-target.json').exists():
            if time.monotonic() > deadline: raise AssertionError('Original menu search was not confirmed')
            time.sleep(.2)
    else:
        with (folder / 'app.log').open('wb') as log:
            process = subprocess.Popen(command, env=environment, stdout=log, stderr=log)
        report.update(command=command, launch_pid=process.pid)
    report['backend'] = 'qt6/wayland'
    report['first_run_notices'] = first_run_notices()
    publish('launch.json', report)
    started = time.monotonic()
    end = started + 180
    previous_windows = None
    while time.monotonic() < end:
        clients = compositor.query('clients')
        report['clients'] = clients
        windows = [{key: c.get(key) for key in ('pid', 'class', 'title', 'at', 'size', 'mapped')} for c in clients]
        if windows != previous_windows:
            publish('startup.json', {'windows': windows}); previous_windows = windows
        classes = {'libreoffice-writer', 'soffice.bin'} | ({'libreoffice-startcenter'} if menu_launch else set())
        writers = [c for c in clients if c.get('mapped') and c.get('class') in classes
                   and (c.get('title', '').endswith(' — LibreOffice Writer') if menu_launch
                        else c.get('title') == 'public-input.odt — LibreOffice Writer')]
        if writers:
            writer = writers[0]
            assert writer.get('xwayland') is False, 'Original Writer must be a native Wayland client'
            assert Path('/proc', str(writer['pid'])).stat().st_uid == os.getuid()
            report.update(writer=writer, monitors=compositor.query('monitors'), mapped_after_ms=round((time.monotonic()-started)*1000))
            publish('mapped.json', report)
            break
        if process is not None and process.poll() is not None and process.returncode != 0:
            raise AssertionError('Original LibreOffice exited before a Writer window mapped: ' + str(process.returncode))
        time.sleep(.2)
    else:
        raise AssertionError('Original LibreOffice Writer window did not map within 180 seconds including original dialogs')
    if menu_launch:
        report.update(status='passed', scope='Original menu search and actual native Wayland Writer window; no edit/save assertion')
        publish('result.json', report)
        sys.exit(0)
    end = time.monotonic() + 120
    while time.monotonic() < end:
        if process.poll() is not None and process.returncode != 0:
            raise AssertionError('Original Writer exited before saving the Android input witness: ' + str(process.returncode))
        report['active_window'] = compositor.query('activewindow')
        try:
            current = paragraphs()
            if current == [WITNESS]:
                report.update(status='passed', saved_paragraphs=current,
                    saved_document_sha256=hashlib.sha256((folder / 'public-input.odt').read_bytes()).hexdigest())
                break
        except (OSError, zipfile.BadZipFile):
            pass
        time.sleep(.2)
    else:
        raise AssertionError('Original Writer did not save the exact Android input witness within 120 seconds')
except Exception as error:
    report.update(status='failed', error=str(error))
finally:
    if process is not None:
        report['exit_before_cleanup'] = process.poll()
        if process.poll() is None:
            process.terminate()
            try: process.wait(timeout=5)
            except subprocess.TimeoutExpired: process.kill(); process.wait(timeout=5)
        report['exit_after_cleanup'] = process.returncode
    if (folder / 'app.log').exists():
        report['app_log'] = (folder / 'app.log').read_text(errors='replace')[:16384]
    publish('result.json', report)
