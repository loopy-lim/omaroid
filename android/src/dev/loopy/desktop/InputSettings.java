package dev.loopy.desktop;

import android.content.Context;
import android.content.SharedPreferences;

/** Validated, persistent input preferences. Values outside the supported range use defaults. */
public final class InputSettings {
    public enum Modifier { CTRL_ALT, META, ALT }

    private static final String FILE = "input-settings";
    public final Modifier modifier;
    public final boolean naturalScroll;
    public final float scrollSpeed;
    public final float pointerSpeed;
    public final boolean macLayout;

    public InputSettings(Modifier modifier, boolean naturalScroll, float scrollSpeed, float pointerSpeed) {
        this(modifier, naturalScroll, scrollSpeed, pointerSpeed, false);
    }
    public InputSettings(Modifier modifier, boolean naturalScroll, float scrollSpeed, float pointerSpeed, boolean macLayout) {
        this.modifier = modifier == null ? Modifier.CTRL_ALT : modifier;
        this.naturalScroll = naturalScroll;
        this.scrollSpeed = valid(scrollSpeed, 0.25f, 4f, 1f);
        this.pointerSpeed = valid(pointerSpeed, 0.25f, 4f, 1f);
        this.macLayout = macLayout;
    }

    public static InputSettings defaults() { return new InputSettings(Modifier.CTRL_ALT, false, 1f, 1f); }

    public static InputSettings load(Context context) {
        SharedPreferences p = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        Modifier modifier;
        try { modifier = Modifier.valueOf(p.getString("modifier", Modifier.CTRL_ALT.name())); }
        catch (IllegalArgumentException | NullPointerException invalid) { modifier = Modifier.CTRL_ALT; }
        return new InputSettings(modifier, readBoolean(p, "natural-scroll", false),
            readFloat(p, "scroll-speed", 1f), readFloat(p, "pointer-speed", 1f), readBoolean(p, "mac-layout", false));
    }

    public void save(Context context) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString("modifier", modifier.name()).putBoolean("natural-scroll", naturalScroll)
            .putBoolean("mac-layout", macLayout)
            .putFloat("scroll-speed", scrollSpeed).putFloat("pointer-speed", pointerSpeed).apply();
    }

    private static float valid(float value, float min, float max, float fallback) {
        return Float.isFinite(value) && value >= min && value <= max ? value : fallback;
    }
    private static float readFloat(SharedPreferences p, String key, float fallback) {
        try { return p.getFloat(key, fallback); }
        catch (ClassCastException invalid) { return fallback; }
    }
    private static boolean readBoolean(SharedPreferences p, String key, boolean fallback) {
        try { return p.getBoolean(key, fallback); }
        catch (ClassCastException invalid) { return fallback; }
    }
}
