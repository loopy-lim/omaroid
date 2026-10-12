package dev.loopy.desktop;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.nio.charset.StandardCharsets;

/** Synchronizes bounded plain text only while this app owns Android window focus. */
final class ClipboardBridge implements AutoCloseable {
    private static final int TEXT_LIMIT = 65536;
    private final ClipboardManager clipboard;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean focused;
    private long revision;
    private String lastText = "";
    private final ClipboardManager.OnPrimaryClipChangedListener changed = this::pushAndroid;
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!focused) return;
            publishNative();
            handler.postDelayed(this, 250);
        }
    };

    ClipboardBridge(Context context) { clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE); }
    void focus(boolean value) {
        if (clipboard == null || focused == value) return;
        if (!value) publishNative();
        focused = value;
        if (value) {
            revision = NativeBridge.clipboardRevision();
            clipboard.addPrimaryClipChangedListener(changed);
            pushAndroid();
            handler.post(poll);
        } else {
            clipboard.removePrimaryClipChangedListener(changed);
            handler.removeCallbacks(poll);
        }
    }
    private void pushAndroid() {
        if (!focused) return;
        ClipData clip = clipboard.getPrimaryClip();
        CharSequence value = clip == null || clip.getItemCount() == 0 ? "" : clip.getItemAt(0).getText();
        if (value == null || value.length() > TEXT_LIMIT) return;
        String text = value.toString();
        if (text.getBytes(StandardCharsets.UTF_8).length > TEXT_LIMIT) return;
        if (!text.equals(lastText) || !text.equals(NativeBridge.getClipboard())) {
            lastText = text;
            NativeBridge.setClipboard(text);
            revision = NativeBridge.clipboardRevision();
        }
    }
    private void publishNative() {
        long current = NativeBridge.clipboardRevision();
        if (current == revision) return;
        revision = current;
        String text = NativeBridge.getClipboard();
        if (!text.equals(lastText)) {
            lastText = text;
            clipboard.setPrimaryClip(ClipData.newPlainText("Loopy Desktop", text));
        }
    }
    @Override public void close() { focus(false); }
}
