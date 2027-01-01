import hashlib
import os
from pathlib import Path
import runpy
import socket
import tempfile
import subprocess
from cross.session import read_result
import unittest
from unittest.mock import Mock, patch

import integration
import launch


class IntegrationTest(unittest.TestCase):
    def test_android_package(self):
        android = Mock(side_effect=[['package:org.omaroid.surface.extra uid:10021', 'package:org.omaroid.surface uid:10022'],
                                    ['package:/data/app/example/base.apk']])
        with tempfile.TemporaryDirectory() as d, patch.object(integration,'ROOT',Path(d)), patch.object(integration,'android',android), patch('os.getuid',return_value=10323):
            (Path(d)/'host.sha256').write_text(hashlib.sha256(b'expected').hexdigest())
            with tempfile.TemporaryFile() as file:
                file.write(b'expected')
                file.seek(0)
                with patch('builtins.open', return_value=file):
                    self.assertEqual(integration.installed_uid(), 10022)
            android.side_effect = [['package:org.omaroid.surface uid:10022'],['package:/data/app/example/base.apk']]
            with tempfile.TemporaryFile() as file, patch('builtins.open',return_value=file), self.assertRaises(PermissionError):
                integration.installed_uid()
            for uid in [10323, 110022, 9999]:
                android.side_effect = [[f'package:org.omaroid.surface uid:{uid}']]
                with self.assertRaises(PermissionError):
                    integration.installed_uid()

    def test_pool_handoff_rechecks_identity(self):
        uid = os.getuid()
        for instance in (os.getpid(), os.getpid()+1):
            server, client = socket.socketpair(socket.AF_UNIX, socket.SOCK_SEQPACKET)
            with server, client, patch.dict(launch.LIVE, bridge=lambda u,i: client, installed_uid=lambda: uid+1):
                server.send(b'pool')
                with self.assertRaises(PermissionError):
                    launch.connect(uid,instance,None)

    def test_binder_fds(self):
        def deliver(command, **opts):
            fd, = opts['pass_fds']
            with socket.socket(fileno=os.dup(fd)) as child:
                socket.send_fds(child,[b'\x01'],[server.fileno()])
            return Mock(returncode=0)
        server, client = socket.socketpair(socket.AF_UNIX, socket.SOCK_SEQPACKET)
        uid = os.getuid()
        with server, client, patch('subprocess.run',side_effect=deliver), patch.dict(launch.LIVE, installed_uid=lambda: uid):
            client.send(b'pool')
            with socket.socket(fileno=launch.connect(uid,0,None)) as handoff:
                self.assertFalse(os.get_inheritable(handoff.fileno()))
                self.assertEqual(handoff.recv(4),b'pool')
            with self.assertRaises(PermissionError):
                launch.connect(uid+1,1,None)

    def test_binder_failure_can_retry(self):
        for response in [subprocess.TimeoutExpired('bridge',4), Mock(returncode=1), Mock(returncode=2)]:
            with patch('subprocess.run',side_effect=[response]), self.assertRaises(ConnectionRefusedError):
                integration.bridge(10346,1)

    def test_failed_start_leaves_manual_path(self):
        with patch.object(integration,'installed_uid',return_value=10346), patch('subprocess.run', return_value=Mock(returncode=1)) as start:
            self.assertEqual(integration.open_desktop(),10346)
            self.assertEqual(start.call_args.args[0],['/data/data/com.termux/files/usr/bin/am','start','--user','0','-n','org.omaroid.surface/.MainActivity'])

    def test_abort_closes_rescue_before_wait(self):
        control, extension, proc = Mock(), Mock(), Mock()
        def wait(timeout):
            self.assertTrue(control.close.called and extension.close.called)
            if not proc.kill.called:
                raise subprocess.TimeoutExpired('guest',timeout)
        proc.wait.side_effect = wait
        launch.abort_session(proc,control,extension)
        proc.terminate.assert_called_once()
        proc.kill.assert_called_once()

    def test_partial_instrumentation_read_is_bounded(self):
        reader, writer = socket.socketpair()
        with reader, writer:
            writer.send(b'incomplete')
            with self.assertRaises(TimeoutError):
                read_result(reader.fileno(),0.02)

    def test_no_partial_video_pass(self):
        server = Mock(returncode=0)
        server.communicate.return_value = ('PLAYER08 PASS hardware=true decoder=c2.qti.avc.decoder size=1280x720 decoded=60 displayed=60\n',None)
        with self.assertRaises(RuntimeError):
            integration.verify_player(server, 'BROWSER SURFACE first=58 last=59 distinct=2\nPLAYER SURFACE elapsed_ns=40000000\n')

    def test_devkit_rejects_untrusted_archive_and_path(self):
        kit = runpy.run_path(str(Path(__file__).parent/'devkit/setup.py'))
        with tempfile.TemporaryDirectory() as d:
            home = Path(d)
            source = home/'invalid'
            source.write_bytes(b'invalid')
            with self.assertRaises(ValueError):
                kit['install'](home,source)
            self.assertEqual(list(home.iterdir()), [source])
            kit['location'](home).symlink_to(home)
            with self.assertRaises(PermissionError):
                kit['devkit'](home)
            with self.assertRaises(FileExistsError):
                kit['install'](home,source)


if __name__ == '__main__':
    unittest.main()
