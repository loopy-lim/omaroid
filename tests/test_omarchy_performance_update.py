import ast
import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location('performance_update', ROOT/'termux/omarchy_performance_update.py')
m = importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
OLD = ROOT/'tests/fixtures/performance-predecessor'

class PerformanceUpdateTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();base=Path(self.temp.name).resolve()
        self.home=base/'home';self.prefix=base/'usr';self.root=self.home/'.local/share/loopy-omarchy'
        self.guest=self.prefix/'var/lib/proot-distro/containers/loopy-omarchy/rootfs/home/omarchy'
        for p in (self.root,self.prefix/'bin',self.guest/'.config',self.guest/'.local/share'):p.mkdir(parents=True)
        old=(OLD/'omarchy_terminal.py').read_bytes()
        self.pins=next(ast.literal_eval(n.value) for n in ast.parse(old).body if isinstance(n,ast.Assign) and any(isinstance(t,ast.Name) and t.id=='RUNTIME_SHA' for t in n.targets))
        for name in self.pins:
            source=OLD/name if (OLD/name).exists() else ROOT/'termux'/name
            (self.root/name).write_bytes(source.read_bytes())
        (self.prefix/'bin/loopy-omarchy').write_bytes(old)
        self.state=self.root/'runtime-state.json';self.state.write_text(json.dumps({'phase':'stopped','terminationConfirmed':True}))
        (self.root/'install.json').write_text(json.dumps({'uid':os.getuid(),'runtime_files':self.pins}))
        for name in ('install.lock','runtime-control.lock'):(self.root/name).touch(mode=0o600)
        self.flags=self.guest/'.config/chromium-flags.conf';self.flags.write_text('--use-angle=vulkan\n--load-extension=/existing/one,/existing/two\n')
    def tearDown(self):self.temp.cleanup()
    def run_update(self):return m.update(self.home,self.prefix,ROOT/'termux')
    def test_update_preserves_extensions_and_backups_and_is_idempotent(self):
        original=self.flags.read_bytes();result=self.run_update();self.assertEqual(result['status'],'INSTALLED')
        self.assertIn('/existing/one,/existing/two,/home/omarchy/',self.flags.read_text())
        row=json.loads((self.root/m.JOURNAL).read_text());self.assertEqual(Path(row['backups'][str(self.flags)]['path']).read_bytes(),original)
        self.assertEqual(self.run_update()['status'],'ALREADY_INSTALLED')
    def test_running_session_refused_without_mutation(self):
        self.state.write_text(json.dumps({'phase':'ready','terminationConfirmed':False}))
        with self.assertRaisesRegex(ValueError,'save-work'):self.run_update()
        self.assertFalse((self.root/m.JOURNAL).exists())
    def test_unknown_predecessor_refused(self):
        (self.root/'processes.py').write_text('unrelated user changes')
        with self.assertRaisesRegex(ValueError,'unknown-runtime'):self.run_update()
        self.assertFalse((self.root/m.JOURNAL).exists())
    def test_interrupted_update_retains_backups_and_refuses_blind_retry(self):
        real=m.atomic
        def interrupted(path,data,mode):
            if path==self.root/'processes.py':raise OSError('simulated write failure')
            return real(path,data,mode)
        with patch.object(m,'atomic',side_effect=interrupted),self.assertRaises(OSError):self.run_update()
        self.assertTrue((self.root/'performance-predecessor-20261012/0-processes.py').exists())
        with self.assertRaisesRegex(ValueError,'incomplete-update'):self.run_update()

if __name__=='__main__':unittest.main()
