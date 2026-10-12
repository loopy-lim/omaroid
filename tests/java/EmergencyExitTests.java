package dev.loopy.desktop;

public final class EmergencyExitTests {
    public static void main(String[] args) {
        EmergencyExitPolicy policy = new EmergencyExitPolicy();
        require(!policy.consume(1, 111, true, false, true), "Alt+Escape must reach Linux");
        require(!policy.consume(1, 29, true, true, true), "ordinary chord must reach Linux");
        require(policy.consume(1, 111, true, true, true), "emergency chord did not release");
        require(!policy.consume(2, 111, false, false, false), "another keyboard release was consumed");
        require(policy.consume(1, 111, true, false, false), "held repeat escaped to Android");
        require(policy.consume(1, 111, false, false, false), "emergency up was unbalanced");
        require(!policy.consume(1, 111, false, false, false), "release consumed twice");
        require(policy.consume(1, 111, true, true, true), "second chord missing");
        policy.clear();
        require(!policy.consume(1, 111, false, false, false), "lifecycle clear retained Escape");
        System.out.println("emergency escape releases once and balances devices");
    }
    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
