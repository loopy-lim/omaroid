"""Own one loopback SSH counterpart and its exact Android VM reverse mapping."""
from __future__ import annotations

import json
import os
from pathlib import Path
import re
import signal
import subprocess
import time

START_TIMEOUT = 15
STOP_TIMEOUT = 10
KILL_TIMEOUT = 5
ADB_TIMEOUT = 10
MAX_JSON = 16384


def _checked_path(path: Path) -> Path:
    path = Path(path).absolute()
    if path.is_symlink() or any(parent.is_symlink() for parent in path.parents):
        raise RuntimeError('SSH fixture output cannot cross symlinks: ' + str(path))
    return path


def _json(path: Path) -> dict:
    path = _checked_path(path)
    with path.open('rb') as source:
        data = source.read(MAX_JSON + 1)
    if len(data) > MAX_JSON:
        raise ValueError('SSH fixture JSON exceeds its size limit')
    value = json.loads(data)
    if not isinstance(value, dict):
        raise ValueError('SSH fixture JSON must be an object')
    return value


def _endpoint(value: dict) -> dict:
    if (value.get('schema') != 1 or value.get('host') != '127.0.0.1'
            or value.get('user') != 'loopy-fixture' or type(value.get('port')) is not int
            or not 1024 <= value['port'] <= 65535 or value.get('arbitrary_commands') is not False
            or not isinstance(value.get('nonce'), str)
            or not re.fullmatch(r'[0-9a-f]{32}', value['nonce'])
            or not isinstance(value.get('public_key'), str)
            or not re.fullmatch(r'ssh-rsa [A-Za-z0-9+/]{200,1024}={0,2}', value['public_key'])):
        raise ValueError('Invalid owned loopback SSH fixture endpoint')
    return value


class SshFixture:
    """Create no global dependencies and never rebind/remove a foreign mapping.

    The caller must already have verified the explicitly selected target is an
    owned VM. A successful --no-rebind creation establishes mapping ownership;
    cleanup rechecks its exact device/host endpoint before a scoped removal.
    """
    def __init__(self, root: Path, baseADB: list[str], outputDir: Path):
        self.root = Path(root).absolute()
        if not baseADB or not all(isinstance(arg, str) and arg for arg in baseADB):
            raise ValueError('An explicitly selected ADB command is required')
        self.base = list(baseADB)
        self.output = _checked_path(outputDir)
        self.directory = self.output / 'ssh-fixture'
        self.endpoint_path = self.directory / 'endpoint.json'
        self._process = None
        self._log = None
        self._endpoint = None
        self._attempted = False
        self._reverse_owned = False
        self._cleanup = None
        self._steps = []
        self._startup_error = None

    def _adb(self, arguments: list[str]) -> subprocess.CompletedProcess:
        command = self.base + ['reverse'] + arguments
        try:
            result = subprocess.run(command, capture_output=True, text=True, timeout=ADB_TIMEOUT)
            self._steps.append({'command': command, 'exit_code': result.returncode,
                                'stdout': result.stdout, 'stderr': result.stderr})
        except (OSError, subprocess.TimeoutExpired) as failure:
            self._steps.append({'command': command, 'error': type(failure).__name__})
            raise RuntimeError('SSH fixture ADB reverse operation failed') from failure
        if result.returncode != 0:
            raise RuntimeError('SSH fixture ADB reverse operation failed: ' + ' '.join(arguments))
        return result

    def _mappings(self) -> list[tuple[str, str]]:
        value = self._adb(['--list']).stdout
        result = []
        for line in value.splitlines():
            if not line.strip():
                continue
            fields = line.split()
            if len(fields) != 3:
                raise RuntimeError('Cannot identify exact SSH fixture reverse mapping')
            result.append((fields[1], fields[2]))
        return result

    def start(self) -> Path:
        if self._attempted or self._cleanup is not None:
            raise RuntimeError('This SSH fixture has already been started or closed')
        self._attempted = True
        python = self.root / 'build/ssh-fixture/venv/bin/python'
        server = self.root / 'tools/ssh_test_server.py'
        if not python.is_file() or not server.is_file():
            raise RuntimeError('SSH fixture dependencies are missing. Run tools/prepare_ssh_fixture.py first.')
        if self.directory.exists() or self.directory.is_symlink():
            raise RuntimeError('SSH fixture output must be a new child directory: ' + str(self.directory))
        try:
            self.output.mkdir(parents=True, exist_ok=True)
            self._log = (self.output / 'ssh-fixture-server.log').open('x')
            self._process = subprocess.Popen([str(python), str(server), '--output', str(self.directory),
                '--lifetime', '600'], stdin=subprocess.DEVNULL, stdout=self._log, stderr=subprocess.STDOUT,
                env=dict(os.environ, PYTHONDONTWRITEBYTECODE='1'), start_new_session=True)
            deadline = time.monotonic() + START_TIMEOUT
            while self._endpoint is None:
                if self._process.poll() is not None:
                    raise RuntimeError('SSH fixture server exited before publishing its endpoint')
                if time.monotonic() >= deadline:
                    raise RuntimeError('SSH fixture endpoint startup timed out')
                if self.endpoint_path.is_file():
                    try:
                        self._endpoint = _endpoint(_json(self.endpoint_path))
                    except (json.JSONDecodeError, FileNotFoundError):
                        # write_text publishes the pathname before its buffered JSON;
                        # accept complete records only, within the startup deadline.
                        pass
                    if self._endpoint is not None:
                        break
                time.sleep(.05)
            if self._process.poll() is not None:
                raise RuntimeError('SSH fixture server exited before reverse creation')
            mapping = 'tcp:' + str(self._endpoint['port'])
            if any(local == mapping for local, _remote in self._mappings()):
                raise RuntimeError('SSH fixture reverse collision: device port already in use')
            self._adb(['--no-rebind', mapping, mapping])
            self._reverse_owned = True
            if (mapping, mapping) not in self._mappings():
                raise RuntimeError('SSH fixture reverse creation could not be verified')
            return self.endpoint_path
        except Exception as failure:
            self._startup_error = str(failure)
            self.close()
            raise RuntimeError(str(failure)) from failure

    def _close_reverse(self, reverse: dict, errors: list[str]):
        if not self._reverse_owned:
            return
        mapping = 'tcp:' + str(self._endpoint['port'])
        try:
            current = [remote for local, remote in self._mappings() if local == mapping]
            if current == [mapping]:
                self._adb(['--remove', mapping])
                remaining = [remote for local, remote in self._mappings() if local == mapping]
                if mapping in remaining:
                    raise RuntimeError('Owned SSH fixture reverse remains after removal')
                reverse['removed'] = True
                reverse['ownership_lost'] = bool(remaining)
            elif not current:
                reverse['already_absent'] = True
            else:
                # Another actor replaced this local endpoint; preserve that mapping.
                reverse['ownership_lost'] = True
        except (OSError, ValueError, RuntimeError) as failure:
            errors.append(str(failure))

    def _close_server(self, server: dict, errors: list[str]):
        process = self._process
        if process is None:
            server['stopped'] = True
            return
        server.update(started=True, pid=process.pid)
        try:
            if process.poll() is None:
                try:
                    process.send_signal(signal.SIGINT)
                except ProcessLookupError:
                    pass
            try:
                process.wait(timeout=STOP_TIMEOUT)
            except subprocess.TimeoutExpired:
                server['forced_kill'] = True
                process.kill()  # Exact owned child only; no group/name/global signals.
                process.wait(timeout=KILL_TIMEOUT)
                errors.append('SSH fixture server required forced termination')
            server['stopped'] = process.poll() is not None
            server['exit_code'] = process.returncode
            receipt_path = self.directory / 'receipt.json'
            receipt = _json(receipt_path)
            server.update(receipt_path=str(receipt_path), receipt=receipt,
                          listener_closed=receipt.get('listener_closed'), live_workers=receipt.get('live_workers'))
            if (receipt.get('schema') != 1 or receipt.get('listener_closed') is not True
                    or type(receipt.get('live_workers')) is not int or receipt['live_workers'] != 0):
                raise RuntimeError('SSH fixture receipt does not confirm a closed listener and zero live workers')
            if self._endpoint is not None and receipt.get('endpoint') != self._endpoint:
                raise RuntimeError('SSH fixture cleanup receipt endpoint changed')
            if process.returncode != 0:
                raise RuntimeError('SSH fixture server did not exit successfully')
        except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired) as failure:
            server['stopped'] = process.poll() is not None
            errors.append(str(failure))

    def close(self) -> dict:
        if self._cleanup is not None:
            return self._cleanup
        errors = []
        reverse = {'created': self._reverse_owned, 'port': None if self._endpoint is None else self._endpoint['port'],
                   'removed': False, 'already_absent': False, 'ownership_lost': False}
        server = {'started': self._process is not None, 'stopped': False,
                  'listener_closed': None, 'live_workers': None, 'forced_kill': False}
        try:
            self._close_reverse(reverse, errors)
        finally:
            try:
                self._close_server(server, errors)
            finally:
                if self._log is not None:
                    self._log.close()
        self._cleanup = {'schema': 1, 'status': 'incomplete' if errors else 'complete',
                         'reverse': reverse, 'server': server, 'steps': self._steps,
                         'errors': errors, 'startup_error': self._startup_error}
        return self._cleanup
