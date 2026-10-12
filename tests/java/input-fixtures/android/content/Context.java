package android.content;

import android.hardware.input.InputManager;

/** Host fixture for the public service lookup used by the observer. */
public class Context {
    public static final String INPUT_SERVICE = "input";
    private final InputManager manager;
    public Context(InputManager manager) { this.manager = manager; }
    public Context getApplicationContext() { return this; }
    public Object getSystemService(String name) { return INPUT_SERVICE.equals(name) ? manager : null; }
}
