"""Exercise the public fixture worker with actual child processes and inherited pipes."""
import json
import os
from pathlib import Path
import signal
import socket
import subprocess
import sys
import tempfile
import time
import unittest

ROOT = Path(__file__).resolve().parents[1]
WORKER = ROOT / 'tests/android/omarchy-full/control-worker.py'


class OmarchyControlWorkerTests(unittest.TestCase):
    def test_timeout_returns_when_a_grandchild_keeps_capture_pipes_open(self):
        with tempfile.TemporaryDirectory(prefix='loopy-public-worker-') as directory:
            runtime = Path(directory); ipc = runtime / 'hypr/public'; ipc.mkdir(parents=True)
            sockets = []
            for name in ('.socket.sock', '.socket2.sock'):
                endpoint = socket.socket(socket.AF_UNIX); endpoint.bind(str(ipc / name)); sockets.append(endpoint)
            env = dict(os.environ, XDG_RUNTIME_DIR=str(runtime), HYPRLAND_INSTANCE_SIGNATURE='public')
            worker = subprocess.Popen([sys.executable, str(WORKER)], env=env,
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
            child_group = runtime / 'public-child-group'
            try:
                until = time.monotonic() + 5
                while not (runtime / 'worker-ready.json').exists() and time.monotonic() < until: time.sleep(.02)
                self.assertTrue((runtime / 'worker-ready.json').is_file(), 'actual public worker did not start')
                code = ('import os, pathlib, subprocess, sys, time; '
                        'pathlib.Path(sys.argv[1]).write_text(str(os.getpgrp())); '
                        'subprocess.Popen([sys.executable, "-c", "import time; time.sleep(30)"]); '
                        'time.sleep(30)')
                request = runtime / 'query-00000000-0000-0000-0000-000000000001.json'
                request.write_text(json.dumps({'command': ['/usr/bin/env', sys.executable, '-c', code, str(child_group)],
                                              'timeout_ms': 1000, 'spawn': False}))
                reply = request.with_suffix('.response'); started = time.monotonic()
                while not reply.exists() and time.monotonic() - started < 5: time.sleep(.02)
                self.assertTrue(reply.exists(), 'timed-out child left the worker waiting on inherited capture pipes')
                result = json.loads(reply.read_text())
                self.assertTrue(result['timed_out'], result)
                self.assertLess(time.monotonic() - started, 5)
                request.unlink(); reply.unlink()
                time.sleep(.05)
                self.assertFalse(reply.exists(), 'consumed request produced a phantom reply')
                followup = runtime / 'query-00000000-0000-0000-0000-000000000002.json'
                followup.write_text(json.dumps({'command': ['/usr/bin/env', sys.executable, '-c', 'print("PUBLIC_READY")'],
                                               'timeout_ms': 1000, 'spawn': False}))
                response = followup.with_suffix('.response'); until = time.monotonic() + 3
                while not response.exists() and time.monotonic() < until: time.sleep(.02)
                self.assertTrue(response.is_file(), 'worker did not recover after timeout')
                self.assertEqual(json.loads(response.read_text())['stdout'], 'PUBLIC_READY\n')
            finally:
                if child_group.exists():
                    group = int(child_group.read_text())
                    if group != worker.pid:
                        try: os.killpg(group, signal.SIGKILL)
                        except ProcessLookupError: pass
                try: os.killpg(worker.pid, signal.SIGKILL)
                except ProcessLookupError: pass
                worker.wait(timeout=5)
                for endpoint in sockets: endpoint.close()
