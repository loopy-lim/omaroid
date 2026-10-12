package dev.loopy.desktop;

import java.lang.reflect.Method;

/** Real permission offer/action policy, without granting Android permissions. */
public final class DesktopPermissionPolicyTests {
    private static Class<?> policy;
    public static void main(String[] args) throws Exception {
        try { policy = Class.forName("dev.loopy.desktop.DesktopPermissionPolicy"); }
        catch (ClassNotFoundException missing) { throw new AssertionError("desktop permission policy is missing", missing); }
        Object fresh = policy.getDeclaredConstructor(boolean.class).newInstance(false);
        call(fresh, "observe", new Class<?>[]{boolean.class, boolean.class}, false, false);
        require(!offer(fresh, true), "touch-only launch must not offer keyboard setup");
        call(fresh, "observe", new Class<?>[]{boolean.class, boolean.class}, true, false);
        require(!offer(fresh, false), "first docked launch must wait for a visible Activity");
        require(offer(fresh, true), "first docked launch must offer setup once ready");
        call(fresh, "observe", new Class<?>[]{boolean.class, boolean.class}, false, false);
        require(!offer(fresh, true), "disconnect before showing must cancel pending offer");
        call(fresh, "observe", new Class<?>[]{boolean.class, boolean.class}, false, true);
        require(offer(fresh, true), "a newly connected pointer must offer setup");
        call(fresh, "shown", new Class<?>[0]);
        call(fresh, "observe", new Class<?>[]{boolean.class, boolean.class}, true, true);
        require(!offer(fresh, true), "dismissed setup must not reopen for reconnects");
        Object seen = policy.getDeclaredConstructor(boolean.class).newInstance(true);
        call(seen, "observe", new Class<?>[]{boolean.class, boolean.class}, true, true);
        require(!offer(seen, true), "persisted seen state must survive Activity recreation");
        notification(32, false, true, false, "NONE");
        notification(32, false, false, false, "SETTINGS");
        notification(33, false, false, false, "REQUEST");
        notification(36, false, false, true, "SETTINGS");
        notification(36, true, false, true, "SETTINGS");
        notification(36, true, true, true, "NONE");
        motion(33, true, true, "UNSUPPORTED");
        motion(34, false, true, "DISCONNECTED");
        motion(36, true, false, "AVAILABLE");
        motion(36, true, true, "ACTIVE");
        String gpu = renderer("running: commits=82 frames=1 output=attached renderer=gles glVendor=Google Inc. glRenderer=SwiftShader Device GL_VERSION=3.0 clipboard=private disconnect=internal");
        require(gpu.contains("OpenGL ES") && gpu.contains("Google Inc. · SwiftShader Device"), "GPU identity with spaces must be preserved");
        require(!gpu.contains("commits") && !gpu.contains("private") && !gpu.contains("internal") && !gpu.contains("GL_VERSION"), "renderer summary must hide unrelated diagnostics");
        require(renderer("running: output=attached renderer=gles GL_VENDOR=Qualcomm GL_RENDERER=Adreno 740 GL_VERSION=OpenGL ES 3.2").contains("Qualcomm · Adreno 740"), "native GL identity fields must be supported");
        require(renderer("running: output=attached renderer=cpu reason=eglInitialize denied clipboard=private").contains("CPU"), "GPU failure must report CPU output");
        require(!renderer("running: output=headless renderer=gles glRenderer=Old GPU").contains("Old GPU"), "detached output must not imply an active GPU renderer");
        require(renderer("stopped").contains("중지"), "stopped renderer must not report GPU availability");
        require(!renderer("Wayland failed: private clipboard details").contains("private"), "unknown diagnostics must not leak into the product panel");
        home(28, false, false, "SETTINGS");
        home(29, true, false, "ROLE");
        home(36, false, false, "SETTINGS");
        home(36, true, true, "SETTINGS");
        System.out.println("PASS desktop permission policy: dock offers, persistent dismissal, notification denial, and motion boundaries");
    }
    private static boolean offer(Object value, boolean visible) throws Exception {
        return (boolean) call(value, "shouldOffer", new Class<?>[]{boolean.class}, visible);
    }
    private static void notification(int api, boolean granted, boolean enabled, boolean asked, String expected) throws Exception {
        Object actual = call(null, "notificationAction", new Class<?>[]{int.class, boolean.class, boolean.class, boolean.class},
            api, granted, enabled, asked);
        require(expected.equals(actual.toString()), "wrong notification recovery action for API " + api + ": " + actual);
    }
    private static void motion(int api, boolean connected, boolean capturing, String expected) throws Exception {
        Object actual = call(null, "motionStatus", new Class<?>[]{int.class, boolean.class, boolean.class}, api, connected, capturing);
        require(expected.equals(actual.toString()), "API support cannot be reported as active input ownership");
    }
    private static Object call(Object value, String name, Class<?>[] types, Object... args) throws Exception {
        try {
            Method method = policy.getDeclaredMethod(name, types);
            return method.invoke(value, args);
        } catch (NoSuchMethodException missing) { throw new AssertionError("permission behavior is missing: " + name, missing); }
    }
    private static String renderer(String diagnostics) throws Exception {
        return (String) call(null, "rendererSummary", new Class<?>[]{String.class}, diagnostics);
    }
    private static void home(int api, boolean available, boolean held, String expected) throws Exception {
        Object action = call(null, "homeAction", new Class<?>[]{int.class, boolean.class, boolean.class}, api, available, held);
        require(expected.equals(action.toString()), "Home must use a user-selected role or Android settings");
    }
    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
