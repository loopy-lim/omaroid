"""Run the real RuntimeSession through an owned process that records its bind arguments."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))


@unittest.skipUnless((JDK / 'bin/javac').is_file(), 'host JDK required')
class OmarchySessionTests(unittest.TestCase):
    def test_named_desktop_session_binds_separate_home_and_keeps_previous_home_accessible(self):
        boundaries = {
            'android/content/Context.java': '''package android.content;
public class Context {
 private final java.io.File files; public Context(java.io.File f){files=f;}
 public Context getApplicationContext(){return this;} public java.io.File getFilesDir(){return files;}
 public android.content.pm.ApplicationInfo getApplicationInfo(){
  android.content.pm.ApplicationInfo a=new android.content.pm.ApplicationInfo();
  a.nativeLibraryDir=files.toPath().resolve("native").toString(); return a;}
 public android.content.res.AssetManager getAssets(){return new android.content.res.AssetManager();}
}''',
            'android/content/res/AssetManager.java': '''package android.content.res; public class AssetManager {
 public java.io.InputStream open(String name)throws java.io.IOException{return java.nio.file.Files.newInputStream(java.nio.file.Path.of(System.getProperty("owned.assets")).resolve(name));}}
''',
            'android/os/Build.java': 'package android.os; public class Build {public static String FINGERPRINT="host-fixture";}',
            'android/os/Process.java': 'package android.os; public class Process {public static int myPid(){return 2345;}}',
            'android/content/pm/ApplicationInfo.java': 'package android.content.pm; public class ApplicationInfo {public String nativeLibraryDir;}',
            'dev/loopy/desktop/RuntimeBoundaries.java': '''package dev.loopy.desktop;
import android.content.Context; import java.nio.file.*;
class OmarchyRuntimeCatalog {final Object spec=new Object();}
class ArchRootfsInstaller {static Path installedVersion(Path files,Object spec){return files.resolve("arch");}}
class RootfsInstaller {static Path install(Context c){return c.getFilesDir().toPath().resolve("alpine");}}
class HomeDirectory {static Path directory(Context c,Path root){return c.getFilesDir().toPath().resolve("linux-home");}}
class SharedFilesProvider {static java.io.File directory(Context c){return c.getFilesDir().toPath().resolve("shared").toFile();}}
class RuntimeKernelInfo {static Path prepare(Context c){return c.getFilesDir().toPath().resolve("kernel-version");}}
class RuntimeDns {static Path prepare(Context c,Path root){return null;}}
class RuntimeTrust {static final String GUEST="etc/ca-certificates/extracted/tls-ca-bundle.pem";static Path prepare(Context c,Path root){return c.getFilesDir().toPath().resolve("owned-ca-bundle.pem");}}
class RuntimeIdentity {static class Tables {Path passwd,group;}
 static Tables prepare(Context c,Path root){Tables t=new Tables();t.passwd=root.resolve("etc/passwd");t.group=root.resolve("etc/group");return t;}}
class RuntimeProfile {static final String SHELL="usr/share/loopy/shell",PLUGINS="usr/share/zsh/plugins";
 static Path prepare(Context c){return c.getFilesDir().toPath().resolve("public-profile");}
 static Path prepareAlpine(Context c){return c.getFilesDir().toPath().resolve("public-alpine-profile");}}
class NativeShellProfile {static final String GUEST="/usr/share/loopy/native-shell";
 static Path prepare(Context c,Path profile){return c.getFilesDir().toPath().resolve("native-shell");}}
class NativeGraphicsServer {String guestSocket(){return "";} String compositorSocket(){return "";}}
class RemoteClientRuntime {static Path prepare(Context c,Path p){return c.getFilesDir().toPath().resolve("owned-remote");}}
class DesktopAudioPlayer implements AutoCloseable {static int starts,closes;static DesktopAudioPlayer start(Context c,Path p,String token) throws Exception {starts++;return new DesktopAudioPlayer();}public void close(){closes++;}}
class DesktopSessionService {
 static final DesktopSessionService INSTANCE=new DesktopSessionService();
 static int bound,released; static String active="";
 static DesktopSessionService current(){return INSTANCE;}
 void bindMicrophone(String token,Path audio){
  if(!active.isEmpty()||!audio.getFileName().toString().equals("audio"))throw new AssertionError("wrong microphone endpoint");
  bound++;active=token;
 }
 void unbindMicrophone(String token){if(token.equals(active)){active="";released++;}}
}
class HomeCompletionCache {static boolean seed(Path home,Path payload){return false;}
 static boolean seed(Path home,Path payload,String family,String version){return false;}}
''',
            'dev/loopy/desktop/SessionCase.java': r'''package dev.loopy.desktop;
import android.content.Context; import java.nio.file.*; import java.util.List;
public class SessionCase {
 static void require(boolean b,String s){if(!b)throw new AssertionError(s);}
 static RuntimeSession selected(Context c,OmarchyRuntimeCatalog catalog) throws Exception {
  try {return (RuntimeSession)RuntimeSession.class.getDeclaredMethod("omarchy",Context.class,OmarchyRuntimeCatalog.class).invoke(null,c,catalog);}
  catch(NoSuchMethodException missing){return new RuntimeSession(c,catalog);}
 }
 static void put(Path path,String text) throws Exception {Files.createDirectories(path.getParent());Files.writeString(path,text);}
 static java.util.Map<String,String> imageIdentity(Path root) throws Exception {
  var identity=new java.util.TreeMap<String,String>();
  try(var entries=Files.walk(root)) {
   for(Path path:entries.filter(p->Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)).toList()) {
    var digest=java.security.MessageDigest.getInstance("SHA-256");
    try(var input=Files.newInputStream(path)) {byte[] buffer=new byte[65536];int n;while((n=input.read(buffer))!=-1)digest.update(buffer,0,n);}
    identity.put(root.relativize(path).toString(),java.util.HexFormat.of().formatHex(digest.digest()));
   }
  }
  return identity;
 }
 static String run(RuntimeSession s) throws Exception {
  try(s){RuntimeResult r=s.run(List.of("/usr/bin/true"),10000);require(r.exitCode==0&&!r.timedOut,"owned argument recorder failed");return r.stdout;}
 }
 public static void main(String[] args) throws Exception {
  Path files=Path.of(args[0]); Context c=new Context(files.toFile()); OmarchyRuntimeCatalog catalog=new OmarchyRuntimeCatalog();
  put(files.resolve("arch/etc/skel/.config/nvim/init.lua"),"ORIGINAL_EDITOR\n");
  put(files.resolve("arch/usr/share/omarchy/config/hypr/hyprland.lua"),"ORIGINAL_HYPRLAND\n");
  put(files.resolve("arch/usr/share/omarchy/logo.txt"),"ORIGINAL_SCREENSAVER\n");
  put(files.resolve("arch/usr/share/omarchy/icon.txt"),"ORIGINAL_ABOUT\n");
  Path supervisor=files.resolve("arch/usr/share/omarchy/bin/omarchy-launch-shell");Files.createDirectories(supervisor.getParent());
  Files.copy(Path.of(System.getProperty("owned.supervisor")),supervisor);
  for(String line:Files.readAllLines(Path.of(System.getProperty("owned.assets")).resolve("omarchy-bridge/app-launch-sources.sha256"))) {
   String relative=line.split("  ",2)[1];Path destination=files.resolve("arch/usr/share/omarchy").resolve(relative);
   Files.createDirectories(destination.getParent());
   Files.copy(Path.of(System.getProperty("owned.supervisor")).getParent().getParent().resolve(relative),destination);
  }
  Files.copy(Path.of(System.getProperty("owned.supervisor")).getParent().getParent().resolve("shell/shell.qml"),
   files.resolve("arch/usr/share/omarchy/shell/shell.qml"));
  Path menu=files.resolve("arch/usr/share/omarchy/shell/plugins/menu/Menu.qml");Files.createDirectories(menu.getParent());
  Files.copy(Path.of(System.getProperty("owned.supervisor")).getParent().getParent().resolve("shell/plugins/menu/Menu.qml"),menu);
  Path network=files.resolve("arch/usr/share/omarchy/shell/plugins/panels/network/Panel.qml");Files.createDirectories(network.getParent());
  Files.copy(Path.of(System.getProperty("owned.supervisor")).getParent().getParent().resolve("shell/plugins/panels/network/Panel.qml"),network);
  for(String name:new String[]{"welcome","wifi"}) {
   String relative="install/user/first-run/"+name+".sh";
   Path notice=files.resolve("arch/usr/share/omarchy/"+relative);Files.createDirectories(notice.getParent());
   Files.copy(Path.of(System.getProperty("owned.supervisor")).getParent().getParent().resolve(relative),notice);
  }

  Path originalHypr=files.resolve("arch/usr/bin/Hyprland");Files.createDirectories(originalHypr.getParent());
  Files.copy(Path.of(System.getProperty("owned.hyprland")),originalHypr);originalHypr.toFile().setExecutable(true);
  Path originalToolkit=files.resolve("arch/usr/lib/libhyprtoolkit.so.0.6.0");Files.createDirectories(originalToolkit.getParent());
  Files.copy(Path.of(System.getProperty("owned.toolkit")),originalToolkit);originalToolkit.toFile().setExecutable(true);
  Path originalAquamarine=files.resolve("arch/usr/lib/libaquamarine.so.0.15.1");
  Files.copy(Path.of(System.getProperty("owned.aquamarine")),originalAquamarine);originalAquamarine.toFile().setExecutable(true);
  Path originalWatchdog=files.resolve("arch/usr/bin/start-hyprland");
  Files.copy(Path.of(System.getProperty("owned.watchdog")),originalWatchdog);originalWatchdog.toFile().setExecutable(true);
  var originalImage=imageIdentity(files.resolve("arch"));
  put(files.resolve("linux-home/.zshrc"),"EXISTING_SHELL\n"); put(files.resolve("linux-home/keep"),"PREVIOUS_DOCUMENT\n");
  Path nativeDir=Files.createDirectory(files.resolve("native"));
  for(String name:List.of("libloopy_runtime.so","libproot.so","libproot_loader.so")){
   put(nativeDir.resolve(name),"#!/bin/sh\nprintf 'called\\n' >> \"$0.calls\"\nprintf 'proot-no-seccomp=%s\\n' \"${PROOT_NO_SECCOMP-unset}\"\nprintf '%s\\n' \"$@\"\n");nativeDir.resolve(name).toFile().setExecutable(true);}
  String old=run(new RuntimeSession(c,catalog));
  require(old.contains("proot-no-seccomp=1\n"),"unknown Android build lost the compatibility path");
  android.os.Build.FINGERPRINT="Lenovo/TB522FU_PRC/TB522FU:16/BQ2A.250831.001/15.026.260825C:user/release-keys";
  require(run(new RuntimeSession(c,catalog)).contains("proot-no-seccomp=unset\n"),"verified Y900 build still disables acceleration");
  android.os.Build.FINGERPRINT="host-fixture";
  require(old.contains(":/etc/ca-certificates/extracted/tls-ca-bundle.pem\n"),"Arch runtime omitted the prepared public CA bind");
  require(old.contains("--bind="+files.resolve("linux-home")+":/root\n"),"legacy Arch command lost its existing HOME");
  require(!Files.exists(files.resolve("omarchy-home")),"legacy command unexpectedly initialized another profile");
  require(!old.contains(":/usr/bin/Hyprland\n"),"legacy Arch unexpectedly binds the Omarchy component");
  require(!old.contains(":/usr/bin/start-hyprland\n"),"legacy Arch unexpectedly binds the Omarchy watchdog");
  require(!old.contains(":/usr/lib/libhyprtoolkit.so.0.6.0\n"),"legacy Arch unexpectedly binds the toolkit");
  require(!old.contains(":/usr/lib/libaquamarine.so.0.15.1\n"),"legacy Arch unexpectedly binds Aquamarine");
  require(!old.contains(":/usr/share/omarchy/shell/services/AppLibrary.qml\n"),"legacy Arch unexpectedly changed its app launcher");
  require(!old.contains(":/usr/share/omarchy/install/user/first-run/welcome.sh\n"),"legacy Arch unexpectedly changed first-run notices");
  RuntimeSession prepared=selected(c,catalog);
  java.lang.reflect.Method prepare;
  try {prepare=RuntimeSession.class.getDeclaredMethod("prepare");}
  catch(NoSuchMethodException missing){throw new AssertionError("Runtime preparation must succeed before an existing desktop is stopped",missing);}
  int calls=Files.readAllLines(nativeDir.resolve("libloopy_runtime.so.calls")).size();
  require(prepare.invoke(prepared).equals(files.resolve("arch")),"prepared runtime did not select the pinned Arch image");
  require(prepare.invoke(prepared).equals(files.resolve("arch")),"repeat preparation changed the selected image");
  require(Files.readAllLines(nativeDir.resolve("libloopy_runtime.so.calls")).size()==calls,"preparation started a guest before switching");
  require(Files.exists(files.resolve("omarchy-home/.config/hypr/hyprland.lua")),"original HOME was not checked before guest startup");
  String chosen=run(prepared); Path home=files.resolve("omarchy-home");
  for(String name:new String[]{"welcome","wifi"})
   require(chosen.contains("/notice-"+name+".sh:/usr/share/omarchy/install/user/first-run/"+name+".sh\n"),
    "actual Omarchy session does not bind per-notice delivery: "+name);
  require(chosen.contains("/launch-shell_services_AppLibrary.qml:/usr/share/omarchy/shell/services/AppLibrary.qml\n"),
   "original Apps menu still uses the unavailable systemd scope transport");
  require(chosen.contains("/launch-bin_omarchy-launch-terminal:/usr/share/omarchy/bin/omarchy-launch-terminal\n"),
   "original terminal hotkey still uses the unavailable systemd scope transport");
  require(chosen.contains("/shell.qml:/usr/share/omarchy/shell/shell.qml\n"),"cold shell request handling is not bound in the actual desktop session");
  require(!chosen.contains(":/usr/bin/uwsm-app\n"),"original UWSM executable was replaced");
  Path component=files.toRealPath().resolve("Hyprland-f9bef874e04f4cc16b0e18d579671d002c868927886c4b528eeed1e0307a8955");
  require(chosen.contains("--bind="+files.resolve("kernel-version")+":/proc/version\n"),"Android app cannot start the original oosplash proc check");
  require(chosen.contains("--bind=/proc\n"),"real proc tree must remain available");
  require(chosen.indexOf("--bind=/proc\n") < chosen.indexOf(":/proc/version\n"),"kernel projection must override only the restricted leaf");
  require(chosen.contains("--bind="+component+":/usr/bin/Hyprland\n"),"original desktop still uses the unpatched compositor");
  require(chosen.contains("--bind="+files.toRealPath()+"/HyprlandWatchdog-"),"actual Omarchy session lacks the versioned watchdog");
  require(chosen.contains(":/usr/bin/start-hyprland\n"),"actual Omarchy session does not bind bounded GPU recovery");
  require(Files.mismatch(originalWatchdog,Path.of(System.getProperty("owned.watchdog")))==-1,"installed watchdog image was overwritten");
  require(Files.mismatch(originalHypr,Path.of(System.getProperty("owned.hyprland")))==-1,"installed image was overwritten");
  Path toolkit=files.toRealPath().resolve("Hyprtoolkit-2599af0dac9d026d327aacbc594c5ae692cab324ff7092e86480b8772aa43eb9");
  require(chosen.contains("--bind="+toolkit+":/usr/lib/libhyprtoolkit.so.0.6.0\n"),"original toolkit library is not bound");
  require(Files.mismatch(originalToolkit,Path.of(System.getProperty("owned.toolkit")))==-1,"installed toolkit image was overwritten");
  Path aquamarine=files.toRealPath().resolve("Aquamarine-47e20a15c246b73880ec637c5334316ba5b85ade668537aade4d8484aec548a4");
  require(chosen.contains("--bind="+aquamarine+":/usr/lib/libaquamarine.so.0.15.1\n"),"actual Omarchy session does not bind the refreshed Aquamarine library");
  require(Files.mismatch(originalAquamarine,Path.of(System.getProperty("owned.aquamarine")))==-1,"installed Aquamarine image was overwritten");
  require(originalImage.equals(imageIdentity(files.resolve("arch"))),"native binds modified the selected image");
  require(chosen.contains("--bind="+home+":/root\n"),"selected Omarchy desktop still binds previous Linux HOME");
  require(chosen.contains("--bind="+files.resolve("linux-home")+":/mnt/previous-home\n"),"previous work is inaccessible inside Omarchy");
  require(Files.readString(home.resolve(".config/nvim/init.lua")).equals("ORIGINAL_EDITOR\n"),"original package editor config missing");
  require(Files.readString(home.resolve(".zshrc")).equals("EXISTING_SHELL\n"),"shell configuration did not carry over");
  put(home.resolve(".zshrc"),"NEW_USER_SHELL\n");run(selected(c,catalog));
  require(originalImage.equals(imageIdentity(files.resolve("arch"))),"repeat native binds modified the selected image");
  require(Files.readString(home.resolve(".zshrc")).equals("NEW_USER_SHELL\n"),"restart replaced Omarchy user shell");
  require(Files.readString(files.resolve("linux-home/keep")).equals("PREVIOUS_DOCUMENT\n"),"previous data changed");
  require(run(new RuntimeSession(c)).contains("--bind="+files.resolve("linux-home")+":/root\n"),"default runtime changed HOME");
  RuntimeSession closed=selected(c,catalog);closed.close();
  try {prepare.invoke(closed);throw new AssertionError("closed preparation accepted");}
  catch(java.lang.reflect.InvocationTargetException rejected){require(rejected.getCause() instanceof IllegalStateException,"wrong closed-session failure");}
  Path loader=nativeDir.resolve("libproot_loader.so"), saved=nativeDir.resolve("saved-loader");Files.move(loader,saved);
  try (RuntimeSession unavailable=selected(c,catalog)) {
   try {prepare.invoke(unavailable);throw new AssertionError("missing native runtime passed preparation");}
   catch(java.lang.reflect.InvocationTargetException rejected){require(rejected.getCause() instanceof java.io.IOException,"wrong missing-native failure");}
  } finally {Files.move(saved,loader);}
  for(String name:List.of("quickshell","dbus-run-session","python","bash","pipewire","wireplumber","pipewire-pulse","pactl")) {
   Path file=files.resolve("arch/usr/bin/"+name);put(file,"OWNED_EXECUTABLE\n");file.toFile().setExecutable(true);}
  put(home.resolve(".local/state/omarchy/current/theme/hyprland.lua"),"MY_SELECTED_THEME\n");
  Class<?> launchType;
  try {launchType=Class.forName("dev.loopy.desktop.OmarchyDesktopLaunch");}
  catch(ClassNotFoundException missing){throw new AssertionError("No production original Omarchy desktop launch preparation",missing);}
  java.lang.reflect.Method launchPrepare=launchType.getDeclaredMethod("prepare",Context.class,OmarchyRuntimeCatalog.class,String.class);
  java.lang.reflect.Method launchRun=launchType.getDeclaredMethod("runPersistent");
  String token="owned-desktop-preparation";
  try(AutoCloseable launch=(AutoCloseable)launchPrepare.invoke(null,c,catalog,token)) {
   require(DesktopSessionService.bound==0,"preparation exposed a microphone endpoint before the active session");
   require(Files.readString(home.resolve(".local/state/omarchy/current/theme/hyprland.lua")).equals("MY_SELECTED_THEME\n"),"preparation changed chosen theme");
   RuntimeResult value=(RuntimeResult)launchRun.invoke(launch);
   require(value.exitCode==0,"prepared desktop launch failed");
   require(value.stdout.contains("--bind="+home+":/root\n"),"launch used the previous Linux HOME");
   require(value.stdout.contains("LOOPY_SESSION="+token+"\n"),"production action token missing");
   require(value.stdout.contains("LOOPY_ANDROID_PID=2345\n"),"current Android process identity missing from internal window environment");
   require(value.stdout.contains("SAL_USE_VCLPLUGIN=qt6\n"),"ordinary Omarchy app launch lacks the verified native LibreOffice backend");
   require(value.stdout.matches("(?s).*XDG_RUNTIME_DIR=/run/loopy/o[0-9a-f]{8}\\n.*"),"private bounded compositor runtime missing");
   require(value.stdout.contains("/usr/bin/dbus-run-session\n--\n/usr/bin/python\n-B\n/usr/share/loopy/omarchy-bridge/audio_services.py\n--\n/usr/bin/start-hyprland\n--no-nixgl\n--path\n/usr/bin/Hyprland\n--\n--config\n/usr/share/loopy/omarchy-bridge/hyprland.lua\n"),"launch bypassed original watchdog, Lua, audio or actual session bus");
   require(DesktopAudioPlayer.starts==1&&DesktopAudioPlayer.closes==1,"owned Android playback did not follow the guest lifecycle");
   require(DesktopSessionService.bound==1&&DesktopSessionService.released==1&&DesktopSessionService.active.isEmpty(),
    "microphone endpoint did not follow the selected guest lifetime");
   require(value.stdout.contains("LOOPY_AUDIO_DIR=/run/loopy/"),"Linux audio lacks the private Android output transport");
   try {launchRun.invoke(launch);throw new AssertionError("prepared session launched twice with reused input token");}
   catch(java.lang.reflect.InvocationTargetException rejected){require(rejected.getCause() instanceof IllegalStateException,"wrong launch replay failure");}
  }
  try {launchPrepare.invoke(null,c,catalog,"../old-home");throw new AssertionError("unsafe desktop token accepted");}
  catch(java.lang.reflect.InvocationTargetException rejected){require(rejected.getCause() instanceof IllegalArgumentException,"wrong token failure");}
  try {launchPrepare.invoke(null,c,catalog,token);throw new AssertionError("old private runtime reused");}
  catch(java.lang.reflect.InvocationTargetException rejected){require(rejected.getCause() instanceof java.io.IOException,"wrong collision failure");}
  Path hypr=files.resolve("arch/usr/bin/Hyprland"), oldHypr=files.resolve("arch/usr/bin/Hyprland.saved");Files.move(hypr,oldHypr);
  try {launchPrepare.invoke(null,c,catalog,"missing-compositor");throw new AssertionError("missing compositor passed launch preflight");}
  catch(java.lang.reflect.InvocationTargetException rejected){require(rejected.getCause() instanceof java.io.IOException,"wrong compositor failure");}
  finally {Files.move(oldHypr,hypr);}
  Path watchdog=files.resolve("arch/usr/bin/start-hyprland"), savedWatchdog=watchdog.resolveSibling("start-hyprland.saved");
  Files.move(watchdog,savedWatchdog);
  try {launchPrepare.invoke(null,c,catalog,"missing-watchdog");throw new AssertionError("missing watchdog passed launch preflight");}
  catch(java.lang.reflect.InvocationTargetException rejected){require(rejected.getCause() instanceof java.io.IOException,"wrong watchdog failure");}
  finally {Files.move(savedWatchdog,watchdog);}
  Path theme=home.resolve(".local/state/omarchy/current/theme"), savedTheme=theme.resolveSibling("saved-theme");Files.move(theme,savedTheme);
  Files.createDirectory(theme);put(theme.resolve("my-data"),"KEEP_PARTIAL_USER_THEME\n");
  try {launchPrepare.invoke(null,c,catalog,"incomplete-theme");throw new AssertionError("partial user theme replaced");}
  catch(java.lang.reflect.InvocationTargetException rejected){require(rejected.getCause() instanceof java.io.IOException,"wrong partial-theme failure");}
  require(Files.readString(theme.resolve("my-data")).equals("KEEP_PARTIAL_USER_THEME\n"),"partial user theme changed");
  Files.delete(theme.resolve("my-data"));Files.delete(theme);Files.move(savedTheme,theme);
  Path state=home.resolve(".local/state"), savedState=state.resolveSibling("saved-state"), keep=files.resolve("private-state");
  Files.move(state,savedState);Files.createDirectory(keep);put(keep.resolve("keep"),"KEEP_REDIRECTED_DATA\n");Files.createSymbolicLink(state,keep);
  try {launchPrepare.invoke(null,c,catalog,"redirected-state");throw new AssertionError("redirected theme state initialized");}
  catch(java.lang.reflect.InvocationTargetException rejected){require(rejected.getCause() instanceof java.io.IOException,"wrong state-link failure");}
  require(Files.isSymbolicLink(state)&&Files.readString(keep.resolve("keep")).equals("KEEP_REDIRECTED_DATA\n"),"redirected state data changed");
  Files.delete(state);Files.move(savedState,state);
  require(Files.readString(files.resolve("linux-home/keep")).equals("PREVIOUS_DOCUMENT\n"),"launch preparation modified old work");
  System.out.println("selected runtime: separate original HOME, accessible previous work and restart preservation passed");
 }
}''',
        }
        with tempfile.TemporaryDirectory(prefix='loopy-omarchy-session-') as directory:
            base = Path(directory); sources = []
            for name, body in boundaries.items():
                path = base / name; path.parent.mkdir(parents=True, exist_ok=True); path.write_text(body); sources.append(path)
            sources += [ROOT / 'android/src/dev/loopy/desktop' / name for name in (
                'RuntimeSession.java', 'RuntimeAcceleration.java', 'RuntimeBackend.java', 'RuntimeResult.java', 'ProcessOutput.java',
                'OmarchyHome.java', 'OmarchyGraphics.java', 'DesktopAudioFiles.java', 'TextFiles.java', 'HomeFilePublisher.java', 'OmarchySessionBridge.java', 'OmarchyAppLaunchFiles.java')]
            launch = ROOT / 'android/src/dev/loopy/desktop/OmarchyDesktopLaunch.java'
            if launch.exists():
                sources.append(launch)
            native_update = ROOT / 'android/src/dev/loopy/desktop/OmarchyNativeUpdate.java'
            if native_update.exists(): sources.append(native_update)
            startup = ROOT / 'android/src/dev/loopy/desktop/OmarchyShellStartup.java'
            if startup.exists(): sources.append(startup)
            notices = ROOT / 'android/src/dev/loopy/desktop/OmarchyFirstRun.java'
            if notices.exists(): sources.append(notices)
            classes = base / 'classes'; classes.mkdir()
            compiled = subprocess.run([str(JDK / 'bin/javac'), '-d', str(classes), *map(str, sources)],
                                      capture_output=True, text=True, timeout=30)
            self.assertEqual(compiled.returncode, 0, compiled.stdout + compiled.stderr)
            platform = 'darwin' if sys.platform == 'darwin' else 'linux'
            library = base / ('libloopy_files.dylib' if sys.platform == 'darwin' else 'libloopy_files.so')
            native = subprocess.run(['clang', '-shared', '-fPIC', '-Wall', '-Werror',
                '-I' + str(JDK / 'include'), '-I' + str(JDK / 'include' / platform),
                str(ROOT / 'native/files/cache_move_jni.c'), '-o', str(library)], capture_output=True, text=True, timeout=30)
            self.assertEqual(native.returncode, 0, native.stdout + native.stderr)
            files = base / 'files'; files.mkdir()
            run = subprocess.run([str(JDK / 'bin/java'), '-Djava.library.path=' + str(base),
                                  '-Downed.assets=' + str(ROOT / 'android/assets'),
                                  '-Downed.hyprland=' + str(ROOT / 'build/deliverables/Omarchy-2026-10-07-arm64-output-orientation-reference/Hyprland'),
                                  '-Downed.toolkit=' + str(ROOT / 'build/deliverables/Omarchy-2026-10-07-arm64-toolkit-shm-reference/base-libhyprtoolkit.so.0.6.0'),
                                  '-Downed.aquamarine=' + str(ROOT / 'build/deliverables/Omarchy-2026-10-07-arm64-reference/libaquamarine.so.0.15.1'),
                                  '-Downed.watchdog=' + str(ROOT / 'build/omarchy-watchdog-20261008-03/components/start-hyprland-stock'),
                                  '-Downed.supervisor=' + str(ROOT / 'build/omarchy-sources/omarchy/bin/omarchy-launch-shell'), '-cp', str(classes),
                                  'dev.loopy.desktop.SessionCase', str(files)], capture_output=True, text=True, timeout=30)
            self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
