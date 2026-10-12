"""Real copied builder/entrypoint, inert SDK/compiler substitutes, no native exec."""
from contextlib import ExitStack
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
import warnings
import zipfile

HERE=Path(__file__).resolve().parents[1]
ROOT=HERE.parents[2] if HERE.name.startswith('y900-runtime-default-') else HERE
sys.path.insert(0,str(ROOT));sys.path.insert(0,str(HERE/'tools'))
from tests.elf_fixture import arm64_elf
from android_elf import verify_android_elf


def load(name):
    spec=importlib.util.spec_from_file_location('draft_'+name,HERE/'tools'/(name+'.py'))
    module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module);return module


def digest(path):return hashlib.sha256(path.read_bytes()).hexdigest()


def project(root):
    for relative in ('android/AndroidManifest.xml','android/src/Public.java','build/desktop/rootfs.tar.gz',
                     'third_party/NOTICE.md','build/runtime/arm64-v8a/libproot.so',
                     'build/runtime/arm64-v8a/libproot_loader.so'):
        p=root/relative;p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(b'public owned fixture')
    (root/'android/AndroidManifest.xml').write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application android:extractNativeLibs="true"/></manifest>')
    for p in (root/'build/runtime/arm64-v8a').iterdir():p.write_bytes(arm64_elf())
    (root/'tools').mkdir()
    for p in (HERE/'tools').glob('*.py'):shutil.copyfile(p,root/'tools'/p.name)
    (root/'native').mkdir()
    candidate=HERE/'native/runtime-supervisor.c'
    (root/'native/runtime-supervisor.c').write_bytes(candidate.read_bytes())
    (root/'native/runtime-launcher.c').write_bytes((ROOT/'native/runtime-launcher.c').read_bytes())
    historical=root/'build/native/arm64-v8a/libloopy_runtime.so';historical.parent.mkdir(parents=True)
    historical.write_bytes(arm64_elf(b'historical-legacy-runtime'))
    (root/'build/native/runtime-launcher-receipt.json').write_bytes(b'historical-legacy-receipt')
    lib=root/'build/runtime-supervisor/arm64-v8a/libloopy_runtime.so';lib.parent.mkdir(parents=True)
    lib.write_bytes(arm64_elf(b'new-supervisor-fixture'))
    names=('native/runtime-supervisor.c','tools/build_runtime_supervisor.py','tools/runtime_supervisor_inputs.py','tools/android_elf.py')
    record={'api':28,'abi':'arm64-v8a','ndk':'27.1.12297006','source':'native/runtime-supervisor.c',
            'output':'build/runtime-supervisor/arm64-v8a/libloopy_runtime.so','inputs':{n:digest(root/n) for n in names},
            'source_sha256':digest(root/'native/runtime-supervisor.c'),'binary_sha256':digest(lib),
            'bytes':lib.stat().st_size,'link_flags':['-Wl,-z,max-page-size=16384','-Wl,-z,common-page-size=16384'],
            'elf':verify_android_elf(lib.read_bytes())}
    receipt=root/'build/runtime-supervisor/runtime-supervisor-receipt.json';receipt.write_text(json.dumps(record))
    return lib,receipt


def independent_inputs(builder,root):
    stack=ExitStack()
    stack.enter_context(mock.patch.object(builder,'select_proot',return_value=(root/'build/runtime/arm64-v8a/libproot.so',[])))
    for name in ('virgl_inputs','zstd_inputs','cache_files_inputs'):
        stack.enter_context(mock.patch.object(builder,name,return_value=(None,[])))
    for name in ('checked_catalog','arch_profile_inputs','alpine_profile_inputs','omarchy_input_inputs',
                 'omarchy_native_inputs','omarchy_watchdog_inputs','omarchy_watchdog_v4_inputs','wayland_host_inputs'):
        stack.enter_context(mock.patch.object(builder,name,return_value=[]))
    return stack


class Defaults(unittest.TestCase):
    def setUp(self):self.temp=tempfile.TemporaryDirectory();self.root=Path(self.temp.name).resolve();self.lib,self.receipt=project(self.root);self.b=load('build_android')
    def tearDown(self):self.temp.cleanup()
    def inputs(self):return self.b.require_inputs(self.root)

    def test_default_requires_supervisor_and_receipt_before_sdk(self):
        for missing in (self.lib,self.receipt):
            with self.subTest(missing=missing.name),independent_inputs(self.b,self.root):
                original=missing.read_bytes();missing.unlink()
                try:
                    with self.assertRaises(self.b.BuildError):self.inputs()
                finally:missing.write_bytes(original)

    def test_default_rejects_legacy_or_tampered_source_receipt_or_binary(self):
        for which in ('legacy-source','source','receipt','binary'):
            with self.subTest(which=which),independent_inputs(self.b,self.root):
                path=self.root/'native/runtime-supervisor.c' if which in ('legacy-source','source') else self.receipt if which=='receipt' else self.lib
                original=path.read_bytes()
                if which=='legacy-source':path.write_bytes((self.root/'native/runtime-launcher.c').read_bytes())
                elif which=='binary':path.write_bytes(arm64_elf(b'old-but-elf-valid'))
                else:path.write_bytes(original+b'changed')
                try:
                    with self.assertRaises(self.b.BuildError):self.inputs()
                finally:path.write_bytes(original)

    def test_matching_default_selects_source_bound_runtime_and_zip_identity(self):
        with independent_inputs(self.b,self.root):
            inputs=self.inputs()
        self.assertEqual(inputs['selected_runtime'],self.lib)
        self.assertIsNone(inputs['runtime_candidate'])
        self.assertIn(self.receipt,inputs['inputs'])
        self.assertIn(self.root/'native/runtime-supervisor.c',inputs['inputs'])
        self.assertIn('runtime_supervisor_inputs.py',inputs['runtime_input_verifier'])
        result=self.build(inputs)
        self.assertEqual(result['runtime_apk_entry']['sha256'],digest(self.lib))

    def test_default_rejects_symlink_artifact_receipt_and_source(self):
        for path in (self.lib,self.receipt,self.root/'native/runtime-supervisor.c'):
            with self.subTest(path=path.name),independent_inputs(self.b,self.root):
                data=path.read_bytes();alias=path.with_name(path.name+'.owned-target');path.rename(alias);path.symlink_to(alias.name)
                try:
                    with self.assertRaises(self.b.BuildError):self.inputs()
                finally:path.unlink();alias.rename(path)

    def build(self,inputs,zip_fault=None,mutate=False):
        config={'jdk':self.root/'jdk','sdk':self.root/'sdk','jar':self.root/'android.jar','tools':{'d8':self.root/'sdk-bin/d8'}}
        config['jar'].write_bytes(b'owned-platform');config['tools']['d8'].parent.mkdir(exist_ok=True)
        (config['tools']['d8'].parent/'core-lambda-stubs.jar').write_bytes(b'owned-stubs')
        def compile_apk(config,manifest,sources,workspace,output,*args,**kwargs):
            with zipfile.ZipFile(output,'w') as z:
                z.writestr('classes.dex',b'inert-sdk-output')
                if zip_fault!='missing':
                    z.writestr('lib/arm64-v8a/libloopy_runtime.so',b'wrong' if zip_fault=='swapped' else self.lib.read_bytes())
                if zip_fault=='duplicate':z.writestr('lib/arm64-v8a/libloopy_runtime.so',self.lib.read_bytes())
            if mutate:
                p=self.root/'native/runtime-supervisor.c';p.write_bytes(p.read_bytes()+b'changed-during-compile')
            return workspace
        with independent_inputs(self.b,self.root), \
             mock.patch.object(self.b,'tool_versions',return_value={}), \
             mock.patch.object(self.b,'create_keystore',return_value=self.root/'owned.keystore'), \
             mock.patch.object(self.b,'compile_apk',side_effect=compile_apk),warnings.catch_warnings():
            warnings.simplefilter('ignore',UserWarning)
            return self.b.build(self.root,config,inputs)

    def test_default_apk_missing_duplicate_or_swapped_entry_never_publishes(self):
        for fault in ('missing','duplicate','swapped'):
            with self.subTest(fault=fault),independent_inputs(self.b,self.root):
                inputs=self.inputs();old=self.root/'build/loopy-desktop-debug.apk';old.write_bytes(b'prior-apk')
                receipt=self.root/'build/build-receipt.json';receipt.write_bytes(b'prior-receipt')
                with self.assertRaises(self.b.BuildError):self.build(inputs,zip_fault=fault)
                self.assertEqual(old.read_bytes(),b'prior-apk');self.assertEqual(receipt.read_bytes(),b'prior-receipt')

    def test_default_source_change_during_mock_sdk_does_not_publish(self):
        with independent_inputs(self.b,self.root):inputs=self.inputs()
        with self.assertRaises(self.b.BuildError):self.build(inputs,mutate=True)
        self.assertFalse((self.root/'build/build-receipt.json').exists())

    def test_explicit_candidate_skips_invalid_canonical_default(self):
        self.receipt.write_bytes(b'preserved-invalid-canonical')
        candidate=self.root/'build/owned-candidate/candidate/libloopy_runtime.so';candidate.parent.mkdir(parents=True);candidate.write_bytes(arm64_elf())
        with independent_inputs(self.b,self.root),mock.patch.object(self.b,'runtime_reaping_inputs',return_value=(candidate,[])):
            inputs=self.b.require_inputs(self.root,runtime_arg='build/owned-candidate')
        self.assertEqual(inputs['selected_runtime'],candidate);self.assertNotIn(self.lib,inputs['native'])
        self.assertEqual(self.receipt.read_bytes(),b'preserved-invalid-canonical')


class OrdinaryProducer(unittest.TestCase):
    def test_wrong_ndk_and_mid_compile_source_drift_preserve_prior_tuple(self):
        for fault in ('wrong-ndk','source-drift'):
            with self.subTest(fault=fault),tempfile.TemporaryDirectory() as directory:
                root=Path(directory).resolve();library,receipt=project(root)
                before=(library.read_bytes(),receipt.read_bytes())
                historical=[root/'native/runtime-launcher.c',root/'tools/build_runtime_launcher.py',
                            root/'build/native/arm64-v8a/libloopy_runtime.so',root/'build/native/runtime-launcher-receipt.json']
                historical_before={p:p.read_bytes() for p in historical}
                producer=load('build_runtime_supervisor');producer.ROOT=root
                ndk=root/'ndk';compiler=ndk/'toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android28-clang'
                compiler.parent.mkdir(parents=True);compiler.write_bytes(b'inert compiler file')
                version='26.1.10909125' if fault=='wrong-ndk' else '27.1.12297006'
                (ndk/'source.properties').write_text('Pkg.Revision = '+version+'\n')
                def compile_only_to_private_temp(command,**kwargs):
                    Path(command[command.index('-o')+1]).write_bytes(arm64_elf())
                    source=root/'native/runtime-supervisor.c';source.write_bytes(source.read_bytes()+b'changed')
                with mock.patch.dict(os.environ,{'ANDROID_NDK_HOME':str(ndk)}), \
                     mock.patch.object(producer.subprocess,'run',side_effect=compile_only_to_private_temp) as called:
                    with self.assertRaises(RuntimeError):producer.main()
                    self.assertEqual(called.call_count,0 if fault=='wrong-ndk' else 1)
                self.assertEqual((library.read_bytes(),receipt.read_bytes()),before)
                self.assertEqual({p:p.read_bytes() for p in historical},historical_before)

    def test_default_producer_compiles_repaired_source_and_pins_receipt(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory).resolve();project(root);producer=load('build_runtime_supervisor');producer.ROOT=root
            historical=[root/'native/runtime-launcher.c',root/'tools/build_runtime_launcher.py',
                        root/'build/native/arm64-v8a/libloopy_runtime.so',root/'build/native/runtime-launcher-receipt.json']
            historical_before={p:p.read_bytes() for p in historical}
            ndk=root/'ndk';compiler=ndk/'toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android28-clang';compiler.parent.mkdir(parents=True);compiler.write_bytes(b'not executable SDK substitute')
            (ndk/'source.properties').write_text('Pkg.Revision = 27.1.12297006\n')
            commands=[]
            def inert_compile(command,**kwargs):
                commands.append(command);Path(command[command.index('-o')+1]).write_bytes(arm64_elf(b'inert-compiler-output'))
            with mock.patch.dict(os.environ,{'ANDROID_NDK_HOME':str(ndk)}),mock.patch.object(producer.subprocess,'run',side_effect=inert_compile):
                self.assertEqual(producer.main(),0)
            self.assertIn(str(root/'native/runtime-supervisor.c'),commands[0])
            self.assertNotIn(str(root/'native/runtime-launcher.c'),commands[0])
            record=json.loads((root/'build/runtime-supervisor/runtime-supervisor-receipt.json').read_bytes())
            self.assertEqual(record['ndk'],'27.1.12297006');self.assertEqual(record['source'],'native/runtime-supervisor.c')
            self.assertEqual(record['inputs']['native/runtime-supervisor.c'],digest(root/'native/runtime-supervisor.c'))
            self.assertEqual({p:p.read_bytes() for p in historical},historical_before)
            helper=load('runtime_supervisor_inputs');selected,closure=helper.checked_inputs(root)
            self.assertEqual(selected,root/'build/runtime-supervisor/arm64-v8a/libloopy_runtime.so')
            self.assertIn(root/'tools/build_runtime_supervisor.py',closure)

    def test_dev_entry_skips_stock_compile_only_for_explicit_candidate_or_inspection(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);(root/'dev').mkdir();(root/'tools').mkdir();entry=root/'dev/build';entry.write_bytes((HERE/'dev/build').read_bytes());entry.chmod(0o755)
            (root/'tools/build_runtime_supervisor.py').write_text("from pathlib import Path\nPath(__file__).parents[1].joinpath('producer-called').write_text('1')\n")
            (root/'tools/build_runtime_launcher.py').write_text("from pathlib import Path\nPath(__file__).parents[1].joinpath('legacy-called').write_text('1')\n")
            (root/'tools/build_android.py').write_text('import json,sys\nprint(json.dumps(sys.argv[1:]))\n')
            for args,called in (([],True),(['--runtime-candidate','build/owned'],False),(['--runtime-candidate=build/owned'],False),(['--check-inputs'],False)):
                with self.subTest(args=args):
                    marker=root/'producer-called'
                    if marker.exists():marker.unlink()
                    legacy=root/'legacy-called'
                    if legacy.exists():legacy.unlink()
                    result=subprocess.run([str(entry),*args],capture_output=True,text=True,timeout=5,env={**os.environ,'PYTHONDONTWRITEBYTECODE':'1'})
                    self.assertEqual(result.returncode,0,result.stderr);self.assertEqual(json.loads(result.stdout),args)
                    self.assertEqual(marker.exists(),called)
                    self.assertFalse(legacy.exists(),'ordinary dev entry compiled the historical launcher')

    def test_exact_reaper_source_retains_disjoint_apple_policy(self):
        legacy=(HERE/'reference/native/runtime-launcher.c').read_bytes() if (HERE/'reference').exists() else (HERE/'native/runtime-launcher.c').read_bytes()
        repaired=(HERE/'native/runtime-supervisor.c').read_bytes()
        old=b'        pid_t reaped = waitpid(child, &status,\n'
        replacement=b'''        /* While the leader stays alive, adopted daemon exits are still ours
         * to reap. Only the leader's own status ends the session below. */
        pid_t reaped = waitpid(
#ifdef __linux__
                              -1,
#else
                              child,
#endif
                              &status,
'''
        self.assertEqual(legacy.count(old),1)
        self.assertEqual(repaired,legacy.replace(old,replacement))
        self.assertEqual(hashlib.sha256(repaired).hexdigest(),'f87dcf9a622a7d5297f2b3ecab103ac33ab1124d7c4e83f8b1fa4dac7f186ed9')


if __name__=='__main__':unittest.main(verbosity=2)
