package dev.loopy.desktop;

import java.lang.reflect.Method;

/** Production capture decisions, with no Android pointer grant assumed by the host. */
public final class PointerOwnershipTests {
    private static Object policy;
    private static Class<?> type;

    public static void main(String[] args) throws Exception {
        try { type = Class.forName("dev.loopy.desktop.InputOwnershipPolicy"); }
        catch (ClassNotFoundException missing) { throw new AssertionError("physical pointer ownership is not implemented", missing); }
        policy = type.getDeclaredConstructor().newInstance();
        require(update(false, true, true) == 0, "background must not capture");
        require(update(true, false, true) == 0, "raw touchpad alone must not capture");
        require(update(true, true, false) == 0, "unfocused desktop must not capture");
        require(update(true, true, true) == 1, "focused fullscreen mouse must request capture");
        for (int i = 0; i < 20; i++) require(update(true, true, true) == 0, "pending request must not repeat every poll");
        call("captured", new Class<?>[]{boolean.class}, true);
        require(update(true, true, true) == 0, "granted capture must remain stable");
        require(update(false, true, true) == 2, "leaving fullscreen must release capture");
        call("captured", new Class<?>[]{boolean.class}, false);
        require(update(true, true, true) == 1, "foreground return may request capture again");
        call("captured", new Class<?>[]{boolean.class}, true);
        require((int) call("suspend", new Class<?>[]{}) == 2, "emergency release must drop capture");
        call("captured", new Class<?>[]{boolean.class}, false);
        require(update(true, true, true) == 0, "emergency release must stay suspended during polling");
        require(update(false, true, true) == 0, "focus churn must not reset emergency suspension");
        require(update(true, true, true) == 0, "focus recovery must preserve emergency suspension");
        call("resume", new Class<?>[]{});
        require(update(true, true, true) == 1, "explicit desktop entry must resume capture");
        call("captured", new Class<?>[]{boolean.class}, false);
        require(update(true, true, true) == 0, "Android refusal must not create a recapture loop");
        require(update(true, false, true) == 0, "mouse removal must clear request eligibility");
        require(update(true, true, true) == 1, "new mouse attachment must request capture");
        require(update(false, true, true) == 2, "focus loss must cancel a queued capture before Android grants it");
        call("captured", new Class<?>[]{boolean.class}, true);
        require(update(false, true, true) == 2, "a late Android grant must be revoked while the desktop is inactive");
        call("captured", new Class<?>[]{boolean.class}, false);
        require(update(false, true, true) == 0, "late grant cancellation must settle without polling requests");
        require(update(true, true, true) == 1, "focus recovery must allow a fresh capture request");
        require((int) call("suspend", new Class<?>[]{}) == 2, "emergency release must cancel a queued grant too");
        call("captured", new Class<?>[]{boolean.class}, true);
        require(update(true, true, true) == 2, "suspension must revoke a late grant even with a focused physical mouse");
        call("captured", new Class<?>[]{boolean.class}, false);
        for (int i = 0; i < 20; i++) require(update(true, true, true) == 0,
            "generic-motion ownership must stay uncaptured across active desktop polling");
        call("resume", new Class<?>[]{});
        require(update(true, true, true) == 1, "only explicit entry may restore capture after generic-motion ownership");
        System.out.println("PASS pointer ownership: focus, mouse, pending/granted capture, detach, emergency release and resume");
    }
    private static int update(boolean active, boolean mouse, boolean focused) throws Exception {
        return (int) call("update", new Class<?>[]{boolean.class, boolean.class, boolean.class}, active, mouse, focused);
    }
    private static Object call(String name, Class<?>[] parameters, Object... values) throws Exception {
        Method method = type.getDeclaredMethod(name, parameters); method.setAccessible(true);
        return method.invoke(policy, values);
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
