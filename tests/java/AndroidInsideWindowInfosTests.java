package dev.loopy.desktop;

/** Pure decisions: a real IWindow token, own UID/display/geometry, and unchanged SF snapshot. */
public final class AndroidInsideWindowInfosTests {
    private static int assertions;
    private static final Object TOKEN = new Object(), OTHER = new Object();
    private static final AndroidInsideFocus.Scope OWN = new AndroidInsideFocus.Scope(17, 186, 10347, 2, 320, 240);
    private static AndroidInsideFocus.Sample row(Object token, int uid, int pid, int type, boolean focused) {
        return new AndroidInsideFocus.Sample(token, uid, pid, type, true, true, focused);
    }
    private static AndroidInsideFocus.Snapshot snapshot(long version, AndroidInsideFocus.Sample... rows) {
        return new AndroidInsideFocus.Snapshot(OWN, version, 320, 240, rows);
    }
    private static void expect(boolean expected, AndroidInsideFocus.Scope scope,
            AndroidInsideFocus.Snapshot before, AndroidInsideFocus.Snapshot after) throws Exception {
        if (AndroidInsideFocus.decide(scope, before, after) != expected) throw new AssertionError("window-token-focus");
        assertions++;
    }
    private static void deny(AndroidInsideFocus.Scope scope, AndroidInsideFocus.Snapshot before,
            AndroidInsideFocus.Snapshot after) throws Exception {
        try { AndroidInsideFocus.decide(scope, before, after); }
        catch (AndroidInsideDisplay.FixedFailure expected) { assertions++; return; }
        throw new AssertionError("unsafe-focus-admitted");
    }
    public static void main(String[] args) throws Exception {
        AndroidInsideFocus.Snapshot yes = snapshot(1, row(TOKEN, 10347, 111, 1, true));
        // product05's TaskInfo bit is false; authoritative own IWindowId bit is true.
        boolean oldTaskFocused = false;
        if (oldTaskFocused) throw new AssertionError("old-fixture");
        expect(true, OWN, yes, yes);
        AndroidInsideFocus.Snapshot no = snapshot(1, row(TOKEN, 10347, 111, 1, false));
        expect(false, OWN, no, no);
        expect(false, OWN, snapshot(1), snapshot(1));
        AndroidInsideFocus.Snapshot popup = snapshot(1, row(TOKEN, 10347, 111, 1, false),
            row(OTHER, 10347, 112, 1000, true));
        expect(true, OWN, popup, popup);
        deny(new AndroidInsideFocus.Scope(0, 186, 10347, 2, 320, 240), yes, yes);
        deny(new AndroidInsideFocus.Scope(17, 0, 10347, 2, 320, 240), yes, yes);
        AndroidInsideFocus.Snapshot foreign = snapshot(1, row(TOKEN, 1000, 111, 1, true));
        deny(OWN, foreign, foreign);
        AndroidInsideFocus.Snapshot duplicate = snapshot(1, row(TOKEN, 10347, 111, 1, true),
            row(OTHER, 10347, 111, 1, true));
        deny(OWN, duplicate, duplicate);
        AndroidInsideFocus.Snapshot repeated = snapshot(1, row(TOKEN, 10347, 111, 1, false),
            row(TOKEN, 10347, 111, 1, true));
        deny(OWN, repeated, repeated);
        AndroidInsideFocus.Snapshot missingToken = snapshot(1, row(null, 10347, 111, 1, true));
        deny(OWN, missingToken, missingToken);
        AndroidInsideFocus.Snapshot invalidPid = snapshot(1, row(TOKEN, 10347, 0, 1, true));
        deny(OWN, invalidPid, invalidPid);
        AndroidInsideFocus.Snapshot systemWindow = snapshot(1, row(TOKEN, 10347, 111, 2000, true));
        deny(OWN, systemWindow, systemWindow);
        expect(false, OWN, yes, snapshot(2, row(OTHER, 10347, 111, 1, false)));
        expect(false, OWN, yes, snapshot(2, row(TOKEN, 10347, 111, 1, false)));
        AndroidInsideFocus.Snapshot resized = new AndroidInsideFocus.Snapshot(OWN, 1, 321, 240,
            new AndroidInsideFocus.Sample[] {row(TOKEN, 10347, 111, 1, true)});
        deny(OWN, resized, resized);
        deny(new AndroidInsideFocus.Scope(17, 186, 10347, 3, 320, 240), yes, yes);
        deny(new AndroidInsideFocus.Scope(18, 186, 10347, 2, 320, 240), yes, yes);
        deny(new AndroidInsideFocus.Scope(17, 187, 10347, 2, 320, 240), yes, yes);
        AndroidInsideFocus.Snapshot tooMany = snapshot(1, new AndroidInsideFocus.Sample[65]);
        deny(OWN, tooMany, tooMany);
        System.out.println("AndroidInsideWindowInfosTests " + assertions + " assertions");
    }
}
