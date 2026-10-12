"""Execute actual Java launch preparation with inert guest/audio boundaries; no SDK/device."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT/'android/src/dev/loopy/desktop/OmarchyDesktopLaunch.java'
JDK = Path(os.environ.get('JAVA_HOME','/Applications/Android Studio.app/Contents/jbr/Contents/Home'))

CONTEXT = '''package android.content;
public final class Context {
 private final java.io.File files;
 public Context(java.io.File value){files=value;}
 public Context getApplicationContext(){return this;}
 public java.io.File getFilesDir(){return files;}
}
'''

HARNESS = r'''package dev.loopy.desktop;
import android.content.Context;
import java.nio.file.*;
import java.util.*;
class OmarchyRuntimeCatalog {}
class RuntimeResult {final int exitCode=0;final boolean timedOut=false,truncated=false;}
class OmarchySessionBridge {static final String HYPRLAND_CONFIG="/usr/share/loopy/omarchy-bridge/hyprland.lua",GUEST="/usr/share/loopy/omarchy-bridge";}
class RuntimeSession implements AutoCloseable {
 static RuntimeSession last;final Path files;final List<List<String>> preflight=new ArrayList<>();List<String> persistent;int closes;
 RuntimeSession(Context c){files=c.getFilesDir().toPath();}
 static RuntimeSession omarchy(Context c,OmarchyRuntimeCatalog unused){last=new RuntimeSession(c);return last;}
 Path prepare()throws Exception{Files.createDirectories(files.resolve("omarchy-home"));return files.resolve("arch");}
 RuntimeResult run(List<String> args,long timeout)throws Exception {
  preflight.add(List.copyOf(args));
  if(args.contains("/usr/share/omarchy/bin/omarchy-theme-set"))
   IconEnvironmentCase.put(files.resolve("omarchy-home/.local/state/omarchy/current/theme/hyprland.lua"),"OWNED_NEW_THEME\n");
  return new RuntimeResult();
 }
 RuntimeResult runPersistent(List<String> args){persistent=List.copyOf(args);return new RuntimeResult();}
 public void close(){closes++;}
}
class OmarchyGraphics {static List<String> select(RuntimeSession session,List<String> base,String socket){
 if(!socket.isEmpty())throw new AssertionError("unexpected graphics override");return new ArrayList<>(base);
}}
class NativeGraphicsServer {String compositorSocket(){return "";}}
class DesktopAudioFiles {static Path prepare(Path runtime,String guest,String token)throws Exception{return Files.createDirectory(runtime.resolve("audio"));}}
class DesktopAudioPlayer implements AutoCloseable {
 static int starts,closes;static DesktopAudioPlayer start(Context c,Path path,String token)throws Exception{starts++;return new DesktopAudioPlayer();}
 public void close(){closes++;}
}
class DesktopSessionService {
 static DesktopSessionService current(){return null;}
 void bindMicrophone(String token,Path path){throw new AssertionError("live microphone reached");}
 void unbindMicrophone(String token){throw new AssertionError("live microphone reached");}
}
public final class IconEnvironmentCase {
 static final String DATA="XDG_DATA_DIRS=/run/loopy/android-apps:/loopy-remote-client/usr/share:/usr/local/share:/usr/share";
 static void require(boolean value,String code){if(!value)throw new AssertionError(code);}
 static void put(Path path,String text)throws Exception{Files.createDirectories(path.getParent());Files.writeString(path,text);}
 static void check(List<String> env,String token) {
  require(env.get(0).equals("/usr/bin/env"),"original env executable changed");
  require(env.stream().filter(x->x.startsWith("XDG_DATA_DIRS=")).toList().equals(List.of(DATA)),"trusted icon path missing, duplicate or wrong priority");
  List<String> expected=List.of("HOME=/root","WAYLAND_DISPLAY=/run/loopy/wayland-0",
   "XDG_CONFIG_HOME=/root/.config","XDG_CACHE_HOME=/root/.cache","XDG_STATE_HOME=/root/.local/state",
   "XDG_DATA_HOME=/root/.local/share","XDG_CURRENT_DESKTOP=Hyprland","XDG_SESSION_TYPE=wayland",
   "SHELL=/usr/bin/zsh","OMARCHY_PATH=/usr/share/omarchy","PATH=/usr/share/omarchy/bin:/usr/bin:/bin",
   "LOOPY_SESSION="+token,"AQ_SHM_ONLY=1","LIBGL_ALWAYS_SOFTWARE=1","QT_QUICK_BACKEND=software",
   "SAL_USE_VCLPLUGIN=qt6","HYPRLAND_NO_SD_NOTIFY=1","HYPRLAND_NO_SD_VARS=1");
  require(env.containsAll(expected),"unrelated production environment changed");
  require(env.stream().noneMatch(x->x.startsWith("LD_")||x.startsWith("GDK_PIXBUF_")||x.startsWith("GLYCIN_")||x.startsWith("GTK_THEME=")),"decoder, library or theme override added");
 }
 public static void main(String[] args)throws Exception {
  Path files=Path.of(args[0]);boolean first=args[1].equals("first");
  Files.createDirectories(files.resolve("wayland"));
  for(String name:List.of("Hyprland","start-hyprland","quickshell","dbus-run-session","python","bash","pipewire","wireplumber","pipewire-pulse","pactl")) {
   Path executable=files.resolve("arch/usr/bin/"+name);put(executable,"INERT_OWNED_EXECUTABLE\n");executable.toFile().setExecutable(true);
  }
  Path theme=files.resolve("omarchy-home/.local/state/omarchy/current/theme/hyprland.lua");
  if(!first)put(theme,"KEEP_OWNED_THEME\n");
  String token="owned-icon-environment-"+args[1];
  try(OmarchyDesktopLaunch launch=OmarchyDesktopLaunch.prepare(new Context(files.toFile()),new OmarchyRuntimeCatalog(),token)) {
   RuntimeSession session=RuntimeSession.last;
   check(launch.environment,token);
   require(launch.initializedTheme==first,"theme preparation branch changed");
   require(session.preflight.size()==(first?2:1),"unexpected preparation commands");
   for(List<String> command:session.preflight) {
    require(command.subList(0,launch.environment.size()).equals(launch.environment),"preflight did not inherit actual prepared data path");
    check(command,token);
   }
   launch.runPersistent();
   require(session.persistent.subList(0,launch.environment.size()).equals(launch.environment),"ordinary desktop did not inherit prepared data path");
   check(session.persistent,token);
   require(session.persistent.contains("/usr/bin/start-hyprland"),"original compositor launcher changed");
   require(DesktopAudioPlayer.starts==1&&DesktopAudioPlayer.closes==1,"audio lifecycle changed");
   require(Files.readString(theme).equals(first?"OWNED_NEW_THEME\n":"KEEP_OWNED_THEME\n"),"chosen private theme changed");
   try{launch.environment.add("foreign");throw new AssertionError("prepared environment became mutable");}
   catch(UnsupportedOperationException expected){}
  }
  require(RuntimeSession.last.closes==1,"session lifetime changed");
  System.out.println("owned actual launch environment "+args[1]+" passed");
 }
}
'''


@unittest.skipUnless((JDK/'bin/javac').is_file(),'host JDK required')
class OmarchyIconEnvironment(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.directory=tempfile.TemporaryDirectory(prefix='loopy-icon-environment-')
        cls.addClassCleanup(cls.directory.cleanup)
        cls.base=Path(cls.directory.name).resolve()
        context=cls.base/'android/content/Context.java';context.parent.mkdir(parents=True);context.write_text(CONTEXT)
        process=cls.base/'android/os/Process.java';process.parent.mkdir(parents=True);process.write_text('package android.os; public class Process {public static int myPid(){return 2345;}}')
        harness=cls.base/'dev/loopy/desktop/IconEnvironmentCase.java';harness.parent.mkdir(parents=True);harness.write_text(HARNESS)
        cls.classes=cls.base/'classes'
        result=subprocess.run([str(JDK/'bin/javac'),'-d',str(cls.classes),str(context),str(process),str(harness),str(SOURCE)],capture_output=True,text=True,timeout=20)
        if result.returncode:raise AssertionError('actual Java source failed host compilation: '+result.stderr[:2000])

    def run_case(self,mode):
        result=subprocess.run([str(JDK/'bin/java'),'-cp',str(self.classes),'dev.loopy.desktop.IconEnvironmentCase',str(self.base/mode),mode],capture_output=True,text=True,timeout=10)
        self.assertEqual(result.returncode,0,result.stderr[:1500])
        self.assertEqual(result.stdout,'owned actual launch environment '+mode+' passed\n')

    def test_existing_theme_preflight_and_persistent_share_exact_icon_data_path(self):
        self.run_case('existing')

    def test_first_theme_setup_and_persistent_share_exact_icon_data_path(self):
        self.run_case('first')


if __name__=='__main__':unittest.main()
