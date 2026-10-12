package dev.loopy.desktop;

import android.content.Context;
import java.util.ArrayList;
import java.util.List;

/** A complete preflight owns only its candidate runtime until activation. */
final class PreparedDesktop implements AutoCloseable {
    final DisplayProfile profile;
    final RuntimeSession session;
    final String token;
    private final OmarchyDesktopLaunch omarchy;
    private boolean started;

    private PreparedDesktop(DisplayProfile profile, RuntimeSession session, String token, OmarchyDesktopLaunch omarchy) {
        this.profile = profile; this.session = session; this.token = token; this.omarchy = omarchy;
    }

    static PreparedDesktop prepare(Context context, DisplayProfile profile) throws Exception {
        String token = profile.isDesktop() ? java.util.UUID.randomUUID().toString() : "";
        if (profile == DisplayProfile.OMARCHY) {
            OmarchyRuntimeCatalog catalog;
            try (java.io.InputStream input = context.getAssets().open("omarchy-runtime.properties")) {
                catalog = OmarchyRuntimeCatalog.read(input);
            }
            OmarchyDesktopLaunch launch = OmarchyDesktopLaunch.prepare(context, catalog, token);
            return new PreparedDesktop(profile, launch.session, token, launch);
        }
        RuntimeSession session = new RuntimeSession(context);
        try {
            session.prepare();
            return new PreparedDesktop(profile, session, token, null);
        } catch (Exception | Error failure) { session.close(); throw failure; }
    }

    RuntimeResult runPersistent(NativeGraphicsServer graphics) throws Exception {
        synchronized (this) {
            if (started) throw new IllegalStateException("Prepared session already activated");
            started = true;
        }
        if (omarchy != null) return omarchy.runPersistent(graphics);
        List<String> command = new ArrayList<>(profile.command);
        if (profile.isDesktop()) {
            if (graphics == null) throw new IllegalStateException("Desktop graphics preparation is missing");
            command.add(token); command.add(graphics.guestSocket());
        }
        return session.runPersistent(command);
    }

    @Override public void close() { if (omarchy != null) omarchy.close(); else session.close(); }
}
