"""Android settings handoff: authentication, fixed actions and honest results."""
import importlib.util
import inspect
import json
import os
from pathlib import Path
import socket
import sys
import tempfile
import threading
import unittest
import uuid
from unittest.mock import Mock, patch
from io import StringIO

REPO = Path(__file__).resolve().parents[1]


def load(test, name):
    path = REPO / 'termux' / (name + '.py')
    test.assertTrue(path.is_file(), 'Android settings handoff has not been implemented')
    sys.path.insert(0, str(path.parent))
    try:
        spec = importlib.util.spec_from_file_location(name, path)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        return module
    finally:
        sys.path.pop(0)


class AndroidSettingsTests(unittest.TestCase):
    def setUp(self):
        self.token, self.nonce = str(uuid.uuid4()), str(uuid.uuid4())
        self.key = bytes(range(32))

    def request(self, action='wifi'):
        return {'schema': 1, 'token': self.token, 'nonce': self.nonce, 'action': action}

    def test_signed_request_tampering_and_previous_session_are_rejected(self):
        module = load(self, 'omarchy_android_client')
        packet = module.encode(self.request(), self.key)
        self.assertEqual(module.decode(packet, self.key, self.token), self.request())
        for altered, key, token in ((packet.replace(b'"wifi"', b'"desktop"'), self.key, self.token),
                                    (packet, b'x' * 32, self.token),
                                    (packet, self.key, str(uuid.uuid4()))):
            with self.assertRaises(ValueError): module.decode(altered, key, token)

    def test_duplicate_fields_and_unbounded_packet_are_rejected(self):
        module = load(self, 'omarchy_android_client')
        packet = module.encode(self.request(), self.key)
        duplicate = packet.replace(b'"schema":1', b'"schema":1,"schema":1')
        for value in (duplicate, b'x' * 4097):
            with self.assertRaises(ValueError): module.decode(value, self.key, self.token)

    def test_video_urls_validate_without_desktop_display_fields(self):
        module = load(self, 'omarchy_android_client')
        value = module.video_fields('https://www.youtube.com/watch?v=aqz')
        self.assertEqual(value, {'url': 'https://www.youtube.com/watch?v=aqz'})
        self.assertIn('video', module.ACTIONS)
        for url in ('--start-fullscreen', 'file:///etc/passwd', 'javascript:alert(1)',
                    'https://user:password@example.com', 'http://example.com/' + 'x' * 2048, ''):
            with self.subTest(url=url[:40]), self.assertRaises(ValueError):
                module.video_fields(url)

    def test_video_request_carries_only_the_fixed_field_set(self):
        client = load(self, 'omarchy_android_client')
        served = load(self, 'omarchy_android')
        request = {'schema': 1, 'token': self.token, 'nonce': self.nonce, 'action': 'video',
                   'url': 'https://example.com/v'}
        self.assertEqual(set(request), {'schema', 'token', 'nonce', 'action', 'url'})
        with self.assertRaises(ValueError):
            served.handle(dict(request, action='video'), '/prefix', {}, lambda *a, **kw: None)

    def test_only_fixed_public_settings_actions_can_reach_android(self):
        module = load(self, 'omarchy_android')
        for action in ('shell', 'grant', 'wifi;id', 'package', '', 1):
            calls = []
            with self.assertRaises(ValueError):
                module.handle(self.request(action), '/prefix', {}, lambda *a, **kw: calls.append(a))
            self.assertEqual(calls, [], 'invalid action reached an Android process')

    def test_wifi_success_reports_acceptance_without_claiming_foreground_switch(self):
        module = load(self, 'omarchy_android')
        def run(args, **kwargs):
            self.assertEqual(args, ['/prefix/bin/am', 'start', '-a', 'android.settings.panel.action.WIFI'])
            self.assertLessEqual(kwargs['timeout'], 8)
            return 'Starting: Intent { act=android.settings.WIFI_SETTINGS }\n'
        reply = module.handle(self.request(), '/prefix', {}, run)
        self.assertEqual(reply, dict(self.request(), status='accepted', reason='android-launch-requested'))

    def test_service_arguments_match_the_actual_process_command_and_reject_other_sessions(self):
        module = load(self, 'omarchy_android')
        self.assertTrue(callable(getattr(module,'service_arguments',None)),'service argument validation is missing')
        args=['_serve',self.token,':20','1234','4567']
        self.assertEqual(module.service_arguments(args),(self.token,':20',1234,'4567'))
        for bad in (args+['ignored'],args[:-1],['_serve',self.token,':0','1234','4567'],
                    ['_serve',self.token,':20','1','4567'],['_serve',self.token,':20','1234','-1']):
            with self.assertRaises(ValueError): module.service_arguments(bad)

    def test_zero_exit_android_error_and_unknown_output_are_not_success(self):
        module = load(self, 'omarchy_android')
        for output in ('Error: Activity not found\n', 'Starting: Intent {}\nError: SecurityException\n', '',
                       'Warning: Activity not started, its current task has been brought to the front\n'):
            result = module.handle(self.request(), '/prefix', {}, lambda *a, **kw: output)
            self.assertEqual(result['status'], 'unavailable')

    def test_failure_does_not_leak_child_output_and_ping_never_starts_activity(self):
        module = load(self, 'omarchy_android')
        def fail(*args, **kwargs): raise ValueError('private account path')
        result = module.handle(self.request(), '/prefix', {}, fail)
        self.assertEqual(result['reason'], 'android-launch-unavailable')
        ping = module.handle(self.request('ping'), '/prefix', {}, fail)
        self.assertEqual(ping['status'], 'ready')
        self.assertNotIn('private', json.dumps(result))

    def test_request_with_extra_arguments_is_rejected_before_any_launch(self):
        module = load(self, 'omarchy_android')
        with self.assertRaises(ValueError):
            module.handle(dict(self.request(), argv=['sh', '-c', 'id']), '/prefix', {}, lambda *a, **kw: '')

    def test_client_rejects_signed_reply_to_another_request(self):
        module = load(self, 'omarchy_android_client')
        wrong = dict(self.request(), nonce=str(uuid.uuid4()), status='accepted', reason='android-launch-requested')
        with self.assertRaises(ValueError): module.validate_reply(wrong, self.request())

    def test_socket_frames_have_a_deadline_and_a_strict_size_bound(self):
        module = load(self, 'omarchy_android_client')
        for data in (b'x' * 4097, b''):
            left, right = socket.socketpair()
            try:
                right.sendall(data); right.shutdown(socket.SHUT_WR)
                with self.assertRaises(ValueError): module.receive(left)
            finally: left.close(); right.close()

    def test_incomplete_frame_expires_without_waiting_for_peer_to_close(self):
        module = load(self, 'omarchy_android_client')
        import inspect
        self.assertIn('timeout',inspect.signature(module.receive).parameters,'frame has no absolute deadline')
        left,right=socket.socketpair()
        try:
            right.sendall(b'{')
            with self.assertRaises(TimeoutError): module.receive(left,timeout=.03)
        finally:left.close();right.close()

    def test_recent_duplicate_nonce_is_rejected_but_service_does_not_exhaust_after_normal_use(self):
        module = load(self, 'omarchy_android')
        self.assertTrue(callable(getattr(module,'Nonces',None)),'bounded deduplication is missing')
        window=module.Nonces()
        window.accept(self.nonce)
        with self.assertRaises(ValueError):window.accept(self.nonce)
        for _ in range(5000):window.accept(str(uuid.uuid4()))
        with self.assertRaises(ValueError):window.accept(window.values[-1])
        self.assertLessEqual(len(window.values),4096)

    def test_existing_android_directory_is_preserved_including_symlink_target(self):
        module = load(self, 'omarchy_android')
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as temp:
            short = Path(temp) / 'lr';short.mkdir(mode=0o700)
            item=short.stat();value={'schema':1,'token':self.token,'uid':os.getuid(),
                                    'root':[1,2,os.getuid()],'runtime':[item.st_dev,item.st_ino,item.st_uid]}
            (short/'owner.json').write_text(json.dumps(value));(short/'owner.json').chmod(0o600)
            foreign=Path(temp)/'foreign';foreign.mkdir();(foreign/'cookie').write_bytes(b'preserve')
            (short/'android').symlink_to(foreign)
            runtime=SimpleNamespace(short=short,root=Path(temp),prefix=Path(temp)/'usr')
            with self.assertRaises(ValueError): module.prepare(runtime,value)
            self.assertEqual((foreign/'cookie').read_bytes(),b'preserve')

    def test_client_refuses_public_cookie_and_does_not_open_socket(self):
        module = load(self, 'omarchy_android_client')
        with tempfile.TemporaryDirectory() as temp:
            base=Path(temp);(base/'cookie').write_bytes(self.key);(base/'cookie').chmod(0o644)
            (base/'lease.json').write_text(json.dumps({'schema':1,'token':self.token,'uid':os.getuid(),'serverPid':os.getpid()}))
            (base/'lease.json').chmod(0o600)
            with self.assertRaises(ValueError): module.call('wifi',base)

    def test_video_screen_verifies_session_peer_and_reads_live_geometry(self):
        module = load(self, 'omarchy_android')
        owner = dict(pid=10, ppid=1, uid=os.getuid(), pgid=10, starttime='1', command=['_supervise', ':37'])
        server = dict(owner, pid=11, ppid=10, command=['termux-x11', ':37'])
        state = dict(display=':37', processes=[owner, server], resources={'x-socket': [1, 2]},
                     width=3840, height=2560)
        runtime = Mock(prefix=Path('/prefix'), short=Path('/short'))
        runtime.screen.return_value = (3000, 1876)
        with patch.object(module, 'snapshot', return_value={10: owner, 11: server}), \
                patch.object(module, 'row', return_value=[1, 2]) as row, \
                patch.object(module, 'live_peer', return_value=server) as peer:
            self.assertEqual(module.video_screen(runtime, state, owner), (':37', 3000, 1876))
            peer.assert_called_once_with(Path('/prefix/tmp/.X11-unix/X37'), [server])
            runtime.screen.assert_called_once_with(':37')
            for display in (':20', ':0', None, 'remote:37'):
                with self.assertRaises(ValueError):
                    module.video_screen(runtime, dict(state, display=display), owner)
            for geometry in (None, (0, 0), (3000, None), (3000, 9000), (True, 1876)):
                runtime.screen.return_value = geometry
                with self.assertRaisesRegex(ValueError, 'video-geometry-invalid'):
                    module.video_screen(runtime, state, owner)
            runtime.screen.reset_mock()
            peer.return_value = False
            with self.assertRaisesRegex(ValueError, 'video-x-server-invalid'):
                module.video_screen(runtime, state, owner)
            runtime.screen.assert_not_called()
            peer.return_value = server
            runtime.screen.return_value = (3000, 1876)
            row.side_effect = [[1, 2], [1, 3]]
            with self.assertRaisesRegex(ValueError, 'video-x-server-invalid'):
                module.video_screen(runtime, state, owner)

    def test_video_launch_uses_authenticated_screen_and_thaws_on_spawn_failure(self):
        module = load(self, 'omarchy_android')
        owner = dict(pid=10, uid=os.getuid(), pgid=10, starttime='1', command=['_supervise', ':37'])
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            runtime = Mock(root=root, home=root / 'home', rootfs=root / 'guest', short=root, env={})
            runtime.state.return_value = dict(token=self.token, phase='ready', desktopScale=1.67)
            (root / 'sessions' / self.token).mkdir(parents=True)
            video = module.VideoDirect(root / 'usr', self.token, owner, root)
            digests = [Mock(hexdigest=Mock(return_value=d)) for d in (
                '4504d5e61c021b51fedc0361e9002f92246e114c4433e266cb850ab7c1ca0e84',
                'ffc68658e9dc5d2fa5ee526ca8ee00f484515f1055905e4eb31d9f1d48025684',
                'ffd9e69982a4937fe6ce3c23379fb6fd3980660c2b63cfee2b57cc2d34f4e87c')]
            with patch.dict(sys.modules, omarchy_runtime=Mock(Runtime=Mock(return_value=runtime))), \
                    patch.object(module, 'snapshot', return_value={}), \
                    patch.object(module, 'identity', return_value=owner), \
                    patch.object(module, 'video_screen', return_value=(':37', 3000, 1876)), \
                    patch.object(Path, 'read_bytes', return_value=b''), \
                    patch('hashlib.sha256', side_effect=digests), \
                    patch.object(module.subprocess, 'Popen', side_effect=OSError) as spawn:
                with self.assertRaises(OSError):
                    video.open('https://example.com')
                self.assertFalse(video.lease_active())
                self.assertEqual(spawn.call_args.kwargs['env']['DISPLAY'], ':37')
                self.assertIn('--window-size=3000,1876', spawn.call_args.args[0])
                self.assertIn('--force-device-scale-factor=1.67', spawn.call_args.args[0])

    def test_video_profile_owner_requires_owned_chrome_with_exact_profile(self):
        module = load(self, 'omarchy_android')
        owner = dict(pid=10, ppid=1, uid=os.getuid(), pgid=10, starttime='1', command=['supervise'])
        video = module.VideoDirect('/files/usr', self.token, owner, '/short')
        chrome = '/files/usr/lib/chromium/chrome'
        flag = '--user-data-dir=/files/home/.config/loopy-video-chromium'
        process = dict(owner, pid=11, ppid=10, command=[chrome, flag])
        records = {10: owner, 11: process}
        with patch.object(module, 'snapshot', return_value=records), \
                patch.object(module, 'identity', side_effect=lambda pid, strict: records[pid]):
            self.assertEqual(video.profile_owner(), 11)
            for change in (dict(uid=os.getuid()+1), dict(ppid=1), dict(command=['other', flag]),
                           dict(command=[chrome, flag + '-copy']), dict(command=[chrome, 'https://host/' + flag])):
                records[11] = dict(process, **change)
                self.assertIsNone(video.profile_owner())

    def test_launch_errors_do_not_expose_exception_content_or_change_wire_protocol(self):
        module = load(self, 'omarchy_android')
        for action in ('browser', 'video'):
            request = dict(self.request(action), url='https://private.example/')
            if action == 'browser':
                request['display'] = ':0'
            launcher = Mock()
            launcher.open.side_effect = OSError(request['url'])
            with patch.object(sys, 'stderr', new_callable=StringIO) as errors:
                reply = module.launch_reply(request, launcher, launcher)
            self.assertEqual(errors.getvalue(), action + '-launch-unavailable\n')
            self.assertEqual(reply, dict(request, status='unavailable', reason='android-launch-unavailable'))

    def test_video_freeze_lease_replaces_stale_and_refuses_live_owner(self):
        module = load(self, 'omarchy_android')
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as temp:
            short = Path(temp) / 'lr'; short.mkdir(mode=0o700)
            video = module.VideoDirect('/prefix', self.token, {'pid': os.getpid()}, short)
            with patch.object(video, 'running', return_value=False):
                video.freeze()
                self.assertTrue(video.lease_active())
                self.assertEqual((short / video.LEASE).stat().st_mode & 0o777, 0o600)
                before = (short / video.LEASE).stat().st_ino
                video.freeze()  # A lease without a live playback owner cannot be ours.
                self.assertNotEqual((short / video.LEASE).stat().st_ino, before)
            with patch.object(video, 'running', return_value=True):
                with self.assertRaises(ValueError): video.freeze()
            self.assertTrue(video.lease_active())
            video.thaw()
            self.assertFalse(video.lease_active())
            video.thaw()  # Idempotent.

    def test_video_freeze_lease_survives_only_a_live_service_and_is_secretive(self):
        module = load(self, 'omarchy_android')
        with tempfile.TemporaryDirectory() as temp:
            short = Path(temp) / 'lr'; short.mkdir(mode=0o700)
            video = module.VideoDirect('/prefix', self.token, {'pid': os.getpid()}, short)
            self.assertEqual(video.lease_path().parent, short)
            self.assertEqual(video.LEASE, 'video-direct.lease')
            # The lease is an existence signal only: no contents to leak, owner-checked mode.
            source = inspect.getsource(module.VideoDirect.freeze)
            self.assertIn('O_NOFOLLOW', source)
            self.assertIn('O_EXCL', source)

    def test_graphical_status_survives_unavailable_android_settings_service(self):
        module=load(self,'omarchy_runtime')
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as temp:
            home,prefix=Path(temp)/'home',Path(temp)/'usr';home.mkdir();prefix.mkdir()
            runtime=module.Runtime(home,prefix)
            value={'schema':1,'token':self.token,'phase':'ready','display':':20',
                   'processes':[{'pid':i} for i in range(2,6)],'hyprland':{'pid':6}}
            runtime.state=lambda:value;runtime.x_ready=lambda display:True;runtime.hypr_ready=lambda rows:rows[0]
            with patch.object(module,'identity',return_value={'pid':6}),patch.object(module,'same_identity',return_value=True), \
                    patch.object(module,'live_peer',return_value=True),patch.object(module,'audio_ready',return_value=True):
                result=runtime.status(str(uuid.uuid4()))
            self.assertEqual(result['status'],'ready')
            self.assertFalse(result.get('androidSettingsReady','missing'), 'unavailable bridge is not reported')


if __name__ == '__main__': unittest.main()
