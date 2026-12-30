package org.omaroid.surface;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.concurrent.FutureTask;

final class MediaCheck {
    private static Button button(View view,String label) {
        if (view instanceof Button && label.contentEquals(((Button)view).getText())) return (Button)view;
        if (view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for (int i=0;i<group.getChildCount();i++) {
                Button found=button(group.getChildAt(i),label);
                if (found!=null) return found;
            }
        }
        return null;
    }

    static void run(Instrumentation check,Bundle result) throws Exception {
        for (boolean output:new boolean[]{false,true}) {
            Intent picker=MediaActivity.document(output);
            if (!(output ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT).equals(picker.getAction())
                    || !(output ? "audio/mp4" : "video/*").equals(picker.getType())
                    || !picker.hasCategory(Intent.CATEGORY_OPENABLE) || !picker.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY,false))
                throw new AssertionError("Local picker");
        }
        for (String address:new String[]{"file:///tmp/a.mp4","https://example.org/a.mp4","content:///a","rtsp://example.org/live"}) {
            if (MediaActivity.local(Uri.parse(address))) throw new AssertionError(address);
        }
        Intent launch=new Intent(check.getTargetContext(),MediaActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        MediaActivity activity=(MediaActivity)check.startActivitySync(launch);
        try {
            FutureTask<Void> exercise=new FutureTask<>(()->{
                View root=activity.getWindow().getDecorView();
                Button start=button(root,"녹음 시작");
                if (start==null) start=button(root,"마이크 허용");
                Button stop=button(root,"녹음 중지");
                if (start.isEnabled() || stop.isEnabled()) throw new AssertionError("Initial recording state");
                Intent data=new Intent().setData(Uri.parse("content://test/document/output"));
                activity.onActivityResult(MediaActivity.OUTPUT,Activity.RESULT_CANCELED,data);
                if (start.isEnabled()) throw new AssertionError("Cancelled output");
                activity.onActivityResult(MediaActivity.OUTPUT,Activity.RESULT_OK,data);
                if (!start.isEnabled() || stop.isEnabled()) throw new AssertionError("Expected explicit start");
                activity.onActivityResult(MediaActivity.OUTPUT,Activity.RESULT_CANCELED,null);
                if (!start.isEnabled() || stop.isEnabled()) throw new AssertionError("Lost pending output");
                return null;
            });
            check.runOnMainSync(exercise);
            exercise.get();
            result.putBoolean("localMedia",true);
        } finally { check.runOnMainSync(activity::finish); }
    }
}
