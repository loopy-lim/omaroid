"""Owned child processes prove audio startup/failure does not replace desktop ownership."""
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'android/assets/omarchy-bridge/audio_services.py'


class DesktopAudioTests(unittest.TestCase):
    def load(self):
        self.assertTrue(SOURCE.is_file(), 'Omarchy has no session-owned PipeWire/Pulse supervisor')
        spec = importlib.util.spec_from_file_location('owned_audio_services', SOURCE)
        module = importlib.util.module_from_spec(spec)
        exec(compile(SOURCE.read_text(), str(SOURCE), 'exec'), module.__dict__)
        return module

    def fixture(self, root, unavailable=False):
        audio = root / 'audio'; audio.mkdir(mode=0o700)
        (audio / 'config').mkdir(); os.mkfifo(audio / 'audio.pcm', 0o600)
        (audio/'android-state.json').write_text('{"state":"ready"}');(audio/'android-state.json').chmod(0o600)
        programs = {}
        for name in ('pipewire', 'wireplumber', 'pipewire-pulse', 'pactl'):
            file = root / name
            file.write_text('#!/usr/bin/env python3\nimport os,time,pathlib\n'
                'base=pathlib.Path(os.environ["OWNED_TEST"])\n'
                '(base/(pathlib.Path(__file__).name+".pid")).write_text(str(os.getpid()))\n'
                'assert os.environ["XDG_CONFIG_HOME"] == str(base/"audio/config")\n'
                'assert os.environ["HOME"] == "PRESERVED_HOME"\n'
                + ('raise SystemExit(1)\n' if name == 'pactl' and unavailable else
                   'print("loopy_android_sink")\nraise SystemExit(0)\n' if name == 'pactl' else 'time.sleep(30)\n'))
            file.chmod(0o700); programs[name] = str(file)
        desktop = root / 'desktop'
        desktop.write_text('#!/usr/bin/env python3\nimport os,time,pathlib\n'
            'base=pathlib.Path(os.environ["OWNED_TEST"])\n'
            '(base/"desktop.config").write_text(os.environ["XDG_CONFIG_HOME"])\n'
            'time.sleep(.15)\nraise SystemExit(7)\n')
        desktop.chmod(0o700)
        return audio, programs, desktop

    def execute(self, unavailable):
        module = self.load()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); audio, programs, desktop = self.fixture(root, unavailable)
            env = dict(os.environ, OWNED_TEST=tmp, HOME='PRESERVED_HOME', XDG_CONFIG_HOME='USER_CONFIG')
            code = module.serve([str(desktop)], audio, env, programs, readiness_seconds=.3)
            self.assertEqual(code, 7, 'audio changed the original desktop exit status')
            self.assertEqual((root/'desktop.config').read_text(), 'USER_CONFIG', 'audio config leaked into applications')
            state = json.loads((audio/'state.json').read_text())
            self.assertEqual(state['ready'], not unavailable)
            for name in ('pipewire', 'wireplumber', 'pipewire-pulse'):
                pid = int((root/(name+'.pid')).read_text())
                with self.assertRaises(ProcessLookupError): os.kill(pid, 0)
            self.assertTrue((audio/'audio.pcm').is_fifo(), 'cleanup removed another owner\'s FIFO')

    def test_ready_audio_keeps_user_config_and_reaps_all_owned_children(self):
        self.execute(False)

    def test_audio_failure_preserves_desktop_and_records_unavailable(self):
        self.execute(True)

    def test_redirected_or_public_audio_directory_cannot_start_processes(self):
        module = self.load()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); audio, programs, desktop = self.fixture(root)
            audio.chmod(0o755)
            with self.assertRaises(ValueError): module.serve([str(desktop)], audio, {}, programs)
            audio.chmod(0o700); link = root/'linked'; link.symlink_to(audio)
            with self.assertRaises(ValueError): module.serve([str(desktop)], link, {}, programs)
            self.assertFalse((root/'pipewire.pid').exists())

    def test_android_output_failure_is_reported_and_owned_audio_children_stop(self):
        module=self.load()
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);audio,programs,desktop=self.fixture(root)
            desktop.write_text("#!/usr/bin/env python3\nimport os,pathlib,time\np=pathlib.Path(os.environ['OWNED_TEST'])/'audio/android-state.json'\np.write_text('{\"state\":\"unavailable\"}')\ntime.sleep(.2)\n")
            env=dict(os.environ,OWNED_TEST=tmp,HOME='PRESERVED_HOME',XDG_CONFIG_HOME='USER_CONFIG')
            self.assertEqual(module.serve([str(desktop)],audio,env,programs,readiness_seconds=.3),0)
            self.assertEqual(json.loads((audio/'state.json').read_text())['reason'],'android-output-unavailable')
            for name in ('pipewire','wireplumber','pipewire-pulse'):
                with self.assertRaises(ProcessLookupError):os.kill(int((root/(name+'.pid')).read_text()),0)

    def test_owned_source_companion_is_supervised_without_changing_playback_or_home(self):
        module=self.load()
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);audio,programs,desktop=self.fixture(root)
            (audio/'session').write_text('session-current\n');(audio/'session').chmod(0o600)
            activation='a'*32;owned=audio/('mic-'+activation);owned.mkdir(mode=0o700);os.mkfifo(owned/'input.pcm',0o600)
            request=audio/'microphone-request.json'
            request.write_text(json.dumps({'action':'start','session':'session-current','activation':activation}));request.chmod(0o600)
            pactl=root/'pactl'
            pactl.write_text("#!/usr/bin/env python3\nimport os,pathlib,json,sys\n"
                "base=pathlib.Path(os.environ['OWNED_TEST'])\nassert os.environ['HOME']=='PRESERVED_HOME'\n"
                "assert os.environ['XDG_CONFIG_HOME']==str(base/'audio/config')\n"
                "with (base/'mic-commands').open('a') as log: log.write(json.dumps(sys.argv[1:])+'\\n')\n"
                "if sys.argv[1]=='get-default-sink': print('loopy_android_sink')\n"
                "elif sys.argv[1]=='load-module': print('41')\n"
                "elif sys.argv[1]=='unload-module': pass\n"
                "elif sys.argv[1:]==['-f','json','list','sources']: print(json.dumps([{'name':'loopy_android_microphone','state':'SUSPENDED','mute':False}]))\n"
                "else: raise SystemExit(3)\n")
            pactl.chmod(0o700)
            env=dict(os.environ,OWNED_TEST=tmp,HOME='PRESERVED_HOME',XDG_CONFIG_HOME='USER_CONFIG')
            self.assertEqual(module.serve([str(desktop)],audio,env,programs,readiness_seconds=.3),7)
            self.assertTrue((audio/'microphone-state.json').is_file(),'source companion never executed')
            state=json.loads((audio/'microphone-state.json').read_text())
            self.assertEqual(state['state'],'off','source was not unloaded before audio children stopped')
            commands=[json.loads(line) for line in (root/'mic-commands').read_text().splitlines()]
            self.assertEqual([args for args in commands if args[0]=='unload-module'],[['unload-module','41']])
            self.assertEqual((root/'desktop.config').read_text(),'USER_CONFIG')
            self.assertTrue((owned/'input.pcm').is_fifo(),'guest removed Android-owned activation FIFO')
