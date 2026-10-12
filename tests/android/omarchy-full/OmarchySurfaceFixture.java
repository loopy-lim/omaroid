package dev.loopy.desktop;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.FrameLayout;
import java.util.concurrent.CountDownLatch;

/** Public fixture Surface only; contains no runtime/profile activation behavior. */
public final class OmarchySurfaceFixture extends Activity implements SurfaceHolder.Callback {
    SurfaceView surface;
    final CountDownLatch created = new CountDownLatch(1);
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout content = new FrameLayout(this); content.setBackgroundColor(0xff000000);
        surface = new SurfaceView(this);
        surface.getHolder().setFixedSize(640, 360);
        surface.getHolder().addCallback(this);
        content.addView(surface, new FrameLayout.LayoutParams(640, 360, Gravity.CENTER));
        setContentView(content);
    }
    @Override public void surfaceCreated(SurfaceHolder holder) { created.countDown(); }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }
    @Override public void surfaceDestroyed(SurfaceHolder holder) { }
}
