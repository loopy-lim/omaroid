"""Exercise owned SSH process and exact reverse cleanup without a real ADB/device."""
import importlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch


SERVER = r'''
import argparse, base64, json, socket, time
from pathlib import Path
p = argparse.ArgumentParser()
p.add_argument('--output', type=Path)
p.add_argument('--lifetime', type=float)
a = p.parse_args()
mode = (Path(__file__).parent / 'mode').read_text()
a.output.mkdir()
s = socket.socket()
s.bind(('127.0.0.1', 0))
s.listen(1)
endpoint = {'schema': 1, 'host': '127.0.0.1', 'port': s.getsockname()[1],
            'user': 'loopy-fixture', 'nonce': 'a' * 32,
            'public_key': 'ssh-rsa ' + base64.b64encode(b'fixture-public-key' * 20).decode(),
            'arbitrary_commands': False}
if mode != 'no-endpoint':
    value = dict(endpoint, host='192.0.2.1') if mode == 'invalid-endpoint' else endpoint
    if mode == 'partial-endpoint':
        (a.output / 'endpoint.json').write_text('{')
        time.sleep(.2)
    (a.output / 'endpoint.json').write_text(json.dumps(value))
try:
    while True: time.sleep(.05)
except KeyboardInterrupt:
    pass
finally:
    s.close()
    receipt = {'schema': 1, 'endpoint': endpoint, 'listener_closed': True,
               'live_workers': 1 if mode == 'live-worker' else 0}
    (a.output / 'receipt.json').write_text(json.dumps(receipt))
'''

ADB = r'''
import json, sys
from pathlib import Path
state_path = Path(sys.argv[1])
state = json.loads(state_path.read_text())
args = sys.argv[sys.argv.index('reverse'):]
state['calls'].append(args)
result = 0
if args == ['reverse', '--list']:
    if state.get('fail_list'):
        result = 1
    else:
        for row in state['maps']: print(' '.join(row))
elif len(args) == 4 and args[1] == '--no-rebind':
    if state.get('race_insert'):
        state['maps'].append(['foreign', args[2], 'tcp:62000'])
        state['race_insert'] = False
    if state.get('fail_bind') or any(row[1] == args[2] for row in state['maps']):
        result = 1
    else:
        state['maps'].append(['emulator-test', args[2], args[3]])
elif len(args) == 3 and args[1] == '--remove':
    state['maps'] = [row for row in state['maps'] if row[1] != args[2]]
else:
    raise AssertionError('Unexpected fake ADB command: ' + repr(args))
state_path.write_text(json.dumps(state))
sys.exit(result)
'''


class VmSshFixtureTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name).resolve()
        (self.root / 'tools').mkdir()
        (self.root / 'tools/ssh_test_server.py').write_text(SERVER)
        (self.root / 'tools/mode').write_text('ready')
        python = self.root / 'build/ssh-fixture/venv/bin/python'
        python.parent.mkdir(parents=True)
        python.symlink_to(sys.executable)
        self.adb = self.root / 'fake_adb.py'
        self.adb.write_text(ADB)
        self.state = self.root / 'adb-state.json'
        self.write_state({'maps': [], 'calls': []})
        self.output = self.root / 'validation'
        self.output.mkdir()
        try:
            self.module = importlib.import_module('tools.vm_ssh_fixture')
        except ModuleNotFoundError:
            self.module = None

    def write_state(self, value):
        self.state.write_text(json.dumps(value))

    def read_state(self):
        return json.loads(self.state.read_text())

    def fixture(self):
        self.assertIsNotNone(self.module, 'Owned VM SSH fixture implementation is missing')
        value = self.module.SshFixture(self.root,
            [sys.executable, str(self.adb), str(self.state), '-s', 'emulator-test'], self.output)
        self.addCleanup(value.close)
        return value

    def test_start_and_close_remove_only_owned_reverse_and_reap_server(self):
        state = self.read_state()
        state['maps'] = [['foreign', 'tcp:62001', 'tcp:62002']]
        self.write_state(state)
        value = self.fixture()
        endpoint = json.loads(value.start().read_text())
        self.assertTrue(value._process.poll() is None)
        mapping = 'tcp:' + str(endpoint['port'])
        self.assertIn(['emulator-test', mapping, mapping], self.read_state()['maps'])
        cleanup = value.close()
        self.assertEqual(cleanup['status'], 'complete', cleanup)
        self.assertTrue(cleanup['reverse']['removed'])
        self.assertTrue(cleanup['server']['listener_closed'])
        self.assertEqual(cleanup['server']['live_workers'], 0)
        self.assertIsNotNone(value._process.poll())
        self.assertTrue(value._log.closed)
        self.assertEqual(self.read_state()['maps'], [['foreign', 'tcp:62001', 'tcp:62002']])
        calls = self.read_state()['calls']
        self.assertIn(['reverse', '--no-rebind', mapping, mapping], calls)
        self.assertIn(['reverse', '--remove', mapping], calls)
        self.assertFalse(any('--remove-all' in call for call in calls))
        self.assertEqual(value.close(), cleanup)
        self.assertEqual(self.read_state()['calls'], calls)

    def test_existing_reverse_collision_is_never_rebound_or_removed(self):
        value = self.fixture()
        original_run = subprocess.run
        def collided(command, **kwargs):
            if command[-2:] == ['reverse', '--list']:
                endpoint = json.loads((self.output / 'ssh-fixture/endpoint.json').read_text())
                state = self.read_state()
                state['maps'] = [['foreign', 'tcp:' + str(endpoint['port']), 'tcp:62000']]
                self.write_state(state)
            return original_run(command, **kwargs)
        with patch.object(self.module.subprocess, 'run', side_effect=collided):
            with self.assertRaisesRegex(RuntimeError, 'collision|already|사용 중'):
                value.start()
        self.assertEqual(len(self.read_state()['maps']), 1)
        self.assertTrue(all(call == ['reverse', '--list'] for call in self.read_state()['calls']))
        self.assertIsNotNone(value._process.poll())
        self.assertEqual(value.close()['status'], 'complete')

    def test_collision_after_inventory_is_refused_by_no_rebind(self):
        state = self.read_state()
        state['race_insert'] = True
        self.write_state(state)
        value = self.fixture()
        with self.assertRaises(RuntimeError):
            value.start()
        state = self.read_state()
        self.assertEqual(len(state['maps']), 1)
        self.assertEqual(state['maps'][0][2], 'tcp:62000')
        self.assertFalse(any('--remove' in call for call in state['calls']))
        self.assertIsNotNone(value._process.poll())

    def test_invalid_endpoint_stops_server_before_any_reverse_write(self):
        (self.root / 'tools/mode').write_text('invalid-endpoint')
        value = self.fixture()
        with self.assertRaisesRegex(RuntimeError, 'endpoint|fixture'):
            value.start()
        self.assertEqual(self.read_state()['calls'], [])
        self.assertIsNotNone(value._process.poll())
        self.assertTrue(value.close()['server']['listener_closed'])

    def test_endpoint_publication_waits_for_complete_json(self):
        (self.root / 'tools/mode').write_text('partial-endpoint')
        value = self.fixture()
        endpoint = value.start()
        self.assertEqual(json.loads(endpoint.read_text())['host'], '127.0.0.1')
        self.assertEqual(value.close()['status'], 'complete')

    def test_missing_endpoint_has_bounded_wait_and_cleanup(self):
        (self.root / 'tools/mode').write_text('no-endpoint')
        value = self.fixture()
        with patch.object(self.module, 'START_TIMEOUT', .3):
            with self.assertRaisesRegex(RuntimeError, 'endpoint|fixture'):
                value.start()
        self.assertEqual(self.read_state()['calls'], [])
        self.assertIsNotNone(value._process.poll())
        self.assertEqual(value.close()['status'], 'complete')

    def test_reverse_creation_failure_still_stops_server(self):
        state = self.read_state()
        state['fail_bind'] = True
        self.write_state(state)
        value = self.fixture()
        with self.assertRaises(RuntimeError):
            value.start()
        self.assertEqual(self.read_state()['maps'], [])
        self.assertFalse(any('--remove' in call for call in self.read_state()['calls']))
        self.assertIsNotNone(value._process.poll())
        self.assertEqual(value.close()['status'], 'complete')

    def test_replaced_reverse_is_preserved_at_close(self):
        value = self.fixture()
        endpoint = json.loads(value.start().read_text())
        state = self.read_state()
        state['maps'] = [['foreign', 'tcp:' + str(endpoint['port']), 'tcp:62000']]
        self.write_state(state)
        cleanup = value.close()
        self.assertTrue(cleanup['reverse']['ownership_lost'])
        self.assertFalse(cleanup['reverse']['removed'])
        self.assertEqual(self.read_state()['maps'], state['maps'])
        self.assertFalse(any('--remove' in call for call in self.read_state()['calls']))
        self.assertIsNotNone(value._process.poll())

    def test_unconfirmed_reverse_inventory_reports_incomplete_without_removal(self):
        value = self.fixture()
        value.start()
        state = self.read_state()
        state['fail_list'] = True
        self.write_state(state)
        cleanup = value.close()
        self.assertEqual(cleanup['status'], 'incomplete')
        self.assertFalse(any('--remove' in call for call in self.read_state()['calls']))
        self.assertTrue(cleanup['server']['listener_closed'])
        self.assertIsNotNone(value._process.poll())

    def test_live_server_worker_receipt_is_not_complete_cleanup(self):
        (self.root / 'tools/mode').write_text('live-worker')
        value = self.fixture()
        value.start()
        cleanup = value.close()
        self.assertEqual(cleanup['status'], 'incomplete')
        self.assertEqual(cleanup['server']['live_workers'], 1)
        self.assertTrue(cleanup['reverse']['removed'])

    def test_missing_dependencies_give_workspace_preparation_instruction(self):
        (self.root / 'build/ssh-fixture/venv/bin/python').unlink()
        value = self.fixture()
        with self.assertRaisesRegex(RuntimeError, 'tools/prepare_ssh_fixture.py'):
            value.start()
        self.assertEqual(self.read_state()['calls'], [])
        self.assertEqual(list(self.output.iterdir()), [])


if __name__ == '__main__':
    unittest.main()
