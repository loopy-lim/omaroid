"""Real source-preserving transport derivation; existing files and links cannot be replaced."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))


@unittest.skipUnless((JDK/'bin/javac').is_file(), 'host JDK required')
class OmarchySessionBridgeTests(unittest.TestCase):
    def test_original_supervisor_is_derived_without_changing_the_image_or_following_existing_links(self):
        sources = {
            'android/content/Context.java': '''package android.content; public class Context {
 private final java.io.File f,a; public Context(java.io.File files,java.io.File assets){f=files;a=assets;}
 public java.io.File getFilesDir(){return f;}
 public android.content.res.AssetManager getAssets(){return new android.content.res.AssetManager(a);}}
''',
            'android/content/res/AssetManager.java': '''package android.content.res; public class AssetManager {
 private final java.io.File base;public AssetManager(java.io.File b){base=b;}
 public java.io.InputStream open(String name)throws java.io.IOException{return new java.io.FileInputStream(new java.io.File(base,name));}}
''',
            'dev/loopy/desktop/BridgeCase.java': r'''package dev.loopy.desktop;
import java.nio.file.*;import java.lang.reflect.*;import android.content.Context;
public class BridgeCase {
 static Path prepare(Context c,Path root)throws Exception {
  try{return (Path)Class.forName("dev.loopy.desktop.OmarchySessionBridge").getDeclaredMethod("prepare",Context.class,Path.class).invoke(null,c,root);}
  catch(ClassNotFoundException missing){throw new AssertionError("No original Omarchy shell Android transport",missing);}
  catch(InvocationTargetException e){throw (Exception)e.getCause();}
 }
 static void require(boolean b,String why){if(!b)throw new AssertionError(why);}
 public static void main(String[] a)throws Exception {
  Path base=Path.of(a[0]),files=Files.createDirectory(base.resolve("files")),root=Files.createDirectory(base.resolve("image"));
  Path original=root.resolve("usr/share/omarchy/bin/omarchy-launch-shell");Files.createDirectories(original.getParent());
  Files.copy(Path.of(a[2]),original);byte[] unchanged=Files.readAllBytes(original);
  for(String line:Files.readAllLines(Path.of(a[1]).resolve("omarchy-bridge/app-launch-sources.sha256"))) {
   String relative=line.split("  ",2)[1];Path destination=root.resolve("usr/share/omarchy").resolve(relative);
   Files.createDirectories(destination.getParent());Files.copy(Path.of(a[3]).resolve(relative),destination);
  }
  Path originalApps=root.resolve("usr/share/omarchy/shell/services/AppLibrary.qml");
  byte[] originalAppBytes=Files.readAllBytes(originalApps);
  Path originalShell=root.resolve("usr/share/omarchy/shell/shell.qml");
  Files.copy(Path.of(a[3]).resolve("shell/shell.qml"),originalShell);
  byte[] originalShellBytes=Files.readAllBytes(originalShell);
  Path originalMenu=root.resolve("usr/share/omarchy/shell/plugins/menu/Menu.qml");
  Files.createDirectories(originalMenu.getParent());Files.copy(Path.of(a[3]).resolve("shell/plugins/menu/Menu.qml"),originalMenu);
  byte[] originalMenuBytes=Files.readAllBytes(originalMenu);
  Path originalNetwork=root.resolve("usr/share/omarchy/shell/plugins/panels/network/Panel.qml");
  Files.createDirectories(originalNetwork.getParent());Files.copy(Path.of(a[3]).resolve("shell/plugins/panels/network/Panel.qml"),originalNetwork);
  byte[] originalNetworkBytes=Files.readAllBytes(originalNetwork);
  for(String name:new String[]{"welcome","wifi"}) {
   String relative="install/user/first-run/"+name+".sh";
   Path notice=root.resolve("usr/share/omarchy/"+relative);Files.createDirectories(notice.getParent());
   Files.copy(Path.of(a[3]).resolve(relative),notice);
  }


  Context c=new Context(files.toFile(),Path.of(a[1]).toFile());Path bridge=prepare(c,root);
  require(Files.isRegularFile(bridge.resolve("notice_once.py")),"successful first-run notices repeat on every login");
  for(String name:new String[]{"welcome","wifi"}) {
   Path notice=root.resolve("usr/share/omarchy/install/user/first-run/"+name+".sh");
   byte[] bytes=Files.readAllBytes(notice);
   require(java.util.Arrays.equals(bytes,Files.readAllBytes(Path.of(a[3]).resolve("install/user/first-run/"+name+".sh"))),"original first-run source changed");
   String changed=Files.readString(bridge.resolve("notice-"+name+".sh"));
   String prefix="/usr/bin/python -B /usr/share/loopy/omarchy-bridge/notice_once.py ";
   String restored=changed.replace(prefix+"welcome","omarchy-notification-send")
    .replace(prefix+"wifi","omarchy-notification-send").replace(prefix+"update","omarchy-notification-send");
   require(restored.equals(new String(bytes,java.nio.charset.StandardCharsets.UTF_8)),"first-run actions changed beyond per-notice delivery");
   Files.writeString(notice,"CHANGED_FIRST_RUN");
   try{prepare(c,root);throw new AssertionError("changed first-run preimage accepted");}catch(java.io.IOException expected){}
   Files.write(notice,bytes);
  }
  require(java.util.Arrays.equals(unchanged,Files.readAllBytes(original)),"pinned original launch script changed");
  require(Files.isRegularFile(bridge.resolve("log_capture.py"),LinkOption.NOFOLLOW_LINKS),"actual bounded logger missing");
  require(Files.isRegularFile(bridge.resolve("tablet-input.lua"),LinkOption.NOFOLLOW_LINKS),"production tablet input override missing");
  require(java.util.Arrays.equals(Files.readAllBytes(bridge.resolve("tablet-input.lua")),
    Files.readAllBytes(Path.of(a[1]).resolve("omarchy-bridge/tablet-input.lua"))),"published tablet input differs from the APK");
  for(String name:java.util.List.of("hyprland_actions.py","session_actions.py","mac_commands.py","loopy_chords.py",
      "loopy_input.py","loopy_ime.py","loopy_input_trace.py","input-sources.json","omarchy_clipboard.py", "wayland_clipboard.py",
      "audio_services.py","microphone_source.py","inside_uri.py","browser_inside_route.py","browser_desktop_launch.py"))
    require(Files.isRegularFile(bridge.resolve(name),LinkOption.NOFOLLOW_LINKS)
      && java.util.Arrays.equals(Files.readAllBytes(bridge.resolve(name)),Files.readAllBytes(Path.of(a[1]).resolve("omarchy-bridge/"+name))),
      "session-owned production semantic worker not published: "+name);
  Path microphone=bridge.resolve("microphone_source.py");byte[] microphoneBytes=Files.readAllBytes(microphone);
  Files.writeString(microphone,"CHANGED_EXISTING_MICROPHONE_SOURCE");
  try{prepare(c,root);throw new AssertionError("changed microphone endpoint silently accepted");}catch(java.io.IOException expected){}
  require(Files.readString(microphone).equals("CHANGED_EXISTING_MICROPHONE_SOURCE"),"existing microphone endpoint silently repaired");
  Files.write(microphone,microphoneBytes);
  String entry=Files.readString(bridge.resolve("hyprland.lua"));
  require(entry.equals("dofile('/root/.config/hypr/hyprland.lua')\n"
    +"dofile('/usr/share/loopy/omarchy-bridge/tablet-input.lua')\n"
    +"if os.getenv('LOOPY_SESSION') then\n"
    +"  hl.on('hyprland.start',function() hl.exec_cmd('/usr/bin/python -B /usr/share/loopy/omarchy-bridge/session_actions.py') end)\n"
    +"end\n"),"original config, final tablet override and owned semantic worker not connected");
  byte[] derived=Files.readAllBytes(bridge.resolve("omarchy-launch-shell"));
  require(!java.util.Arrays.equals(derived,unchanged),"Android still uses the unavailable journal transport");
  require(prepare(c,root).equals(bridge),"stable bridge not reused");
  require(Files.isRegularFile(bridge.resolve("shell.qml")),"cold original shell still drops requests before plugin registration");
  require(Files.isRegularFile(bridge.resolve("PluginStartupQueue.qml")),"real Qt startup request queue not published");
  require(Files.isRegularFile(bridge.resolve("platform_action.py")),"Android Wi-Fi transport is missing");
  require(Files.readString(bridge.resolve("shell.qml")).contains("pluginId === \"omarchy.network\""),"network panel still opens unavailable NetworkManager");
  require(java.util.Arrays.equals(originalShellBytes,Files.readAllBytes(originalShell)),"original shell image changed");
  Files.writeString(originalShell,"CHANGED_ORIGINAL_SHELL");
  try{prepare(c,root);throw new AssertionError("unmatched shell preimage accepted");}catch(java.io.IOException expected){}
  Files.write(originalShell,originalShellBytes);
  require(Files.isRegularFile(bridge.resolve("Menu.qml")),"cold menu routes still resolve before rows load");
  require(java.util.Arrays.equals(originalMenuBytes,Files.readAllBytes(originalMenu)),"original menu changed");
  Files.writeString(originalMenu,"CHANGED_ORIGINAL_MENU");
  try{prepare(c,root);throw new AssertionError("unmatched menu preimage accepted");}catch(java.io.IOException expected){}
  Files.write(originalMenu,originalMenuBytes);
  require(Files.isRegularFile(bridge.resolve("NetworkPanel.qml")),"bar and panel IPC still bypass Android Wi-Fi routing");
  Files.copy(bridge.resolve("NetworkPanel.qml"),base.resolve("network-derived.qml"));
  require(java.util.Arrays.equals(originalNetworkBytes,Files.readAllBytes(originalNetwork)),"original network panel changed");
  Files.writeString(originalNetwork,"CHANGED_ORIGINAL_NETWORK");
  try{prepare(c,root);throw new AssertionError("unmatched network panel preimage accepted");}catch(java.io.IOException expected){}
  Files.write(originalNetwork,originalNetworkBytes);

  require(Files.isRegularFile(bridge.resolve("launch-shell_services_AppLibrary.qml")),"original Apps menu still depends on the unavailable systemd scope transport");
  require(Files.isExecutable(bridge.resolve("loopy-app-launch")),"actual Android-owned application exec transport is missing");
  for(String line:Files.readAllLines(Path.of(a[1]).resolve("omarchy-bridge/app-launch-sources.sha256"))) {
   String relative=line.split("  ",2)[1];Path published=bridge.resolve("launch-"+relative.replace('/','_'));
   String browserArgs=" \"$browser_exec\" \"${@/--private/$private_flag}\"";
   String expected=Files.readString(Path.of(a[3]).resolve(relative))
    .replace("systemd-run --user --quiet --collect --unit=\"omarchy-browser-$(date +%s%N)\" \\\n"
      +"    --property=StandardOutput=null --property=StandardError=null \\\n"
      +"    uwsm-app --"+browserArgs,
      "/usr/bin/python -B /usr/share/loopy/omarchy-bridge/browser_launch.py --"+browserArgs+" </dev/null >/dev/null 2>&1 &")
    .replace("uwsm-app --","/usr/share/loopy/omarchy-bridge/loopy-app-launch --")
    .replace("uwsm app --","/usr/share/loopy/omarchy-bridge/loopy-app-launch --");
   require(Files.readString(published).equals(expected),"original caller behavior changed beyond exec transport: "+relative);
   require(Files.isExecutable(published)==relative.startsWith("bin/"),"caller executable mode differs: "+relative);
  }
  Path executable=bridge.resolve("loopy-app-launch");
  Files.setPosixFilePermissions(executable,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
  try{prepare(c,root);throw new AssertionError("non-executable app transport accepted");}catch(java.io.IOException expected){}
  require(!Files.isExecutable(executable),"changed existing permissions were silently overwritten");
  Files.setPosixFilePermissions(executable,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
  require(java.util.Arrays.equals(originalAppBytes,Files.readAllBytes(originalApps)),"original AppLibrary image data changed");
  Files.writeString(originalApps,"CHANGED_APP_LIBRARY");
  try{prepare(c,root);throw new AssertionError("unmatched AppLibrary preimage accepted");}catch(java.io.IOException expected){}
  Files.write(originalApps,originalAppBytes);

  Path keep=files.resolve("keep");Files.writeString(keep,"KEEP_USER_DATA");
  Files.delete(bridge.resolve("omarchy-launch-shell"));Files.createSymbolicLink(bridge.resolve("omarchy-launch-shell"),keep);
  try{prepare(c,root);throw new AssertionError("existing link overwritten or accepted");}catch(java.io.IOException expected){}
  require(Files.readString(keep).equals("KEEP_USER_DATA"),"link target changed");
  Files.writeString(original,"UNTRUSTED_CHANGED_SUPERVISOR");
  try{prepare(c,root);throw new AssertionError("unmatched original preimage accepted");}catch(java.io.IOException expected){}
  System.out.println("original source and existing data preserved; derived real logger and preimage guards passed");
 }
}'''}
        with tempfile.TemporaryDirectory(prefix='loopy-omarchy-bridge-') as directory:
            base=Path(directory);java=[]
            for name,body in sources.items():
                p=base/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(body);java.append(p)
            actual=ROOT/'android/src/dev/loopy/desktop/OmarchySessionBridge.java'
            if actual.exists():java.append(actual)
            java.append(ROOT/'android/src/dev/loopy/desktop/OmarchyAppLaunchFiles.java')
            startup=ROOT/'android/src/dev/loopy/desktop/OmarchyShellStartup.java'
            if startup.exists():java.append(startup)
            notices=ROOT/'android/src/dev/loopy/desktop/OmarchyFirstRun.java'
            if notices.exists():java.append(notices)
            classes=base/'classes';classes.mkdir()
            compiled=subprocess.run([str(JDK/'bin/javac'),'-d',str(classes),*map(str,java)],capture_output=True,text=True,timeout=30)
            self.assertEqual(compiled.returncode,0,compiled.stdout+compiled.stderr)
            work=base/'work';work.mkdir()
            run=subprocess.run([str(JDK/'bin/java'),'-cp',str(classes),'dev.loopy.desktop.BridgeCase',str(work),
                str(ROOT/'android/assets'),str(ROOT/'build/omarchy-sources/omarchy/bin/omarchy-launch-shell'),str(ROOT/'build/omarchy-sources/omarchy')],capture_output=True,text=True,timeout=20)
            self.assertEqual(run.returncode,0,run.stdout+run.stderr)
            # Execute the actual derived entry handlers; a missing/empty Android route fails.
            import re
            panel=(work/'network-derived.qml').read_text()
            body=re.search(r"^  function open\(\) \{\n(.*?)^  \}",panel,re.M|re.S)
            self.assertIsNotNone(body)
            js="const calls=[];const Util={execArgv:argv=>calls.push(argv)};function open(){"+body[1]+"}\nopen();console.log(JSON.stringify(calls));"
            import json
            result=subprocess.run(['node','-e',js],capture_output=True,text=True,check=True)
            self.assertEqual(json.loads(result.stdout),[['/usr/bin/python','-B','/usr/share/loopy/omarchy-bridge/platform_action.py','wifi']])
