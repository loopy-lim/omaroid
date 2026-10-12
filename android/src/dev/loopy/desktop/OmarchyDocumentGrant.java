package dev.loopy.desktop;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.net.Uri;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** A single install-owned read grant; never claims or releases earlier user grants. */
final class OmarchyDocumentGrant {
    private static final String STORE = "omarchy_document_grants", KEY = "owned-read-uri-v1";

    static synchronized boolean acquire(Context context, Uri document) throws IOException {
        validate(document);
        if (hasRead(context, document)) return false;
        SharedPreferences store = store(context);
        if (store.contains(KEY)) throw new IOException("An earlier install document is still owned");
        // Persist ownership before the grant: death between these calls is recoverable.
        // apply() cannot report a failed disk write and is insufficient here.
        if (!store.edit().putString(KEY, document.toString()).commit()) {
            store.edit().remove(KEY).commit();
            throw new IOException("Install document ownership could not be saved");
        }
        try {
            context.getContentResolver().takePersistableUriPermission(document, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            return true;
        } catch (RuntimeException failure) {
            try { releaseOwned(context, document); }
            catch (IOException | RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    /** Called only when creating a fresh service, before it accepts new work. */
    static synchronized void recover(Context context) throws IOException { releaseOwned(context, null); }

    static synchronized boolean releaseOwned(Context context, Uri expected) throws IOException {
        SharedPreferences store = store(context);
        String value = store.getString(KEY, null);
        if (value == null) return true;
        Uri document = Uri.parse(value); validate(document);
        if (expected != null && !expected.equals(document)) return false;
        if (hasRead(context, document)) {
            try { context.getContentResolver().releasePersistableUriPermission(document, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (SecurityException unavailable) {
                if (hasRead(context, document)) throw new IOException("Owned document read grant remains", unavailable);
            }
        }
        if (hasRead(context, document)) throw new IOException("Owned document read grant remains");
        // If death follows release but precedes this commit, recovery is idempotent.
        if (!store.edit().remove(KEY).commit()) throw new IOException("Install document ownership could not be cleared");
        return true;
    }

    private static boolean hasRead(Context context, Uri document) {
        for (UriPermission grant : context.getContentResolver().getPersistedUriPermissions())
            if (grant.isReadPermission() && grant.getUri().equals(document)) return true;
        return false;
    }
    private static SharedPreferences store(Context context) {
        return context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
    }
    private static void validate(Uri document) throws IOException {
        String value = document == null ? "" : document.toString();
        if (document == null || !"content".equals(document.getScheme()) || document.getAuthority() == null
                || document.getAuthority().isEmpty() || value.length() > 4096
                || value.getBytes(StandardCharsets.UTF_8).length > 4096 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0)
            throw new IOException("Invalid install document ownership record");
    }
    private OmarchyDocumentGrant() { }
}
