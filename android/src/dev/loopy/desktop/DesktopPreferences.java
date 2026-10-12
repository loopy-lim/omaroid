package dev.loopy.desktop;

import android.content.Context;

/** Mode preferences are shared with the system input listener, independent of Activities. */
final class DesktopPreferences {
    static DisplayProfile profile(Context context) {
        try {
            DisplayProfile selected = DisplayProfile.valueOf(context.getSharedPreferences("desktop-preferences", 0)
                .getString("profile", "DESKTOP"));
            return selected.isDesktop() ? selected : DisplayProfile.DESKTOP;
        } catch (IllegalArgumentException | ClassCastException invalid) { return DisplayProfile.DESKTOP; }
    }
    static void profile(Context context, DisplayProfile value) {
        if (value.isDesktop()) context.getSharedPreferences("desktop-preferences", 0).edit().putString("profile", value.name()).apply();
    }
    static ModePolicy.Choice mode(Context context) {
        try {
            return ModePolicy.Choice.valueOf(context.getSharedPreferences("desktop-preferences", 0).getString("mode", "DESKTOP"));
        } catch (IllegalArgumentException | ClassCastException invalid) { return ModePolicy.Choice.DESKTOP; }
    }
    static void mode(Context context, ModePolicy.Choice value) {
        context.getSharedPreferences("desktop-preferences", 0).edit().putString("mode", value.name()).apply();
    }
    static boolean korean(Context context) { return context.getSharedPreferences("desktop-preferences", 0).getBoolean("korean", false); }
    static void korean(Context context, boolean value) { context.getSharedPreferences("desktop-preferences", 0).edit().putBoolean("korean", value).apply(); }
}
