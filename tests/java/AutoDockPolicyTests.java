package dev.loopy.desktop;

import java.lang.reflect.Method;

/** Actual display transition decisions; descriptor refresh must preserve explicit user intent. */
public final class AutoDockPolicyTests {
    private static Object policy;
    private static Method observe;
    public static void main(String[] args) throws Exception {
        Class<?> type;
        try { type = Class.forName("dev.loopy.desktop.AutoDockPolicy"); }
        catch (ClassNotFoundException missing) { throw new AssertionError("AUTO display transition policy is not implemented", missing); }
        java.lang.reflect.Constructor<?> constructor = type.getDeclaredConstructor(); constructor.setAccessible(true);
        observe = type.getDeclaredMethod("observe", ModePolicy.Choice.class, boolean.class, boolean.class);
        observe.setAccessible(true);
        policy = constructor.newInstance();
        expect(ModePolicy.Choice.AUTO, false, false, "LEAVE", "initial undocked AUTO must stop initial display request");
        expect(ModePolicy.Choice.AUTO, false, false, "NONE", "repeated undocked refresh must not launch Android Home");
        expect(ModePolicy.Choice.AUTO, true, false, "ENTER", "new keyboard must enter desktop");
        for (String intent : new String[]{"emergency release", "Android Back", "explicit terminal", "stopped session", "failed output"}) {
            for (int i = 0; i < 3; i++) expect(ModePolicy.Choice.AUTO, true, false, "NONE", "stable descriptor refresh overwrote " + intent);
        }
        expect(ModePolicy.Choice.AUTO, false, true, "NONE", "keyboard to mouse-only capability swap must not enter again");
        expect(ModePolicy.Choice.AUTO, true, true, "NONE", "additional pointer must not reset display intent");
        expect(ModePolicy.Choice.AUTO, false, false, "LEAVE", "real undock must return Android ownership");
        expect(ModePolicy.Choice.AUTO, false, true, "ENTER", "real redock must resume desktop entry");
        expect(ModePolicy.Choice.TABLET, false, false, "NONE", "tablet mode must not launch automatic display actions");
        expect(ModePolicy.Choice.TABLET, true, true, "NONE", "tablet mode must still observe new capabilities");
        expect(ModePolicy.Choice.AUTO, true, true, "NONE", "mode selection already handles entry; stale inventory must not enter twice");
        policy = constructor.newInstance();
        expect(ModePolicy.Choice.AUTO, false, true, "ENTER", "initial connected mouse must enter desktop");
        expect(ModePolicy.Choice.DESKTOP, false, false, "NONE", "desktop mode must ignore automatic undock actions");
        expect(ModePolicy.Choice.AUTO, false, false, "NONE", "non-AUTO observations must keep transition baseline fresh");
        System.out.println("PASS AUTO dock transitions: initial, descriptor refresh, explicit intents, redock and mode changes");
    }
    private static void expect(ModePolicy.Choice choice, boolean keyboard, boolean pointer, String expected, String message) throws Exception {
        Object actual = observe.invoke(policy, choice, keyboard, pointer);
        if (!expected.equals(actual.toString())) throw new AssertionError(message + ": " + actual + " expected " + expected);
    }
}
