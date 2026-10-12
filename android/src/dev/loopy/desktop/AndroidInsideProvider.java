package dev.loopy.desktop;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Exported solely for an actual UID2000 Binder caller; carries FDs, never pixels/files. */
public final class AndroidInsideProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    @Override public Bundle call(String method, String arg, Bundle extras) {
        int actualUid = Binder.getCallingUid(), actualPid = Binder.getCallingPid();
        if (actualUid != 2000 || actualPid <= 0) throw new SecurityException("inside-caller");
        if (!("take".equals(method) || "ack".equals(method) || "focus".equals(method)
            || "release_focus".equals(method)) || arg != null || extras == null)
            return AndroidInsideAppHub.error("MALFORMED");
        Set<String> names = new HashSet<>(Arrays.asList("session", "app_uid", "shell_pid", "birth", "generation"));
        if (!"take".equals(method)) names.add("grant_token");
        if ("focus".equals(method)) {
            names.add("window_token"); names.add("window_id_transaction"); names.add("window_focus_transaction");
        }
        if (!extras.keySet().equals(names) || !(extras.get("session") instanceof String)
            || !(extras.get("app_uid") instanceof Integer) || !(extras.get("shell_pid") instanceof Integer)
            || !(extras.get("birth") instanceof Long) || !(extras.get("generation") instanceof Long))
            return AndroidInsideAppHub.error("MALFORMED");
        String session = extras.getString("session"); int appUid = extras.getInt("app_uid");
        int shellPid = extras.getInt("shell_pid"); long birth = extras.getLong("birth"), generation = extras.getLong("generation");
        if (actualPid != shellPid) throw new SecurityException("inside-caller");
        if (session == null || !session.matches("[A-Za-z0-9-]{1,64}") || appUid < 10000 || appUid >= 100000
            || birth <= 0 || generation <= 0) return AndroidInsideAppHub.error("MALFORMED");
        if ("take".equals(method))
            return AndroidInsideAppHub.take(session, appUid, shellPid, birth, generation, actualUid, actualPid);
        Object token = extras.get("grant_token");
        if (!(token instanceof String) || !AndroidInsideGrant.validToken((String) token))
            return AndroidInsideAppHub.error("MALFORMED");
        if ("focus".equals(method)) {
            Object window = extras.get("window_token");
            Object windowId = extras.get("window_id_transaction"), focused = extras.get("window_focus_transaction");
            if (!(window instanceof IBinder) || !(windowId instanceof Integer) || !(focused instanceof Integer)
                || !AndroidInsideWindowRelay.transactionsAllowed((Integer) windowId, (Integer) focused))
                return AndroidInsideAppHub.error("MALFORMED");
            return AndroidInsideAppHub.focus(session, appUid, shellPid, birth, generation, (String) token,
                (IBinder) window, (Integer) windowId, (Integer) focused, actualUid, actualPid);
        }
        if ("release_focus".equals(method))
            return AndroidInsideAppHub.releaseFocus(session, appUid, shellPid, birth, generation, (String) token,
                actualUid, actualPid);
        return AndroidInsideAppHub.ack(session, appUid, shellPid, birth, generation, (String) token, actualUid, actualPid);
    }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        throw new SecurityException("inside-call-only");
    }
    @Override public String getType(Uri uri) { throw new SecurityException("inside-call-only"); }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new SecurityException("inside-call-only"); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new SecurityException("inside-call-only"); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new SecurityException("inside-call-only");
    }
}
