"""Real filesystem migration must preserve the previous and existing Omarchy homes."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))


@unittest.skipUnless((JDK / 'bin/javac').is_file(), 'host JDK required')
class OmarchyHomeTests(unittest.TestCase):
    def test_first_profile_seeds_original_config_but_never_replaces_existing_homes(self):
        case = r'''package dev.loopy.desktop;
import java.nio.file.*;
import java.lang.reflect.*;
public class HomeCase {
 static void expect(boolean value, String reason) { if(!value) throw new AssertionError(reason); }
 static Path initialize(Path files,Path root) throws Exception {
  try { return (Path) Class.forName("dev.loopy.desktop.OmarchyHome")
   .getDeclaredMethod("initialize",Path.class,Path.class).invoke(null,files,root); }
  catch(ClassNotFoundException missing) { throw new AssertionError("No separate persistent original Omarchy HOME",missing); }
  catch(InvocationTargetException error) { throw (Exception)error.getCause(); }
 }
 static void put(Path path,String text) throws Exception { Files.createDirectories(path.getParent()); Files.writeString(path,text); }
 public static void main(String[] args) throws Exception {
  Path base=Path.of(args[0]), root=Files.createDirectory(base.resolve("arch")), files=Files.createDirectory(base.resolve("files"));
  put(root.resolve("etc/skel/.config/nvim/init.lua"),"ORIGINAL_NVIM\n");
  put(root.resolve("usr/share/omarchy/config/hypr/hyprland.lua"),"ORIGINAL_HYPRLAND\n");
  put(root.resolve("usr/share/omarchy/config/omarchy/shell.json"),"{\"original\":true}\n");
  put(root.resolve("usr/share/omarchy/logo.txt"),"ORIGINAL_SCREENSAVER\n");
  put(root.resolve("usr/share/omarchy/icon.txt"),"ORIGINAL_ABOUT\n");
  put(files.resolve("linux-home/.zshrc"),"MY_PORTABLE_ZSH\n");
  put(files.resolve("linux-home/.tmux.conf"),"MY_TMUX_KEYS\n");
  put(files.resolve("linux-home/keep"),"EXISTING_DOCUMENT\n");
  Path home=initialize(files,root);
  expect(Files.isRegularFile(home.resolve(".config/omarchy/branding/screensaver.txt")),"screensaver starts without its required input file");
  expect(Files.readString(home.resolve(".config/omarchy/branding/screensaver.txt")).equals("ORIGINAL_SCREENSAVER\n"),"screensaver did not receive original art");
  expect(Files.readString(home.resolve(".config/omarchy/branding/about.txt")).equals("ORIGINAL_ABOUT\n"),"About did not receive original art");
  expect(home.equals(files.resolve("omarchy-home")),"Omarchy did not get a separate stable HOME");
  expect(Files.readString(home.resolve(".config/hypr/hyprland.lua")).equals("ORIGINAL_HYPRLAND\n"),"original Hyprland missing");
  expect(Files.readString(home.resolve(".config/nvim/init.lua")).equals("ORIGINAL_NVIM\n"),"package Neovim template missing");
  expect(Files.readString(home.resolve(".zshrc")).equals("MY_PORTABLE_ZSH\n"),"existing portable shell not carried over");
  expect(Files.readString(home.resolve(".tmux.conf")).equals("MY_TMUX_KEYS\n"),"tmux settings not carried over");
  expect(Files.readString(files.resolve("linux-home/keep")).equals("EXISTING_DOCUMENT\n"),"previous HOME changed");
  put(home.resolve(".config/hypr/hyprland.lua"),"MY_OMARCHY_OVERRIDE\n");
  put(home.resolve(".zshrc"),"MY_NEW_ZSH\n");
  put(home.resolve(".config/omarchy/branding/screensaver.txt"),"MY_CUSTOM_ART\n");
  put(root.resolve("usr/share/omarchy/config/hypr/hyprland.lua"),"NEW_PACKAGE_DEFAULT\n");
  expect(initialize(files,root).equals(home),"profile path changed on restart");
  expect(Files.readString(home.resolve(".config/hypr/hyprland.lua")).equals("MY_OMARCHY_OVERRIDE\n"),"existing Omarchy config overwritten");
  expect(Files.readString(home.resolve(".zshrc")).equals("MY_NEW_ZSH\n"),"new user shell overwritten");
  expect(Files.readString(home.resolve(".config/omarchy/branding/screensaver.txt")).equals("MY_CUSTOM_ART\n"),"custom screensaver art overwritten");
  Path upgrade=Files.createDirectory(base.resolve("upgrade-files"));
  put(upgrade.resolve("omarchy-home/.config/omarchy/branding/about.txt"),"MY_ABOUT\n");
  Path upgraded=initialize(upgrade,root);
  expect(Files.readString(upgraded.resolve(".config/omarchy/branding/screensaver.txt")).equals("ORIGINAL_SCREENSAVER\n"),"existing HOME still lacks screensaver input");
  expect(Files.readString(upgraded.resolve(".config/omarchy/branding/about.txt")).equals("MY_ABOUT\n"),"existing About art overwritten");
  Files.delete(upgraded.resolve(".config/omarchy/branding/screensaver.txt"));
  Files.createSymbolicLink(upgraded.resolve(".config/omarchy/branding/screensaver.txt"),Path.of("custom-missing.txt"));
  initialize(upgrade,root);
  expect(Files.isSymbolicLink(upgraded.resolve(".config/omarchy/branding/screensaver.txt")),"user art symlink overwritten");
  Path redirected=Files.createDirectory(base.resolve("redirected-files"));
  Path redirectedHome=Files.createDirectory(redirected.resolve("omarchy-home"));
  Path outside=Files.createDirectory(base.resolve("outside-config"));
  Files.createSymbolicLink(redirectedHome.resolve(".config"),outside);
  initialize(redirected,root);
  expect(!Files.exists(outside.resolve("omarchy")),"branding writes escaped through user config symlink");
  Path staged=Files.createDirectory(files.resolve(".omarchy-home-init-00000000-0000-0000-0000-000000000001"));
  put(staged.resolve("public"),"UNPUBLISHED\n");
  Class<?> publisher=Class.forName("dev.loopy.desktop.HomeFilePublisher");
  Method art=publisher.getDeclaredMethod("publishArtwork",Path.class,Path.class);
  Path artDir=Files.createDirectory(base.resolve("art-collision"));
  Path artStage=artDir.resolve(".loopy-art-00000000-0000-0000-0000-000000000001.tmp");
  put(artStage,"COMPLETE_ART\n");
  Path artTarget=artDir.resolve("screensaver.txt");put(artTarget,"USER_WON_RACE\n");
  expect(!(Boolean)art.invoke(null,artStage,artTarget),"art publication overwrote a concurrent user file");
  expect(Files.readString(artTarget).equals("USER_WON_RACE\n"),"concurrent art lost");
  Files.delete(artTarget);
  expect((Boolean)art.invoke(null,artStage,artTarget),"art publication failed");
  expect(Files.readString(artTarget).equals("COMPLETE_ART\n"),"incomplete art published");
  expect(!Files.exists(artStage),"published art staging remains");
  put(artStage,"STAGED\n");
  try { art.invoke(null,artStage,artDir.resolve("user.txt")); throw new AssertionError("art publisher accepted arbitrary user path"); }
  catch(InvocationTargetException expected) { expect(expected.getCause() instanceof java.io.IOException,"wrong publication failure"); }
  expect(Files.exists(artStage) && !Files.exists(artDir.resolve("user.txt")),"rejected publication modified user path");
  boolean replaced=(Boolean)publisher.getDeclaredMethod("publish",Path.class,Path.class).invoke(null,staged,home);
  expect(!replaced,"kernel move replaced an existing profile");
  expect(Files.readString(staged.resolve("public")).equals("UNPUBLISHED\n"),"collision staging lost");
  expect(Files.readString(home.resolve(".zshrc")).equals("MY_NEW_ZSH\n"),"collision modified user data");
  Path linkedFiles=Files.createDirectory(base.resolve("linked-files"));
  Files.createSymbolicLink(linkedFiles.resolve("omarchy-home"),base.resolve("absent-private-home"));
  try { initialize(linkedFiles,root); throw new AssertionError("linked HOME accepted"); }
  catch(java.io.IOException expected) { }
  expect(Files.isSymbolicLink(linkedFiles.resolve("omarchy-home")),"existing user link removed");
  Path blank=Files.createDirectory(base.resolve("fresh-files"));
  Path fresh=initialize(blank,root);
  expect(Files.readString(fresh.resolve(".zshrc")).equals("source /usr/share/loopy/shell/zshrc\n"),"new user has no portable shell");
  expect(Files.readString(fresh.resolve(".tmux.conf")).equals("source-file /usr/share/loopy/shell/tmux.conf\n"),"new user has no tmux profile");
  System.out.println("Omarchy HOME: original configs, shell/tmux migration, restarts, no-replace collision and links passed");
 }
}'''
        with tempfile.TemporaryDirectory(prefix='loopy-omarchy-home-') as directory:
            base = Path(directory); source = base / 'HomeCase.java'; source.write_text(case)
            java = [source]
            for name in ('OmarchyHome.java', 'TextFiles.java', 'HomeFilePublisher.java'):
                path = ROOT / 'android/src/dev/loopy/desktop' / name
                if path.exists(): java.append(path)
            classes = base / 'classes'; classes.mkdir()
            compiled = subprocess.run([str(JDK / 'bin/javac'), '-d', str(classes), *map(str, java)],
                                      capture_output=True, text=True, timeout=30)
            self.assertEqual(compiled.returncode, 0, compiled.stdout + compiled.stderr)
            library = base / ('libloopy_files.dylib' if sys.platform == 'darwin' else 'libloopy_files.so')
            platform = 'darwin' if sys.platform == 'darwin' else 'linux'
            native = subprocess.run(['clang', '-shared', '-fPIC', '-Wall', '-Werror',
                '-I' + str(JDK / 'include'), '-I' + str(JDK / 'include' / platform),
                str(ROOT / 'native/files/cache_move_jni.c'), '-o', str(library)],
                capture_output=True, text=True, timeout=30)
            self.assertEqual(native.returncode, 0, native.stdout + native.stderr)
            work = base / 'work'; work.mkdir()
            result = subprocess.run([str(JDK / 'bin/java'), '-Djava.library.path=' + str(base), '-cp', str(classes),
                                     'dev.loopy.desktop.HomeCase', str(work)], capture_output=True, text=True, timeout=30)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
