from contextlib import redirect_stdout
import io
import json
from pathlib import Path
import socket
import tempfile
import threading
import os
import unittest
from unittest import mock

import lab
import launch
import motion


class LabTest(unittest.TestCase):
    def test_private_home(self):
        with tempfile.TemporaryDirectory() as root:
            home = Path(root)
            with lab.private_home(home) as p:
                (p/'doc').write_bytes(b'draft')
                with self.assertRaises(BlockingIOError), lab.private_home(home):
                    pass
            with lab.private_home(home) as p:
                self.assertEqual((p/'doc').read_bytes(), b'draft')
            p.chmod(0o755)
            with self.assertRaises(PermissionError), lab.private_home(home):
                pass
            p.rename(home/'other')
            p.symlink_to(home/'other')
            with self.assertRaises(OSError), lab.private_home(home):
                pass

    def test_nonresponsive_presenter_never_reaches_backend(self):
        uid = os.getuid()
        instance = os.getpid()
        with socket.socket(socket.AF_UNIX, socket.SOCK_SEQPACKET) as server:
            server.bind(f'\0omaroid.surface.{uid}.{instance}')
            server.listen(2)
            with mock.patch('launch.select.select', return_value=([],[],[])), self.assertRaises(TimeoutError):
                launch.connect(uid, instance, os.getpid())
            server.accept()[0].close()
            with self.assertRaises(PermissionError):
                launch.connect(uid, instance, os.getpid()+1)
            server.accept()[0].close()
            def respond():
                with server.accept()[0] as client:
                    client.send(b'hello')
            thread = threading.Thread(target=respond)
            thread.start()
            with socket.socket(fileno=launch.connect(uid, instance, os.getpid())) as ready:
                self.assertEqual(ready.recv(12), b'hello')
            thread.join()

    def test_relative_and_pad_need_input_chronology(self):
        rows = range(60,421)
        client = 'IDLE 2000000000 0 0 0\nMOTION 1128 718 100 60 120 20000000\n' + '\n'.join(f'S {n} {n*1000000}' for n in rows)
        sink = 'SINK 0 0 5000000\n' + '\n'.join(f'R {n} {n*1000000+100000}' for n in rows)
        inputs = ''.join(f'\nK {n} {n*1000000-100000}' for n in rows)
        for mode in ('mouse','pad'):
            with self.assertRaises(ValueError):
                motion.summarize(client,sink,mode)
            with redirect_stdout(io.StringIO()) as log:
                motion.summarize(client,sink+inputs,mode)
            result = json.loads(log.getvalue().split('RESULT ')[1].splitlines()[0])
            self.assertNotIn('keyMedianMs',result)
            self.assertEqual(result[mode+'P95Ms'],.2)

    def test_wsi_may_not_silently_fall_back(self):
        with tempfile.TemporaryDirectory() as root:
            rt = Path(root)
            (rt/'probe.log').write_text('GAME device=Adreno\nGAME path=shm size=1280x720 frames=120 elapsed_ns=6000000000 verified=120 changes=5 score=50')
            with self.assertRaises(RuntimeError):
                lab.verify('game',rt,'PASS LAB game')
            with redirect_stdout(io.StringIO()):
                lab.verify('game-shm',rt,'PASS LAB game-shm')


if __name__ == '__main__':
    unittest.main()
