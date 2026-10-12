"""Actual filesystem publication with Android kernel-query APIs as the host boundary."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))


@unittest.skipUnless((JDK / 'bin/javac').is_file(), 'host JDK required')
class KernelInfoTests(unittest.TestCase):
    def test_restricted_leaf_projection_preserves_native_proc_and_rejects_links(self):
        sources = {
            'android/content/Context.java': '''package android.content; public class Context {
 private final java.io.File files; public Context(java.io.File f){files=f;}
 public java.io.File getFilesDir(){return files;} }''',
            'android/system/OsConstants.java': 'package android.system; public class OsConstants {public static final int EACCES=13,ENOENT=2;}',
            'android/system/ErrnoException.java': '''package android.system; public class ErrnoException extends Exception {
 public final int errno; public ErrnoException(String s,int e){super(s);errno=e;} }''',
            'android/system/StructUtsname.java': '''package android.system; public class StructUtsname {
 public String sysname="Linux",release="6.12-owned-test",version="#1 SMP owned kernel"; }''',
            'android/system/Os.java': '''package android.system; public class Os {
 public static int versionErrno=13,unameCalls;
 public static StructUtsname value=new StructUtsname();
 public static Object stat(String path)throws ErrnoException {
  if(path.equals("/proc/version") && versionErrno!=0)throw new ErrnoException("owned stat",versionErrno);
  return new Object();}
 public static StructUtsname uname(){unameCalls++;return value;} }''',
            'dev/loopy/desktop/KernelInfoCase.java': r'''package dev.loopy.desktop;
import android.content.Context;import android.system.Os;import java.nio.file.*;
public class KernelInfoCase {
 static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
 public static void main(String[] args)throws Exception {
  Path files=Path.of(args[0]);Context context=new Context(files.toFile());
  Os.versionErrno=0;
  require(RuntimeKernelInfo.prepare(context)==null && Os.unameCalls==0,"readable native proc must not be replaced");
  Os.versionErrno=13;Path target=RuntimeKernelInfo.prepare(context);
  require(Files.readString(target).equals("Linux version 6.12-owned-test (Android uname projection) #1 SMP owned kernel\n"),"projection must describe actual uname fields without invented compiler metadata");
  long modified=Files.getLastModifiedTime(target).toMillis();
  require(RuntimeKernelInfo.prepare(context).equals(target) && Files.getLastModifiedTime(target).toMillis()==modified,"unchanged kernel should not rewrite the owned leaf");
  Os.value.release="6.13-owned-update";RuntimeKernelInfo.prepare(context);
  require(Files.readString(target).contains("6.13-owned-update"),"projection did not refresh for actual kernel change");
  String retained=Files.readString(target);Os.versionErrno=5;
  try{RuntimeKernelInfo.prepare(context);throw new AssertionError("unexpected native errors must remain visible");}catch(java.io.IOException expected){}
  require(Files.readString(target).equals(retained),"unexpected error replaced previous projection");
  Os.versionErrno=13;Path profile=files.resolve("keep-profile");Files.writeString(profile,"KEEP_MY_PROFILE");
  Files.delete(target);Files.createSymbolicLink(target,profile);
  try{RuntimeKernelInfo.prepare(context);throw new AssertionError("followed projection symlink");}catch(java.io.IOException expected){}
  require(Files.readString(profile).equals("KEEP_MY_PROFILE"),"user link target changed");
  Files.delete(target);Os.value.release="bad\nversion";
  try{RuntimeKernelInfo.prepare(context);throw new AssertionError("invalid uname accepted");}catch(java.io.IOException expected){}
  System.out.println("native proc preserved; restricted leaf uses actual kernel; refresh and link/error checks passed");
 }
}''',
        }
        with tempfile.TemporaryDirectory(prefix='loopy-kernel-') as directory:
            base=Path(directory); paths=[]
            for name,body in sources.items():
                p=base/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(body);paths.append(p)
            paths.append(ROOT/'android/src/dev/loopy/desktop/RuntimeKernelInfo.java')
            paths.append(ROOT/'android/src/dev/loopy/desktop/TextFiles.java')
            classes=base/'classes';classes.mkdir();files=base/'files';files.mkdir()
            compiled=subprocess.run([str(JDK/'bin/javac'),'-d',str(classes),*map(str,paths)],capture_output=True,text=True,timeout=30)
            self.assertEqual(compiled.returncode,0,compiled.stdout+compiled.stderr)
            checked=subprocess.run([str(JDK/'bin/java'),'-cp',str(classes),'dev.loopy.desktop.KernelInfoCase',str(files)],capture_output=True,text=True,timeout=15)
            self.assertEqual(checked.returncode,0,checked.stdout+checked.stderr)
