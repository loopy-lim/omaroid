"""Real Java extraction, immutable publication and preservation for signed remote clients."""
import gzip
import hashlib
import io
import os
from pathlib import Path
import subprocess
import tarfile
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))
ANDROID_STUBS = {
    'android/content/Context.java': '''package android.content; public class Context {
 private final java.io.File f,a;public Context(java.io.File files,java.io.File assets){f=files;a=assets;}
 public java.io.File getFilesDir(){return f;}public android.content.res.AssetManager getAssets(){return new android.content.res.AssetManager(a);}}''',
    'android/content/res/AssetManager.java': '''package android.content.res; public class AssetManager {
 private final java.io.File base;public AssetManager(java.io.File b){base=b;}
 public java.io.InputStream open(String name)throws java.io.IOException{return new java.io.FileInputStream(new java.io.File(base,name));}}''',
}


@unittest.skipUnless((JDK / 'bin/javac').is_file(), 'host JDK required')
class OmarchyRemoteRuntimeTests(unittest.TestCase):
    def run_java_case(self, base, fixtures, assets):
        sources = []
        for name, body in fixtures.items():
            path = base / name; path.parent.mkdir(parents=True, exist_ok=True); path.write_text(body); sources.append(path)
        sources += [ROOT / 'android/src/dev/loopy/desktop/RemoteClientRuntime.java',
                    ROOT / 'android/src/dev/loopy/desktop/ArchTarArchive.java']
        classes = base / 'classes'; classes.mkdir()
        compiled = subprocess.run([str(JDK / 'bin/javac'), '-d', str(classes), *map(str, sources)],
                                  capture_output=True, text=True, timeout=30)
        self.assertEqual(compiled.returncode, 0, compiled.stdout + compiled.stderr)
        run = subprocess.run([str(JDK / 'bin/java'), '-cp', str(classes), 'dev.loopy.desktop.RemoteCase',
                              str(base), str(assets)], capture_output=True, text=True, timeout=30)
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
        return run.stdout

    def test_verified_icon_caches_remain_fresh_without_touching_rejected_data(self):
        fixtures = {**ANDROID_STUBS, 'dev/loopy/desktop/RemoteCase.java': '''package dev.loopy.desktop;
import java.nio.file.*;import java.nio.file.attribute.FileTime;import android.content.Context;
public class RemoteCase {
 static void require(boolean b,String why){if(!b)throw new AssertionError(why);}
 static void fresh(Path cache)throws Exception {
  require(Files.getLastModifiedTime(cache).compareTo(Files.getLastModifiedTime(cache.getParent()))>=0,
    "verified icon cache is older than its theme: "+cache);
 }
 static void reject(Context c,Path root)throws Exception {
  try{RemoteClientRuntime.prepare(c,root);throw new AssertionError("invalid cache accepted");}catch(java.io.IOException expected){}
 }
 public static void main(String[] a)throws Exception {
  Path base=Path.of(a[0]),files=Files.createDirectory(base.resolve("files")),root=Files.createDirectory(base.resolve("image"));
  Files.writeString(root.resolve(".loopy-ready"),"7dcc1b5382007da2ef2a52d503ee646bdf863f00b45ad65098f8435d9689fd86");
  Context c=new Context(files.toFile(),Path.of(a[1]).toFile());Path bundle=RemoteClientRuntime.prepare(c,root);
  Path adwaita=bundle.resolve("usr/share/icons/Adwaita/icon-theme.cache"),hicolor=bundle.resolve("usr/share/icons/hicolor/icon-theme.cache");
  fresh(adwaita);fresh(hicolor);var adwaitaTime=Files.getLastModifiedTime(adwaita);var hicolorTime=Files.getLastModifiedTime(hicolor);
  Path other=bundle.resolve("usr/share/icons/Other/icon-theme.cache");
  require(Files.getLastModifiedTime(other).compareTo(Files.getLastModifiedTime(other.getParent()))<0,"unscoped theme cache was stamped");
  require(RemoteClientRuntime.prepare(c,root).equals(bundle),"repeat prepare changed the version");
  require(Files.getLastModifiedTime(adwaita).equals(adwaitaTime)&&Files.getLastModifiedTime(hicolor).equals(hicolorTime),"valid cache timestamp changed on reuse");
  FileTime stale=FileTime.fromMillis(1000);Files.setLastModifiedTime(adwaita,stale);
  RemoteClientRuntime.prepare(c,root);fresh(adwaita);
  require(Files.getLastModifiedTime(hicolor).equals(hicolorTime),"fresh sibling cache changed during repair");
  byte[] original=Files.readAllBytes(adwaita);Files.writeString(adwaita,"TAMPERED_CACHE");Files.setLastModifiedTime(adwaita,stale);reject(c,root);
  require(Files.getLastModifiedTime(adwaita).equals(stale)&&Files.readString(adwaita).equals("TAMPERED_CACHE"),"tampered cache was touched");
  Files.write(adwaita,original);Files.setLastModifiedTime(adwaita,stale);
  Path index=adwaita.getParent().resolve("index.theme");byte[] originalIndex=Files.readAllBytes(index);Files.writeString(index,"TAMPERED_INDEX");reject(c,root);
  require(Files.getLastModifiedTime(adwaita).equals(stale),"cache was stamped before the complete inventory verified");Files.write(index,originalIndex);
  Path user=files.resolve("USER_HOME");Files.writeString(user,"PRESERVE_PRIVATE_USER_DATA");Files.setLastModifiedTime(user,stale);
  Files.delete(adwaita);Files.createSymbolicLink(adwaita,user);reject(c,root);
  require(Files.isSymbolicLink(adwaita)&&Files.getLastModifiedTime(user).equals(stale)&&Files.readString(user).equals("PRESERVE_PRIVATE_USER_DATA"),"cache symlink target was touched");
  System.out.println("verified icon cache freshness and rejection preservation passed");
 }
}'''}
        with tempfile.TemporaryDirectory(prefix='loopy-remote-cache-java-') as temporary:
            base = Path(temporary); assets = base / 'assets'; assets.mkdir()
            members = {}
            for theme in ('Adwaita', 'hicolor', 'Other'):
                prefix = 'usr/share/icons/' + theme + '/'
                members[prefix + 'icon-theme.cache'] = ('VERIFIED_' + theme + '_CACHE').encode()
                # Later directory entries make the earlier cache stale after real extraction.
                members[prefix + 'padding/data.bin'] = b'x' * 1024**2
                members[prefix + 'index.theme'] = b'[Icon Theme]\nName=Fixture\n'
            archive = io.BytesIO()
            with tarfile.open(fileobj=archive, mode='w', format=tarfile.USTAR_FORMAT) as tar:
                for name, data in members.items():
                    entry = tarfile.TarInfo(name); entry.size = len(data); entry.mode = 0o644
                    tar.addfile(entry, io.BytesIO(data))
            compressed = gzip.compress(archive.getvalue(), mtime=0)
            assets.joinpath('omarchy-remote-client.tar.gz').write_bytes(compressed)
            header = ['schema\t1', 'archive_sha256\t' + hashlib.sha256(compressed).hexdigest(),
                      'archive_bytes\t' + str(len(compressed)), 'materialized_bytes\t' + str(sum(map(len, members.values()))),
                      'entries\t' + str(len(members)),
                      'base_archive_sha256\t7dcc1b5382007da2ef2a52d503ee646bdf863f00b45ad65098f8435d9689fd86']
            entries = ['f\t' + name + '\t420\t' + hashlib.sha256(data).hexdigest() for name, data in members.items()]
            assets.joinpath('omarchy-remote-client.inventory').write_text('\n'.join(header + entries) + '\n')
            self.assertIn('cache freshness and rejection preservation passed', self.run_java_case(base, fixtures, assets))

    def test_publication_reuses_exact_assets_and_preserves_corrupt_versions_and_home(self):
        production = ROOT / 'android/src/dev/loopy/desktop/RemoteClientRuntime.java'
        self.assertTrue(production.is_file(), 'versioned remote client publication is missing')
        fixtures = {**ANDROID_STUBS,
            'dev/loopy/desktop/RemoteCase.java': '''package dev.loopy.desktop;
import java.nio.file.*;import android.content.Context;
public class RemoteCase {
 static void require(boolean b,String why){if(!b)throw new AssertionError(why);}
 static void reject(Context c,Path root)throws Exception {
  try{RemoteClientRuntime.prepare(c,root);throw new AssertionError("invalid remote data accepted");}catch(java.io.IOException expected){}
 }
 public static void main(String[] a)throws Exception {
  Path base=Path.of(a[0]),files=Files.createDirectory(base.resolve("files")),root=Files.createDirectory(base.resolve("image"));
  Files.writeString(root.resolve(".loopy-ready"),"7dcc1b5382007da2ef2a52d503ee646bdf863f00b45ad65098f8435d9689fd86");
  Files.writeString(files.resolve("USER_HOME"),"PRESERVE_PRIVATE_USER_DATA");
  Context c=new Context(files.toFile(),Path.of(a[1]).toFile());Path bundle=RemoteClientRuntime.prepare(c,root);
  Path binary=bundle.resolve("usr/bin/remmina");require(Files.isExecutable(binary),"native client is not executable");
  require(Files.isRegularFile(bundle.resolve("loopy-remmina/plugins/remmina-plugin-rdp.so")),"RDP plugin missing");
  require(Files.isRegularFile(bundle.resolve("loopy-remmina/plugins/remmina-plugin-vnc.so")),"VNC plugin missing");
  require(!Files.exists(bundle.resolve("loopy-remmina/plugins/remmina-plugin-secret.so")),"credential plugin entered the scoped path");
  java.util.Map<Path,java.nio.file.attribute.FileTime> cacheTimes=new java.util.HashMap<>();
  for(String theme:new String[]{"Adwaita","hicolor"}){
   Path cache=bundle.resolve("usr/share/icons/"+theme+"/icon-theme.cache");
   if(Files.exists(cache)){
    var time=Files.getLastModifiedTime(cache);
    require(time.compareTo(Files.getLastModifiedTime(cache.getParent()))>=0,"shipped icon cache is stale after extraction");cacheTimes.put(cache,time);
   }
  }
  var before=Files.getLastModifiedTime(binary);require(RemoteClientRuntime.prepare(c,root).equals(bundle),"version changed");
  require(Files.getLastModifiedTime(binary).equals(before),"valid client replaced");
  for(var cache:cacheTimes.entrySet())require(Files.getLastModifiedTime(cache.getKey()).equals(cache.getValue()),"shipped cache timestamp changed on reuse");
  byte[] original=Files.readAllBytes(binary);Files.writeString(binary,"USER_MODIFIED_CLIENT");reject(c,root);
  require(Files.readString(binary).equals("USER_MODIFIED_CLIENT"),"existing modified data overwritten");Files.write(binary,original);
  Path user=files.resolve("USER_HOME");Files.delete(binary);Files.createSymbolicLink(binary,user);reject(c,root);
  require(Files.readString(user).equals("PRESERVE_PRIVATE_USER_DATA"),"user data followed or changed");Files.delete(binary);Files.write(binary,original);binary.toFile().setExecutable(true,true);
  Files.writeString(bundle.resolve("extra-user-file"),"EXTRA");reject(c,root);require(Files.readString(bundle.resolve("extra-user-file")).equals("EXTRA"),"unexpected file removed");
  Path badAssets=Files.createDirectory(base.resolve("bad-assets")),badFiles=Files.createDirectory(base.resolve("bad-files"));
  Files.copy(Path.of(a[1]).resolve("omarchy-remote-client.inventory"),badAssets.resolve("omarchy-remote-client.inventory"));
  byte[] archive=Files.readAllBytes(Path.of(a[1]).resolve("omarchy-remote-client.tar.gz"));
  Files.write(badAssets.resolve("omarchy-remote-client.tar.gz"),java.util.Arrays.copyOf(archive,archive.length/2));
  reject(new Context(badFiles.toFile(),badAssets.toFile()),root);
  try(var paths=Files.list(badFiles)){require(paths.count()==0,"truncated payload published or staging leaked");}
  Files.writeString(root.resolve(".loopy-ready"),"different");reject(c,root);
  try(var paths=Files.list(files)){require(paths.noneMatch(p->p.getFileName().toString().startsWith(".remote-staging-")),"staging leaked");}
  require(Files.readString(user).equals("PRESERVE_PRIVATE_USER_DATA"),"user home changed");
  System.out.println("remote client publication and preservation passed");
 }
}''',
        }
        with tempfile.TemporaryDirectory(prefix='loopy-remote-java-') as temporary:
            output = self.run_java_case(Path(temporary), fixtures, ROOT / 'android/assets')
            self.assertIn('publication and preservation passed', output)


if __name__ == '__main__':
    unittest.main()
