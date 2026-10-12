"""Execute the actual generated desktop catalog; Android launchers remain distinct."""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path('/Users/loopy/.sdkman/candidates/java/17.0.10-tem/bin')


class NotionWebRouteTests(unittest.TestCase):
    def test_actual_publish_uses_internal_url_route_and_preserves_native_launchers(self):
        with tempfile.TemporaryDirectory() as directory:
            out = Path(directory)
            stub = out / 'AndroidApps.java'
            stub.write_text('package dev.loopy.desktop; final class AndroidApps { '
                            'static final class Entry { final String component,label; final int uid; '
                            'Entry(String c,String l,int u){component=c;label=l;uid=u;} } }')
            driver = out / 'NotionWebCatalogTests.java'
            driver.write_text('''package dev.loopy.desktop;
import java.nio.file.*; import java.nio.charset.StandardCharsets; import java.util.*;
public final class NotionWebCatalogTests {
 public static void main(String[] args) throws Exception {
  Path runtime=Paths.get(args[0]);
  List<AndroidApps.Entry> apps=Arrays.asList(new AndroidApps.Entry("notion.id/notion.local.id.MainActivity","Notion",10316));
  AndroidAppCatalog.publish(runtime,apps); Path entries=runtime.resolve("android-apps/applications");
  String web=new String(Files.readAllBytes(entries.resolve("loopy-android-notion-web.desktop")),StandardCharsets.UTF_8);
  String wanted="Exec=/usr/bin/python -B /usr/share/loopy/omarchy-bridge/browser_launch.py -- /usr/bin/chromium https://www.notion.so/\\n";
  if(!web.contains(wanted) || web.contains("platform_action.py web"))throw new AssertionError("Notion Web still leaves the internal browser route");
  int inside=0,external=0,count=0;
  try(DirectoryStream<Path> files=Files.newDirectoryStream(entries,"*.desktop")){
   for(Path file:files){count++;String text=new String(Files.readAllBytes(file),StandardCharsets.UTF_8);
    if(text.contains("inside_window.py --component "))inside++;
    if(text.contains("platform_action.py launch "))external++;
   }
  }
  if(inside!=1 || external!=1 || count!=4)throw new AssertionError("Native app entries changed");
  byte[] previous=Files.readAllBytes(entries.resolve("loopy-android-notion-web.desktop"));
  AndroidAppCatalog.publish(runtime,apps);
  if(!Arrays.equals(previous,Files.readAllBytes(entries.resolve("loopy-android-notion-web.desktop"))))throw new AssertionError("Catalog republish changed route");
 }
}''')
            sources = [str(stub), str(driver), str(ROOT / 'android/src/dev/loopy/desktop/AndroidAppCatalog.java')]
            compile_result = subprocess.run([str(JDK / 'javac'), '--release', '8', '-d', str(out), *sources],
                                            capture_output=True, text=True, timeout=30)
            self.assertEqual(compile_result.returncode, 0, compile_result.stderr)
            runtime = out / 'runtime'; runtime.mkdir()
            result = subprocess.run([str(JDK / 'java'), '-cp', str(out),
                                     'dev.loopy.desktop.NotionWebCatalogTests', str(runtime)],
                                    capture_output=True, text=True, timeout=15)
            self.assertEqual(result.returncode, 0, result.stderr)


if __name__ == '__main__':
    unittest.main()
