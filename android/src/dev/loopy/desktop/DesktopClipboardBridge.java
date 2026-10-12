package dev.loopy.desktop;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.TimeUnit;

/** Focus-scoped Android clipboard relay for the current nested desktop session. */
final class DesktopClipboardBridge implements AutoCloseable {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ClipboardManager clipboard;
    private final File directory;
    private ClipboardManager.OnPrimaryClipChangedListener changed;
    private DirectoryEvents.Subscription observer;
    private String token = "";
    private String lastAndroid, lastGuest;
    private String guestVersion;
    private Origin latest = Origin.NONE;
    private boolean focused, listening, closed;
    private enum Origin { NONE, ANDROID, GUEST }

    DesktopClipboardBridge(Context context) {
        clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        directory = new File(context.getFilesDir(), "wayland");
        if (!directory.isDirectory() && !directory.mkdirs())
            throw new IllegalStateException("clipboard directory unavailable");
    }

    /** Empty token ends the session; all other tokens must be canonical UUID shape. */
    void session(String next) {
        if (!onMain()) { String value = next; main.post(() -> session(value)); return; }
        if (closed) return;
        if (next == null) next = "";
        if (!next.isEmpty() && !DesktopClipboardCodec.validToken(next))
            throw new IllegalArgumentException("invalid desktop session token");
        if (next.equals(token)) return;
        stopObserving();
        stopListening();
        token = next;
        lastAndroid = lastGuest = guestVersion = null;
        latest = Origin.NONE;
        updateListening();
        if (!token.isEmpty()) {
            observe(token);
            if (focused) synchronizeInitial();
        }
    }

    void focus(boolean value) {
        if (!onMain()) { main.post(() -> focus(value)); return; }
        if (closed || focused == value) return;
        focused = value;
        updateListening();
        if (focused && !token.isEmpty()) synchronizeInitial();
    }

    private void updateListening() {
        if (clipboard == null) return;
        boolean shouldListen = focused && !token.isEmpty();
        if (shouldListen == listening) return;
        if (!shouldListen) { stopListening(); return; }
        String subscribed = token;
        changed = () -> main.post(() -> {
            if (subscribed.equals(token)) publishAndroid(false);
        });
        clipboard.addPrimaryClipChangedListener(changed);
        listening = true;
    }
    private void stopListening() {
        if (listening && clipboard != null) clipboard.removePrimaryClipChangedListener(changed);
        listening = false;
        changed = null;
    }

    private void synchronizeInitial() {
        File guest = guestFile(token);
        boolean first = lastGuest == null && lastAndroid == null;
        if (guest.isFile()) {
            boolean updated = acceptGuest(token);
            if (!updated) publishAndroid(first); // Android may have changed while we were unfocused.
        } else publishAndroid(first); // Initial nil must not clear Linux; a later clear may.
    }

    private void publishAndroid(boolean initial) {
        if (!focused || token.isEmpty() || clipboard == null) return;
        ClipData clip = clipboard.getPrimaryClip();
        String text;
        if (clip == null || clip.getItemCount() == 0) {
            if (initial) return;
            text = ""; // A real later clear is distinct from initial absence.
        } else {
            CharSequence value = clip.getItemAt(0).getText();
            if (value == null) return; // URI or other unsupported data is not a clear.
            text = value.toString();
        }
        if (latest == Origin.GUEST && text.equals(lastGuest)
            || latest == Origin.ANDROID && text.equals(lastAndroid)) return;
        byte[] record;
        try { record = DesktopClipboardCodec.encode(text); }
        catch (IllegalArgumentException unsupported) { return; }
        try {
            atomicWrite(androidFile(token), record);
            lastAndroid = text;
            latest = Origin.ANDROID;
        } catch (IOException ignored) { /* Clipboard content is never logged. */ }
    }

    private void observe(String session) {
        observer = DirectoryEvents.observe(directory, path -> {
            if (("clip-guest-" + session).equals(path)) main.post(() -> acceptGuest(session));
        });
    }

    private boolean acceptGuest(String session) {
        if (closed || !focused || clipboard == null || !session.equals(token)) return false;
        String text;
        String version;
        try {
            File source = guestFile(session);
            version = version(source);
            if (version.equals(guestVersion)) return false;
            text = DesktopClipboardCodec.decode(readBounded(source));
            if (!version.equals(version(source))) return false; // A rename raced the read.
        }
        catch (IOException | IllegalArgumentException invalid) { return false; }
        guestVersion = version;
        lastGuest = text;
        if (latest == Origin.ANDROID && text.equals(lastAndroid) && androidEquals(text)) return true;
        latest = Origin.GUEST;
        if (text.isEmpty()) {
            if (clipboard.hasPrimaryClip()) clipboard.clearPrimaryClip();
        } else {
            ClipData current = clipboard.getPrimaryClip();
            CharSequence existing = current == null || current.getItemCount() == 0
                ? null : current.getItemAt(0).getText();
            if (existing == null || !text.contentEquals(existing))
                clipboard.setPrimaryClip(ClipData.newPlainText("Loopy Desktop", text));
        }
        return true;
    }

    private boolean androidEquals(String text) {
        ClipData current = clipboard.getPrimaryClip();
        if (current == null || current.getItemCount() == 0) return text.isEmpty();
        CharSequence value = current.getItemAt(0).getText();
        return value != null && text.contentEquals(value);
    }

    private static byte[] readBounded(File source) throws IOException {
        try (FileInputStream input = new FileInputStream(source);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int size, total = 0;
            while ((size = input.read(buffer)) != -1) {
                total += size;
                if (total > DesktopClipboardCodec.MAX_BYTES) throw new IOException("clipboard record too large");
                output.write(buffer, 0, size);
            }
            return output.toByteArray();
        }
    }

    /** Atomic guest renames change inode even when text returns to an older value. */
    private static String version(File source) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(source.toPath(), BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) throw new IOException("clipboard record is not a regular file");
        return String.valueOf(attributes.fileKey()) + ':' + attributes.size() + ':'
            + attributes.lastModifiedTime().to(TimeUnit.NANOSECONDS) + ':'
            + attributes.creationTime().to(TimeUnit.NANOSECONDS);
    }

    private static void atomicWrite(File destination, byte[] data) throws IOException {
        Path temp = Files.createTempFile(destination.getParentFile().toPath(), ".clipboard-", ".tmp");
        try {
            Files.write(temp, data);
            Files.move(temp, destination.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
    }

    private File guestFile(String session) { return new File(directory, "clip-guest-" + session); }
    private File androidFile(String session) { return new File(directory, "clip-android-" + session); }
    private void stopObserving() { if (observer != null) { observer.close(); observer = null; } }
    private boolean onMain() { return Looper.myLooper() == Looper.getMainLooper(); }

    @Override public void close() {
        if (!onMain()) { main.post(this::close); return; }
        if (closed) return;
        closed = true;
        stopObserving();
        stopListening();
        listening = focused = false;
        token = "";
        lastAndroid = lastGuest = guestVersion = null;
        latest = Origin.NONE;
    }
}
