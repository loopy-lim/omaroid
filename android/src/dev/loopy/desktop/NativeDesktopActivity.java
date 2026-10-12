package dev.loopy.desktop;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** Direct native entry: does not extract or start the built-in PRoot desktop. */
public final class NativeDesktopActivity extends Activity {
    private NativeTermuxPanel panel;
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        panel = new NativeTermuxPanel(this);
        setContentView(panel.view());
    }
    @Override protected void onResume() { super.onResume(); panel.resume(); }
    @Override protected void onPause() { panel.pause(); super.onPause(); }
    @Override protected void onDestroy() { panel.pause(); super.onDestroy(); }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 71 && result == RESULT_OK && data != null && data.getData() != null)
            panel.export(data.getData());
    }
}
