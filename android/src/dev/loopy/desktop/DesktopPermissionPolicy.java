package dev.loopy.desktop;

/** Permission choices remain user owned; this policy only offers setup and recovery. */
final class DesktopPermissionPolicy {
    enum NotificationAction { NONE, REQUEST, SETTINGS }
    enum MotionStatus { UNSUPPORTED, DISCONNECTED, AVAILABLE, ACTIVE }
    enum HomeAction { ROLE, SETTINGS }
    private boolean seen, pending;
    DesktopPermissionPolicy(boolean seen) { this.seen = seen; }
    void observe(boolean keyboard, boolean pointer) { pending = !seen && (keyboard || pointer); }
    boolean shouldOffer(boolean visible) { return pending && !seen && visible; }
    void shown() { seen = true; pending = false; }
    static NotificationAction notificationAction(int api, boolean granted, boolean enabled, boolean asked) {
        if (api >= 33 && !granted) return asked ? NotificationAction.SETTINGS : NotificationAction.REQUEST;
        return enabled ? NotificationAction.NONE : NotificationAction.SETTINGS;
    }
    static MotionStatus motionStatus(int api, boolean connected, boolean capturing) {
        if (api < 34) return MotionStatus.UNSUPPORTED;
        if (!connected) return MotionStatus.DISCONNECTED;
        return capturing ? MotionStatus.ACTIVE : MotionStatus.AVAILABLE;
    }
    static HomeAction homeAction(int api, boolean available, boolean held) {
        return api >= 29 && available && !held ? HomeAction.ROLE : HomeAction.SETTINGS;
    }
    static String rendererSummary(String diagnostics) {
        String value = diagnostics == null ? "" : diagnostics;
        if (value.startsWith("stopped")) return "Android 화면 출력: 중지됨";
        String renderer = field(value, "renderer");
        if (field(value, "output").equals("headless") || renderer.equals("headless"))
            return "화면 연결 대기 · Linux 세션 유지";
        if (renderer.equals("gles")) {
            String vendor = field(value, "glVendor", "GL_VENDOR");
            String device = field(value, "glRenderer", "GL_RENDERER");
            String identity = vendor.isEmpty() ? device : device.isEmpty() ? vendor : vendor + " · " + device;
            return "Android 출력: OpenGL ES\n렌더러: " + (identity.isEmpty() ? "장치 이름 확인 안 됨" : identity);
        }
        if (renderer.equals("cpu")) return "Android 출력: CPU" + (field(value, "reason").isEmpty() ? "" : " · GPU 출력 대신 CPU 사용");
        return "Android 화면 출력 상태 확인 필요";
    }
    private static String field(String value, String... names) {
        java.util.regex.Matcher fields = java.util.regex.Pattern.compile("(?<!\\S)([A-Za-z][A-Za-z0-9_]*)=").matcher(value);
        String key = ""; int start = 0;
        while (fields.find()) {
            for (String name : names) if (name.equals(key)) return value.substring(start, fields.start()).trim();
            key = fields.group(1); start = fields.end();
        }
        for (String name : names) if (name.equals(key)) return value.substring(start).trim();
        return "";
    }
}
