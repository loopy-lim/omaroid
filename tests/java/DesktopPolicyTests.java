import dev.loopy.desktop.ModePolicy;
import dev.loopy.desktop.KeyCapturePolicy;

/** Mode transitions and intercepted key pairs, independent of Android fixtures. */
public final class DesktopPolicyTests {
    public static void main(String[] args) {
        ModePolicy auto = new ModePolicy(ModePolicy.Choice.AUTO);
        require(!auto.desktop(false, false), "undocked auto mode stays tablet");
        require(auto.desktop(true, false), "keyboard alone enables desktop");
        require(auto.desktop(false, true), "trackpad alone enables desktop");
        require(!new ModePolicy(ModePolicy.Choice.TABLET).desktop(true, true), "manual tablet wins");
        require(new ModePolicy(ModePolicy.Choice.DESKTOP).desktop(false, false), "manual desktop wins");
        KeyCapturePolicy capture = new KeyCapturePolicy();
        require(capture.capture(2, 117, true, true, true), "active Meta down is captured");
        require(capture.capture(2, 117, true, false, false), "repeat stays captured after focus loss");
        require(!capture.capture(3, 117, false, false, true), "another device up stays untouched");
        require(capture.capture(2, 117, false, false, false), "captured up stays consumed after focus loss");
        require(!capture.capture(2, 117, false, true, true), "unpaired up cannot be eaten");
        require(!capture.capture(2, 3, true, true, false), "unsupported system key stays Android owned");
        System.out.println("PASS desktop policy: 11 mode and paired-key scenarios");
    }
    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
