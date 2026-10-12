"""Exercise the real binary publisher and kernel no-replace move, preserving image/user files."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))


@unittest.skipUnless((JDK / 'bin/javac').is_file(), 'host JDK required')
class OmarchyNativeUpdateTests(unittest.TestCase):
    def test_watchdog_publication_preserves_stock_image_and_collision_data(self):
        self.exercise('HyprlandWatchdog', 'prepareWatchdog', 'usr/bin/start-hyprland',
            'omarchy-watchdog/start-hyprland',
            '39f0a45a6cf881b10e16244cee9e508d80bb9db8a7ce6b19b83f99bcd6adbca4',
            'build/omarchy-watchdog-20261008-03/components/start-hyprland-stock',
            production='build/diagnostics/gpu-gui-failure-20261008/watchdog-deployment-v3-source/android/src/dev/loopy/desktop/OmarchyNativeUpdate.java')

    def test_v4_watchdog_is_the_active_version_and_preserves_stock_and_collisions(self):
        self.exercise('HyprlandWatchdog', 'prepareWatchdog', 'usr/bin/start-hyprland',
            'omarchy-watchdog-v4/start-hyprland',
            'cbbba746c29b30736b04d23501687eadf0e6d36ed4cd9d5c942ad13481b2be7c',
            'build/omarchy-watchdog-20261008-04/components/start-hyprland-stock')

    def test_native_update_verifies_bytes_without_replacing_image_or_existing_files(self):
        self.exercise('Hyprland', 'prepare', 'usr/bin/Hyprland', 'omarchy-native/Hyprland',
            'f9bef874e04f4cc16b0e18d579671d002c868927886c4b528eeed1e0307a8955',
            'build/deliverables/Omarchy-2026-10-07-arm64-output-orientation-reference/Hyprland')

    def test_aquamarine_update_verifies_bytes_without_replacing_image_or_existing_files(self):
        self.exercise('Aquamarine', 'prepareAquamarine', 'usr/lib/libaquamarine.so.0.15.1',
            'omarchy-native/aquamarine/libaquamarine.so.0.15.1',
            '47e20a15c246b73880ec637c5334316ba5b85ade668537aade4d8484aec548a4',
            'build/deliverables/Omarchy-2026-10-07-arm64-reference/libaquamarine.so.0.15.1')

    def test_native_no_replace_allows_the_bounded_aquamarine_label(self):
        source = (ROOT / 'native/files/cache_move_jni.c').read_text()
        self.assertIn('strncmp(target_name, "Aquamarine-", 11)', source)

    def test_toolkit_update_verifies_bytes_without_replacing_image_or_existing_files(self):
        self.exercise('Hyprtoolkit', 'prepareToolkit', 'usr/lib/libhyprtoolkit.so.0.6.0',
            'omarchy-native/hyprtoolkit/libhyprtoolkit.so.0.6.0',
            '2599af0dac9d026d327aacbc594c5ae692cab324ff7092e86480b8772aa43eb9',
            'build/deliverables/Omarchy-2026-10-07-arm64-toolkit-shm-reference/base-libhyprtoolkit.so.0.6.0')

    def exercise(self, component, method, guest, asset, sha, preimage, production=None):
        boundaries = {
            'android/content/Context.java': '''package android.content;
public class Context {
 private final java.io.File files; public Context(java.io.File f){files=f;}
 public java.io.File getFilesDir(){return files;}
 public android.content.res.AssetManager getAssets(){return new android.content.res.AssetManager();}
}''',
            'android/content/res/AssetManager.java': '''package android.content.res;
public class AssetManager { public java.io.InputStream open(String name)throws java.io.IOException {
 return java.nio.file.Files.newInputStream(java.nio.file.Path.of(System.getProperty("owned.assets")).resolve(name));}}
''',
            'dev/loopy/desktop/NativeCase.java': r'''package dev.loopy.desktop;
import android.content.Context; import java.nio.file.*; import java.lang.reflect.*;
public class NativeCase {
 static final String SHA=System.getProperty("owned.sha"), COMPONENT=System.getProperty("owned.component"), ASSET=System.getProperty("owned.asset");
 static void require(boolean value,String why){if(!value)throw new AssertionError(why);}
 static Path prepare(Path files,Path root)throws Exception {
  try {return (Path)Class.forName("dev.loopy.desktop.OmarchyNativeUpdate")
   .getDeclaredMethod(System.getProperty("owned.method"),Context.class,Path.class).invoke(null,new Context(files.toFile()),root);}
  catch(ClassNotFoundException missing){throw new AssertionError("No production native component update",missing);}
  catch(InvocationTargetException e){throw (Exception)e.getCause();}
 }
 static void rejected(Path files,Path root)throws Exception {
  try{prepare(files,root);throw new AssertionError("Unsafe native update accepted");}
  catch(java.io.IOException expected){}
  try(var paths=Files.list(files)){require(paths.noneMatch(p->p.getFileName().toString().startsWith(".loopy-native-")),"staging leaked");}
 }
 static String hash(Path p)throws Exception {
  var sha=java.security.MessageDigest.getInstance("SHA-256");
  try(var in=Files.newInputStream(p)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)sha.update(b,0,n);}
  return java.util.HexFormat.of().formatHex(sha.digest());
 }
 public static void main(String[] args)throws Exception {
  Path base=Path.of(args[0]).toRealPath(), files=Files.createDirectory(base.resolve("files")), root=Files.createDirectory(base.resolve("arch"));
  Path original=root.resolve(System.getProperty("owned.guest"));Files.createDirectories(original.getParent());
  Files.copy(Path.of(System.getProperty("owned.preimage")),original);original.toFile().setExecutable(true);
  String originalHash=hash(original);Path keep=files.resolve("keep");Files.writeString(keep,"USER_DATA");
  Path target=prepare(files,root);
  require(target.equals(files.resolve(COMPONENT+"-"+SHA)),"component is not versioned outside the image");
  require(hash(target).equals(SHA)&&Files.isExecutable(target),"published binary is incomplete or not executable");
  var time=Files.getLastModifiedTime(target);require(prepare(files,root).equals(target),"repeat changes version");
  require(time.equals(Files.getLastModifiedTime(target)),"repeat overwrote published binary");
  require(hash(original).equals(originalHash)&&Files.readString(keep).equals("USER_DATA"),"image or user data changed");
  // Kernel collision must preserve both source and destination, even for a broken link.
  Method move=Class.forName("dev.loopy.desktop.OmarchyNativeUpdate").getDeclaredMethod("moveNoReplace",String.class,String.class);move.setAccessible(true);
  Path staged=files.resolve(".loopy-native-00000000-0000-0000-0000-000000000001.tmp");Files.writeString(staged,"STAGED");
  for(String forbidden:new String[]{"Unknown-"+SHA,COMPONENT+"-bad",COMPONENT+"-"+SHA+"0"}){
   require((Integer)move.invoke(null,staged.toString(),files.resolve(forbidden).toString())<0,"unallowlisted native target accepted");
   require(Files.readString(staged).equals("STAGED"),"invalid target consumed staging");}
  require((Integer)move.invoke(null,staged.toString(),target.toString())==1,"kernel replaced existing binary");
  require(Files.readString(staged).equals("STAGED")&&hash(target).equals(SHA),"collision modified data");
  Files.delete(target);Files.createSymbolicLink(target,files.resolve("missing"));
  require((Integer)move.invoke(null,staged.toString(),target.toString())==1,"kernel replaced broken link");Files.delete(staged);
  rejected(files,root);require(Files.isSymbolicLink(target),"broken link removed");Files.delete(target);
  Files.createSymbolicLink(target,keep);rejected(files,root);require(Files.readString(keep).equals("USER_DATA"),"link referent changed");Files.delete(target);
  Files.createDirectory(target);Files.writeString(target.resolve("mine"),"KEEP");rejected(files,root);
  require(Files.readString(target.resolve("mine")).equals("KEEP"),"directory changed");Files.delete(target.resolve("mine"));Files.delete(target);
  Files.writeString(target,"CORRUPT");rejected(files,root);require(Files.readString(target).equals("CORRUPT"),"corrupt existing data replaced");Files.delete(target);
  // Invalid APK bytes must never become a published executable.
  String assets=System.getProperty("owned.assets");Path badRoot=base.resolve("bad-assets"), bad=badRoot.resolve(ASSET);Files.createDirectories(bad.getParent());
  System.setProperty("owned.assets",badRoot.toString());Files.writeString(bad,"TRUNCATED");rejected(files,root);
  require(!Files.exists(target),"truncated asset published");
  Files.copy(Path.of(assets).resolve(ASSET),bad,StandardCopyOption.REPLACE_EXISTING);
  try(var f=new java.io.RandomAccessFile(bad.toFile(),"rw")){f.seek(100);f.writeByte(f.readByte()^1);}
  rejected(files,root);require(!Files.exists(target),"corrupt asset published");
  Files.copy(Path.of(assets).resolve(ASSET),bad,StandardCopyOption.REPLACE_EXISTING);
  Files.write(bad,new byte[]{1},StandardOpenOption.APPEND);rejected(files,root);require(!Files.exists(target),"oversize asset published");
  System.setProperty("owned.assets",assets);
  // An unexpected image must stop before publication, preserving its exact content.
  Files.writeString(original,"UNEXPECTED_BASE");rejected(files,root);
  require(Files.readString(original).equals("UNEXPECTED_BASE")&&!Files.exists(target),"unexpected base modified");
  Files.delete(original);Files.createSymbolicLink(original,Path.of(System.getProperty("owned.preimage")));rejected(files,root);
  require(Files.isSymbolicLink(original),"image link removed");
  System.out.println("native component publication, no-replace collision, bounds, identity and preservation passed");
 }
}''',
        }
        with tempfile.TemporaryDirectory(prefix='loopy-native-update-') as directory:
            base = Path(directory); sources = []
            for name, body in boundaries.items():
                path = base / name; path.parent.mkdir(parents=True, exist_ok=True); path.write_text(body); sources.append(path)
            production = ROOT / (production or 'android/src/dev/loopy/desktop/OmarchyNativeUpdate.java')
            if production.exists(): sources.append(production)
            classes = base / 'classes'; classes.mkdir()
            compiled = subprocess.run([str(JDK / 'bin/javac'), '-d', str(classes), *map(str, sources)], capture_output=True, text=True, timeout=30)
            self.assertEqual(compiled.returncode, 0, compiled.stdout + compiled.stderr)
            platform = 'darwin' if sys.platform == 'darwin' else 'linux'
            library = base / ('libloopy_files.dylib' if sys.platform == 'darwin' else 'libloopy_files.so')
            native = subprocess.run(['clang', '-shared', '-fPIC', '-Wall', '-Werror', '-I' + str(JDK / 'include'),
                '-I' + str(JDK / 'include' / platform), str(ROOT / 'native/files/cache_move_jni.c'), '-o', str(library)], capture_output=True, text=True, timeout=30)
            self.assertEqual(native.returncode, 0, native.stdout + native.stderr)
            run = subprocess.run([str(JDK / 'bin/java'), '-Djava.library.path=' + str(base),
                '-Downed.assets=' + str(ROOT / 'android/assets'),
                '-Downed.preimage=' + str(ROOT / preimage), '-Downed.component=' + component,
                '-Downed.method=' + method, '-Downed.guest=' + guest, '-Downed.asset=' + asset, '-Downed.sha=' + sha,
                '-cp', str(classes), 'dev.loopy.desktop.NativeCase', str(base)], capture_output=True, text=True, timeout=30)
            self.assertEqual(run.returncode, 0, run.stdout + run.stderr)


if __name__ == '__main__': unittest.main()
