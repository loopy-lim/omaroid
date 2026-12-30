package org.omaroid.surface;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.*;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.IOException;

public final class MediaActivity extends Activity {
    static final int OUTPUT=2;
    private static final int VIDEO=1,MIC=3;
    private VideoView video;
    private MediaController controller;
    private TextView status;
    private Button open,save,start,stop;
    private Uri destination;
    private MediaRecorder recorder;
    private boolean playing, heardInput;
    private long started;
    private final Runnable meter=this::updateMeter;

    static Intent document(boolean output) {
        Intent intent=new Intent(output ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY,true)
                .setType(output ? "audio/mp4" : "video/*");
        if (output) intent.putExtra(Intent.EXTRA_TITLE,"Omaroid-"+System.currentTimeMillis()+".m4a");
        return intent;
    }

    static boolean local(Uri uri) {
        return uri!=null && "content".equals(uri.getScheme()) && uri.getAuthority()!=null && !uri.getAuthority().isEmpty();
    }

    private Button button(LinearLayout bar,String name,View.OnClickListener click) {
        Button button=new Button(this);
        button.setText(name);
        button.setOnClickListener(click);
        bar.addView(button,new LinearLayout.LayoutParams(0,-2,1));
        return button;
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout page=new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0xff141b22);
        page.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets bars=insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left,bars.top,bars.right,bars.bottom);
            return insets;
        });
        LinearLayout bar=new LinearLayout(this);
        page.addView(bar);
        button(bar,"데스크톱",v->finish());
        open=button(bar,"동영상 열기",v->pick(VIDEO));
        save=button(bar,"녹음 파일 만들기",v->pick(OUTPUT));
        start=button(bar,"녹음 시작",v->record());
        stop=button(bar,"녹음 중지",v->stopRecording(false));
        status=new TextView(this);
        status.setGravity(Gravity.CENTER);
        status.setText("기기 동영상을 열거나 녹음할 M4A 파일을 먼저 만드세요.");
        page.addView(status);
        video=new VideoView(this);
        controller=new MediaController(this);
        video.setMediaController(controller);
        video.setOnErrorListener((player,what,extra)->{
            stopVideo();
            status.setText("파일을 열 수 없거나 기기에서 지원하지 않는 동영상입니다.");
            return true;
        });
        FrameLayout screen=new FrameLayout(this);
        screen.addView(video,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        page.addView(screen,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(page);
        controls();
    }

    private boolean permitted() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED;
    }

    private void controls() {
        boolean idle=recorder==null;
        open.setEnabled(idle);
        save.setEnabled(idle && getPackageManager().hasSystemFeature(PackageManager.FEATURE_MICROPHONE));
        start.setEnabled(idle && destination!=null);
        start.setText(permitted() ? "녹음 시작" : "마이크 허용");
        stop.setEnabled(!idle);
        status.setTextColor(idle ? 0xff92edc7 : 0xffff9999);
    }

    private void pick(int request) {
        Intent intent=document(request==OUTPUT);
        ResolveInfo picker=getPackageManager().resolveActivity(intent,PackageManager.MATCH_SYSTEM_ONLY);
        if (picker==null) { status.setText("Android 파일 선택기를 찾을 수 없습니다."); return; }
        intent.setClassName(picker.activityInfo.packageName,picker.activityInfo.name);
        status.setText("동영상 또는 새 녹음 파일을 선택하세요.");
        try { startActivityForResult(intent,request); }
        catch (ActivityNotFoundException | SecurityException e) { status.setText("파일 선택기를 열 수 없습니다."); }
    }

    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (request!=VIDEO && request!=OUTPUT) return;
        if (result!=RESULT_OK) {
            status.setText(destination==null ? "파일 선택을 취소했습니다." : "선택을 취소했습니다. 기존 녹음 파일을 사용할 수 있습니다.");
            return;
        }
        Uri uri=data==null ? null : data.getData();
        if (!local(uri)) { status.setText("Android 파일만 사용할 수 있습니다."); return; }
        if (request==OUTPUT) {
            destination=uri;
            status.setText("파일을 만들었습니다. 마이크 권한을 허용한 뒤 녹음 시작을 누르세요.");
        } else {
            playing=true;
            status.setText("동영상을 탭하면 재생 제어가 표시됩니다.");
            video.setVideoURI(uri);
            video.start();
        }
        controls();
    }

    private void stopVideo() {
        if (!playing) return;
        playing=false;
        controller.hide();
        video.stopPlayback();
        video.setVideoURI(null);
    }

    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] grants) {
        super.onRequestPermissionsResult(request,permissions,grants);
        if (request!=MIC) return;
        controls();
        status.setText(permitted() ? "마이크 사용 가능 · 녹음 시작을 누르세요." : "녹음하려면 Android에서 마이크 권한을 허용하세요.");
    }

    private void record() {
        if (destination==null || recorder!=null) return;
        if (!permitted()) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},MIC);
            return;
        }
        stopVideo();
        Uri output=destination;
        destination=null;
        try (ParcelFileDescriptor file=getContentResolver().openFileDescriptor(output,"rw")) {
            if (file==null) throw new IOException();
            recorder=new MediaRecorder();
            recorder.setOnErrorListener((source,what,extra)->{
                if (source==recorder) stopRecording(true);
            });
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioSamplingRate(44100);
            recorder.setAudioEncodingBitRate(128000);
            recorder.setOutputFile(file.getFileDescriptor());
            recorder.prepare();
            recorder.start();
            started=SystemClock.elapsedRealtime();
            heardInput=false;
            controls();
            updateMeter();
        } catch (IOException | RuntimeException e) {
            if (recorder!=null) stopRecording(true);
            else { controls(); status.setText("파일을 쓸 수 없습니다. 다른 저장 위치를 선택하세요."); }
        }
    }

    private void updateMeter() {
        if (recorder==null) return;
        try {
            int peak=recorder.getMaxAmplitude();
            if (peak>0) heardInput=true;
            long seconds=(SystemClock.elapsedRealtime()-started)/1000;
            status.setText("● 녹음 중 · "+seconds+"초 · "+(peak>0 ? "입력 감지" : "입력 대기")+" · 화면을 벗어나면 중지됩니다.");
            status.postDelayed(meter,500);
        } catch (IllegalStateException e) {
            stopRecording(true);
        }
    }

    private void stopRecording(boolean failed) {
        if (recorder==null) return;
        status.removeCallbacks(meter);
        MediaRecorder current=recorder;
        recorder=null;
        try { current.stop(); }
        catch (RuntimeException e) { failed=true; }
        finally { current.release(); }
        controls();
        status.setText(failed ? "녹음 실패 · 파일이 비어 있거나 손상되었을 수 있습니다."
                : heardInput ? "입력을 감지했고 선택한 파일에 녹음을 저장했습니다."
                : "파일을 저장했지만 입력을 감지하지 못했습니다. 마이크 설정과 녹음 파일을 확인하세요.");
    }

    @Override public void onTopResumedActivityChanged(boolean top) {
        super.onTopResumedActivityChanged(top);
        if (!top) stopRecording(false);
    }

    @Override protected void onPause() {
        stopRecording(false);
        if (playing) {
            stopVideo();
            status.setText("재생이 중지되었습니다. 동영상을 다시 열어 주세요.");
        }
        super.onPause();
    }
}
