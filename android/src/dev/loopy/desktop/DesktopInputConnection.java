package dev.loopy.desktop;

import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.view.KeyEvent;
import android.view.inputmethod.BaseInputConnection;

/** Android composes locally; only committed Unicode is sent to the inner desktop. */
final class DesktopInputConnection extends BaseInputConnection {
    private final DesktopSurface surface;
    private final Editable editable = new SpannableStringBuilder();
    private boolean composing, closed;
    DesktopInputConnection(DesktopSurface surface) { super(surface,true); this.surface = surface; }
    @Override public Editable getEditable() { return editable; }
    @Override public boolean setComposingText(CharSequence text, int cursor) {
        if (closed) return false;
        composing = true;
        return super.setComposingText(text,cursor);
    }
    @Override public boolean commitText(CharSequence text, int cursor) {
        if (closed) return false;
        if (!surface.commitText(text == null ? "" : text.toString())) return false;
        composing = false; editable.clear(); return true;
    }
    @Override public boolean finishComposingText() {
        if (closed) return false;
        String value = composing ? editable.toString() : "";
        if (!value.isEmpty() && !surface.commitText(value)) return false;
        composing = false; editable.clear();
        return true;
    }
    @Override public boolean deleteSurroundingText(int before, int after) {
        if (closed || before < 0 || after < 0 || before > 64 || after > 64) return false;
        if (composing) return super.deleteSurroundingText(before,after);
        boolean accepted = true;
        for (int i=0;i<before;i++) accepted &= surface.imeKey(KeyEvent.KEYCODE_DEL);
        for (int i=0;i<after;i++) accepted &= surface.imeKey(KeyEvent.KEYCODE_FORWARD_DEL);
        return accepted;
    }
    @Override public boolean deleteSurroundingTextInCodePoints(int before, int after) {
        if (composing) return super.deleteSurroundingTextInCodePoints(before,after);
        return deleteSurroundingText(before,after);
    }
    @Override public boolean sendKeyEvent(KeyEvent event) {
        if (closed) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                && composing && !finishComposingText()) return false;
        return surface.imeEvent(event);
    }
    void cancel() { closed = true; composing = false; editable.clear(); }
    @Override public void closeConnection() { cancel(); super.closeConnection(); }
}
