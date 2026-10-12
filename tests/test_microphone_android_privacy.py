"""Execute the real adapter with synthetic platform boundaries; never instantiate Android recording."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT=Path(__file__).resolve().parents[1]
JAVA=ROOT/'android/src/dev/loopy/desktop'
JDK=Path(os.environ.get('JAVA_HOME','/Applications/Android Studio.app/Contents/jbr/Contents/Home'))
ANDROID=Path('/Users/loopy/Library/Android/sdk/platforms/android-36/android.jar')
STUBS={
'android/content/Context.java':'''package android.content;
public class Context {
 public int permission=-1;
 public Context getApplicationContext(){return this;}
 public int checkSelfPermission(String name){return permission;}
 public <T>T getSystemService(Class<T> type){return null;}
 public java.util.concurrent.Executor getMainExecutor(){return Runnable::run;}
}''',
'android/os/Process.java':'''package android.os;
public class Process {public static final int THREAD_PRIORITY_AUDIO=-16;public static int myUid(){return 42;}
 public static void setThreadPriority(int priority){} }
''',
'android/system/StructStat.java':'''package android.system;
public class StructStat {public int st_uid=42,st_mode;public long st_ino,st_dev;}''',
'android/system/Os.java':'''package android.system;
public class Os {
 public static StructStat lstat(String path){return new StructStat();}
 public static StructStat fstat(java.io.FileDescriptor fd){throw new AssertionError("unexpected FIFO open");}
 public static void mkfifo(String path,int mode){throw new AssertionError("unexpected FIFO creation");}
 public static java.io.FileDescriptor open(String path,int flags,int mode){throw new AssertionError("unexpected FIFO open");}
 public static int write(java.io.FileDescriptor fd,byte[] b,int offset,int count)throws ErrnoException{throw new AssertionError("unexpected PCM write");}
 public static int read(java.io.FileDescriptor fd,byte[] b,int offset,int count)throws ErrnoException{throw new AssertionError("unexpected PCM read");}
 public static void close(java.io.FileDescriptor fd){}
}''',
'android/media/AudioManager.java':'''package android.media;
public class AudioManager {
 public boolean isMicrophoneMute(){return false;}
 public static abstract class AudioRecordingCallback {
  public void onRecordingConfigChanged(java.util.List<AudioRecordingConfiguration> configurations){}
 }
}''',
'android/media/AudioFormat.java':'''package android.media;
public class AudioFormat {
 public static final int CHANNEL_IN_MONO=16,ENCODING_PCM_16BIT=2;
 public static class Builder {
  public Builder setSampleRate(int r){return this;}public Builder setChannelMask(int m){return this;}
  public Builder setEncoding(int e){return this;}public AudioFormat build(){return new AudioFormat();}
 }
}''',
'android/media/AudioRecord.java':'''package android.media;
public class AudioRecord {
 public static int allocations;
 public static final int STATE_INITIALIZED=1,RECORDSTATE_RECORDING=3,READ_NON_BLOCKING=1;
 public static int getMinBufferSize(int r,int c,int e){return 3840;}
 public static class Builder {
  public Builder setAudioSource(int source){return this;}public Builder setAudioFormat(AudioFormat f){return this;}
  public Builder setBufferSizeInBytes(int bytes){return this;}
  public AudioRecord build(){allocations++;throw new AssertionError("AudioRecord allocated without current permission");}
 }
 public int getState(){return 1;}public int getRecordingState(){return 0;}
 public AudioRecordingConfiguration getActiveRecordingConfiguration(){return null;}
 public void registerAudioRecordingCallback(java.util.concurrent.Executor executor,AudioManager.AudioRecordingCallback callback){}
 public void unregisterAudioRecordingCallback(AudioManager.AudioRecordingCallback callback){}
 public void startRecording(){throw new AssertionError("recording is prohibited");}
 public int read(byte[] b,int offset,int count,int mode){throw new AssertionError("recording is prohibited");}
 public AudioDeviceInfo getRoutedDevice(){return null;}
 public void stop(){}public void release(){}
}''',
'dev/loopy/desktop/AdapterPermissionCase.java':'''package dev.loopy.desktop;
public class AdapterPermissionCase {
 public static void main(String[] args)throws Exception {
  android.content.Context context=new android.content.Context();
  if(args[1].equals("revoked"))context.permission=0;
  DesktopMicrophoneAndroid factory=new DesktopMicrophoneAndroid(context,java.nio.file.Path.of(args[0]),"session-current");
  if(android.media.AudioRecord.allocations!=0)throw new AssertionError("binding allocated recorder");
  context.permission=-1;
  try {factory.capture();throw new AssertionError("denied capture accepted");}
  catch(java.io.IOException denied){if(!denied.getMessage().equals("Microphone permission unavailable"))throw denied;}
  if(android.media.AudioRecord.allocations!=0 || factory.frames()!=0 || factory.routeType()!=0)
   throw new AssertionError("denied adapter touched recording");
  System.out.println("PASS "+args[1]);
 }
}'''}


@unittest.skipUnless((JDK/'bin/javac').is_file() and ANDROID.is_file(),'JDK and Android API jar required')
class AndroidMicrophonePrivacyTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp=tempfile.TemporaryDirectory(prefix='loopy-microphone-adapter-')
        cls.base=Path(cls.temp.name);sources=[]
        for name,text in STUBS.items():
            path=cls.base/name;path.parent.mkdir(parents=True,exist_ok=True);path.write_text(text);sources.append(path)
        for name in ('DesktopMicrophone.java','DesktopMicrophoneFiles.java','DesktopMicrophoneAndroid.java'):
            path=cls.base/name;text=(JAVA/name).read_text()
            if name=='DesktopMicrophoneAndroid.java' and os.environ.get('LOOPY_MICROPHONE_DENIED_MUTANT')=='1':
                text=text.replace('if (!permission()) throw new IOException("Microphone permission unavailable");','',1)
            path.write_text(text);sources.append(path)
        run=subprocess.run([str(JDK/'bin/javac'),'-cp',str(ANDROID),'-d',str(cls.base),*map(str,sources)],capture_output=True,text=True,timeout=20)
        if run.returncode:raise AssertionError(run.stdout+run.stderr)

    @classmethod
    def tearDownClass(cls):cls.temp.cleanup()

    def run_case(self,name):
        with tempfile.TemporaryDirectory() as tmp:
            directory=Path(tmp)/'audio';directory.mkdir(mode=0o700)
            session=directory/'session';session.write_text('session-current\n');session.chmod(0o600)
            run=subprocess.run([str(JDK/'bin/java'),'-cp',str(self.base)+os.pathsep+str(ANDROID),
                'dev.loopy.desktop.AdapterPermissionCase',str(directory),name],capture_output=True,text=True,timeout=5)
            self.assertEqual(run.returncode,0,run.stdout+run.stderr)
            self.assertEqual(run.stdout.strip(),'PASS '+name)
            self.assertEqual([p.name for p in directory.iterdir()],['session'],'denied adapter created control/PCM files')

    def test_denied_adapter_never_allocates_audiorecord(self):self.run_case('denied')
    def test_revocation_between_binding_and_capture_never_allocates_audiorecord(self):self.run_case('revoked')


if __name__=='__main__':unittest.main()
