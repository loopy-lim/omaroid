"""Run real cache publication and existing HOME preservation without Android doubles."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
import sys

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))


@unittest.skipUnless((JDK / 'bin/javac').is_file(), 'host JDK required')
class HomeCompletionCacheTests(unittest.TestCase):
    def test_fresh_cache_is_published_without_overwriting_existing_files_or_following_links(self):
        case = '''package dev.loopy.desktop;
import java.nio.file.*;
public class CacheCase {
 static void expect(boolean value, String message) { if (!value) throw new AssertionError(message); }
 static Path home(Path base,String name) throws Exception { return Files.createDirectory(base.resolve(name)); }
 public static void main(String[] args) throws Exception {
  Path base=Path.of(args[0]), profile=Files.createDirectories(base.resolve("profile/usr/share/loopy/shell/arch"));
  String name="zcompdump-5.9.2", source="PUBLIC_COMPLETION_MAP\\n", bytecode="PUBLIC_WORDCODE\\n";
  Files.writeString(profile.resolve(name),source); Files.writeString(profile.resolve(name+".zwc"),bytecode);
  Path payload=base.resolve("profile"), first=home(base,"first");
  Files.writeString(first.resolve("keep"),"KEEP_USER_PROFILE");
  expect(HomeCompletionCache.seed(first,payload),"new HOME did not receive prepared completion cache");
  Path target=first.resolve(".cache/zsh/"+name);
  expect(Files.readString(target).equals(source),"source cache bytes differ");
  expect(Files.readString(target.resolveSibling(name+".zwc")).equals(bytecode),"bytecode bytes differ");
  expect(Files.getLastModifiedTime(target.resolveSibling(name+".zwc")).compareTo(Files.getLastModifiedTime(target))>0,
      "bytecode must be newer than its source");
  expect(Files.readString(first.resolve("keep")).equals("KEEP_USER_PROFILE"),"existing HOME changed");
  Files.writeString(target,"CUSTOM_CACHE");
  expect(!HomeCompletionCache.seed(first,payload),"existing cache was replaced");
  expect(Files.readString(target).equals("CUSTOM_CACHE"),"custom source overwritten");
  Path collision=target.resolveSibling(".loopy-cache-collision.tmp"); Files.writeString(collision,"OWNED_NEW_DATA");
  expect(!CacheFilePublisher.publish(collision,target),"native move overwrote an existing cache");
  expect(Files.readString(target).equals("CUSTOM_CACHE") && Files.readString(collision).equals("OWNED_NEW_DATA"),
      "kernel no-replace collision changed files"); Files.delete(collision);
  Path outside=home(base,"outside"), linked=home(base,"linked");
  Files.createSymbolicLink(linked.resolve(".cache"),outside);
  expect(!HomeCompletionCache.seed(linked,payload),"cache directory link was followed");
  expect(Files.list(outside).count()==0,"link destination changed");
  Path broken=home(base,"broken"), brokenDir=Files.createDirectories(broken.resolve(".cache/zsh"));
  Files.createSymbolicLink(brokenDir.resolve(name),base.resolve("missing-user-cache"));
  expect(!HomeCompletionCache.seed(broken,payload),"broken user cache link replaced");
  expect(Files.isSymbolicLink(brokenDir.resolve(name)),"user link removed");
  Path linkCollision=brokenDir.resolve(".loopy-cache-collision.tmp"); Files.writeString(linkCollision,"OWNED_NEW_DATA");
  expect(!CacheFilePublisher.publish(linkCollision,brokenDir.resolve(name)),"native move replaced broken user link");
  expect(Files.isSymbolicLink(brokenDir.resolve(name)),"native move removed user link"); Files.delete(linkCollision);
  Path existingBytecode=home(base,"bytecode"), bc=Files.createDirectories(existingBytecode.resolve(".cache/zsh"));
  Files.writeString(bc.resolve(name+".zwc"),"CUSTOM_BYTECODE");
  expect(!HomeCompletionCache.seed(existingBytecode,payload),"partial custom cache pair replaced");
  expect(!Files.exists(bc.resolve(name)),"custom pair was changed");
  Path alpine=Files.createDirectories(payload.resolve("usr/share/loopy/shell/alpine"));
  Files.writeString(alpine.resolve("zcompdump-5.9"),"ALPINE_COMPLETION");
  Files.writeString(alpine.resolve("zcompdump-5.9.zwc"),"ALPINE_WORDCODE");
  Path alpineHome=home(base,"alpine-home");
  expect(HomeCompletionCache.seed(alpineHome,payload,"alpine","5.9"),"Alpine native cache was not seeded");
  expect(Files.readString(alpineHome.resolve(".cache/zsh/zcompdump-5.9")).equals("ALPINE_COMPLETION"),"Alpine cache differs");
  expect(!Files.exists(alpineHome.resolve(".cache/zsh/zcompdump-5.9.2")),"Arch bytecode leaked into Alpine");
  try { HomeCompletionCache.seed(home(base,"invalid-family"),payload,"../arch","5.9");
    throw new AssertionError("unknown cache family accepted"); } catch(IllegalArgumentException expected) { }
  Path oversized=home(base,"oversized"); Files.write(profile.resolve(name),new byte[1048577]);
  try { HomeCompletionCache.seed(oversized,payload); throw new AssertionError("oversized trusted cache accepted"); }
  catch(java.io.IOException expected) { }
  expect(!Files.exists(oversized.resolve(".cache")),"invalid payload created HOME cache");
  expect(Files.list(first.resolve(".cache/zsh")).noneMatch(p->p.getFileName().toString().startsWith(".loopy-cache-")),
      "owned publication staging leaked");
  System.out.println("cache: fresh pair, user data, links, partial cache, budget, staging passed");
 }
}'''
        with tempfile.TemporaryDirectory(prefix='loopy-completion-cache-') as directory:
            base = Path(directory); source = base / 'CacheCase.java'; source.write_text(case)
            classes = base / 'classes'; classes.mkdir()
            compiled = subprocess.run([str(JDK / 'bin/javac'), '-d', str(classes), str(source),
                str(ROOT / 'android/src/dev/loopy/desktop/HomeCompletionCache.java'),
                str(ROOT / 'android/src/dev/loopy/desktop/CacheFilePublisher.java')],
                capture_output=True, text=True, timeout=30)
            self.assertEqual(compiled.returncode, 0, compiled.stdout + compiled.stderr)
            platform = 'darwin' if sys.platform == 'darwin' else 'linux'
            library = base / ('libloopy_files.dylib' if sys.platform == 'darwin' else 'libloopy_files.so')
            native = subprocess.run(['clang', '-shared', '-fPIC', '-Wall', '-Werror',
                '-I' + str(JDK / 'include'), '-I' + str(JDK / 'include' / platform),
                str(ROOT / 'native/files/cache_move_jni.c'), '-o', str(library)],
                capture_output=True, text=True, timeout=30)
            self.assertEqual(native.returncode, 0, native.stdout + native.stderr)
            work = base / 'work'; work.mkdir()
            run = subprocess.run([str(JDK / 'bin/java'), '-Djava.library.path=' + str(base), '-cp', str(classes), 'dev.loopy.desktop.CacheCase', str(work)],
                                 capture_output=True, text=True, timeout=15)
            self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
