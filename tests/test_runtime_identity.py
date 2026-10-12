"""Real account-table projection filesystem behavior; Android UID API is the only host boundary."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))


@unittest.skipUnless((JDK / 'bin/javac').is_file(), 'host JDK required')
class RuntimeIdentityTests(unittest.TestCase):
    def test_projection_preserves_image_existing_accounts_and_rejects_profile_links(self):
        context = '''package android.content; public class Context {
          private final java.io.File files; public Context(java.io.File f) {files=f;}
          public java.io.File getFilesDir() {return files;} }'''
        identity = '''package android.system; public class Os {
          public static int getuid() {return 31337;} public static int getgid() {return 30303;} }'''
        case = '''package dev.loopy.desktop;
import android.content.Context; import java.nio.file.*;
public class IdentityCase {
 public static void main(String[] args) throws Exception {
  Path base=Path.of(args[0]), files=Files.createDirectory(base.resolve("files"));
  Path root=Files.createDirectory(base.resolve("image")), etc=Files.createDirectory(root.resolve("etc"));
  String passwd="root:x:0:0:root:/root:/bin/sh\\ndaemon:x:2:2:daemon:/:/bin/false\\n";
  String group="root:x:0:\\ndaemon:x:2:\\n";
  Files.writeString(etc.resolve("passwd"),passwd); Files.writeString(etc.resolve("group"),group);
  Context context=new Context(files.toFile());
  RuntimeIdentity.Tables first=RuntimeIdentity.prepare(context,root);
  String projected=Files.readString(first.passwd);
  if (!projected.startsWith(passwd) || !projected.contains(":31337:30303:")) throw new AssertionError("real UID/GID lookup projection");
  if (!Files.readString(first.group).startsWith(group) || !Files.readString(first.group).contains(":30303:")) throw new AssertionError("primary group projection");
  if (!Files.readString(etc.resolve("passwd")).equals(passwd) || !Files.readString(etc.resolve("group")).equals(group)) throw new AssertionError("image account data changed");
  String existing=passwd+"existing:x:31337:30303:Existing:/home/existing:/bin/sh\\n";
  Files.writeString(etc.resolve("passwd"),existing);
  if (!Files.readString(RuntimeIdentity.prepare(context,root).passwd).equals(existing)) throw new AssertionError("existing UID account overwritten or duplicated");
  Path profile=files.resolve("keep-profile"); Files.writeString(profile,"KEEP_USER_PROFILE");
  Files.delete(first.passwd); Files.createSymbolicLink(first.passwd,profile);
  try {RuntimeIdentity.prepare(context,root); throw new AssertionError("followed profile link");} catch(java.io.IOException expected) { }
  if (!Files.readString(profile).equals("KEEP_USER_PROFILE")) throw new AssertionError("profile link target changed");
  if (!Files.readString(etc.resolve("passwd")).equals(existing)) throw new AssertionError("image changed during rejected update");
  System.out.println("image and existing accounts preserved; real UID/GID added; profile links rejected");
 }
}'''
        with tempfile.TemporaryDirectory(prefix='loopy-identity-') as directory:
            base = Path(directory)
            sources = []
            for name, text in [('android/content/Context.java', context), ('android/system/Os.java', identity),
                               ('dev/loopy/desktop/IdentityCase.java', case)]:
                file = base / name; file.parent.mkdir(parents=True, exist_ok=True); file.write_text(text); sources.append(file)
            classes = base / 'classes'; classes.mkdir()
            sources.append(ROOT / 'android/src/dev/loopy/desktop/RuntimeIdentity.java')
            build = subprocess.run([str(JDK / 'bin/javac'), '-d', str(classes), *map(str, sources)],
                                   capture_output=True, text=True, timeout=30)
            self.assertEqual(build.returncode, 0, build.stdout + build.stderr)
            working = base / 'case'; working.mkdir()
            run = subprocess.run([str(JDK / 'bin/java'), '-cp', str(classes), 'dev.loopy.desktop.IdentityCase', str(working)],
                                 capture_output=True, text=True, timeout=15)
            self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
