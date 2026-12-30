package org.omaroid.surface;

import android.text.InputType;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;

final class DesktopView extends SurfaceView {
    private final SurfaceActivity activity;
    private int generation;
    private boolean editing;

    DesktopView(SurfaceActivity context) {
        super(context);
        activity = context;
        setFocusableInTouchMode(true);
        setKeepScreenOn(false);
    }

    void toggleKeyboard() {
        if (editing) { activity.compose('R', ""); cancel(); return; }
        editing = true;
        requestFocus();
        InputMethodManager ime = getContext().getSystemService(InputMethodManager.class);
        ime.restartInput(this);
        ime.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT);
        activity.accessory(true);
    }

    void cancel() {
        ++generation;
        if (!editing) return;
        editing = false;
        getContext().getSystemService(InputMethodManager.class).hideSoftInputFromWindow(getWindowToken(), 0);
        activity.accessory(false);
    }

    @Override public boolean onCheckIsTextEditor() { return editing; }
    @Override public InputConnection onCreateInputConnection(EditorInfo info) {
        if (!editing) return null;
        info.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        info.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_NONE;
        final int id = ++generation;
        return new BaseInputConnection(this, true) {
            private String pending = "";
            private boolean active() { return id == generation && editing && hasWindowFocus() && isFocused(); }
            @Override public boolean setComposingText(CharSequence text, int cursor) {
                if (!active() || !activity.compose('P', text)) return false;
                pending = text.toString();
                return true;
            }
            @Override public boolean commitText(CharSequence text, int cursor) {
                if (!active()) return false;
                if (!pending.isEmpty() && "\n".contentEquals(text)) {
                    String word=pending;
                    pending="";
                    activity.compose('C', word, false);
                }
                boolean plain = activity.composing();
                pending = "";
                return activity.compose('C', text, !plain);
            }
            @Override public boolean finishComposingText() {
                if (!active()) return true;
                if (pending.isEmpty()) return true;
                String text=pending;
                pending="";
                return activity.compose('C', text, false);
            }
            @Override public boolean deleteSurroundingText(int before, int after) {
                if (!active() || before != 1 || after != 0) return false;
                if (activity.composing()) {
                    if (pending.isEmpty()) return activity.compose('R', "");
                    int end = pending.offsetByCodePoints(pending.length(), -1);
                    return setComposingText(pending.substring(0, end), 1);
                }
                return activity.compose('D', "");
            }
            @Override public boolean sendKeyEvent(KeyEvent e) {
                if (!active()) return false;
                int code = e.getKeyCode();
                if (code != KeyEvent.KEYCODE_DEL && code != KeyEvent.KEYCODE_ENTER) return false;
                if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
                return code == KeyEvent.KEYCODE_DEL ? deleteSurroundingText(1, 0) : finishComposingText() && commitText("\n", 1);
            }
        };
    }
}
