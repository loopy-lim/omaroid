package android.os;

public final class Handler {
    public final Looper looper;
    public Handler(Looper looper) { this.looper = looper; }
    public boolean post(Runnable action) { action.run(); return true; }
    public void removeCallbacksAndMessages(Object token) { }
}
