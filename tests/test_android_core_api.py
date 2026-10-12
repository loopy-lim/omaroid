"""Compile the product against Android core classes, not the host JDK's API."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path('/Users/loopy/.sdkman/candidates/java/17.0.10-tem')
SDK = Path.home() / 'Library/Android/sdk'
JAR = SDK / 'platforms/android-36/android.jar'
sys.path.insert(0, str(ROOT / 'tools'))
import build_android


@unittest.skipUnless(JAR.is_file() and (JDK/'bin/javac').is_file(), 'Android SDK/JDK required')
class AndroidCoreApiTests(unittest.TestCase):
    def test_product_compiles_using_device_core_api(self):
        with tempfile.TemporaryDirectory() as temp:
            result = subprocess.run([str(JDK/'bin/javac'), '-source', '8', '-target', '8',
                '-Xlint:-options', '-bootclasspath', str(JAR)+os.pathsep+str(SDK/'build-tools/36.1.0/core-lambda-stubs.jar'), '-classpath', str(JAR),
                '-encoding', 'UTF-8', '-d', temp,
                *map(str, (ROOT/'android/src').rglob('*.java'))], capture_output=True, text=True, timeout=45)
            self.assertEqual(result.returncode, 0, result.stderr)

    def test_apk_builder_rejects_host_only_java_api_before_dex(self):
        config = build_android.discover_tools(SDK, JDK)
        config['env']['LOOPY_DEBUG_STORE_PASSWORD'] = 'android'
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            manifest = directory/'AndroidManifest.xml'
            manifest.write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.loopy.apiguard"><application/></manifest>')
            source = directory/'Unsupported.java'
            source.write_text('package dev.loopy.apiguard; class Unsupported {void broken(java.nio.file.Path p) throws Exception {java.nio.file.Files.writeString(p,"x");}}')
            with self.assertRaisesRegex(build_android.BuildError, r'javac failed.*'):
                build_android.compile_apk(config, manifest, [source], directory/'build', directory/'app.apk', ROOT/'build/debug.keystore')

if __name__ == '__main__': unittest.main()
