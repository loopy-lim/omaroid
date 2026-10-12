package android.accessibilityservice;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.hardware.input.InputManager;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityEvent;

/** The service under test is production code; only Android Binder/service APIs are fixtures. */
public abstract class AccessibilityService extends Context {
    private AccessibilityServiceInfo info = new AccessibilityServiceInfo();
    private final InputManager manager = new InputManager();
    public int configurations;
    public int startedActivities;
    public Intent lastActivity;
    public boolean failLaunch;
    public SharedPreferences preferences;
    public AccessibilityServiceInfo getServiceInfo() { return info; }
    public void setServiceInfo(AccessibilityServiceInfo value) { info = value; configurations++; }
    public <T> T getSystemService(Class<T> type) { return type.cast(manager); }
    public SharedPreferences getSharedPreferences(String name, int mode) { return preferences; }
    public Looper getMainLooper() { return Looper.getMainLooper(); }
    public void startActivity(Intent intent) {
        if (failLaunch) throw new IllegalStateException("fixture launch unavailable");
        startedActivities++; lastActivity = intent;
    }
    protected void onServiceConnected() { }
    protected boolean onKeyEvent(KeyEvent event) { return false; }
    public void onMotionEvent(MotionEvent event) { }
    public abstract void onAccessibilityEvent(AccessibilityEvent event);
    public abstract void onInterrupt();
    public void onDestroy() { }
}
