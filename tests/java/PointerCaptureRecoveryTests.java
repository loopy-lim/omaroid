package dev.loopy.desktop;

/** Actual production policy: lost grant retries once; a declined request stays quiet. */
public final class PointerCaptureRecoveryTests {
    public static void main(String[] args) {
        InputOwnershipPolicy policy = new InputOwnershipPolicy();
        require(policy.update(true, true, true) == InputOwnershipPolicy.REQUEST,
            "initial focused mouse requests capture");
        policy.captured(true);
        require(policy.update(true, true, true) == InputOwnershipPolicy.NONE,
            "granted capture stays stable");

        // Capture can be revoked while Activity, fullscreen and View focus stay active.
        policy.captured(false);
        require(policy.update(true, true, true) == InputOwnershipPolicy.REQUEST,
            "lost granted capture must admit one fresh request");
        for (int i = 0; i < 20; i++) {
            require(policy.update(true, true, true) == InputOwnershipPolicy.NONE,
                "pending recovery request must not repeat");
        }

        // This request was never granted: the false callback must retain refusal policy.
        policy.captured(false);
        for (int i = 0; i < 20; i++) {
            require(policy.update(true, true, true) == InputOwnershipPolicy.NONE,
                "declined recovery request must not create a recapture loop");
        }
        require(policy.update(false, true, true) == InputOwnershipPolicy.NONE,
            "inactive state settles a declined recovery");
        require(policy.update(true, true, true) == InputOwnershipPolicy.REQUEST,
            "a later real focus/foreground entry may request again");
        System.out.println("PASS lost granted capture: one recovery request, pending stable, refusal quiet");
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
