package dev.loopy.desktop;

public final class AndroidInsideRetirementTests {
    private static int checks;
    private static void check(boolean value, String message) {
        checks++; if (!value) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        long[] now = {100}; int[] pauses = {0};
        boolean result = AndroidInsideRetirement.await(() -> now[0] >= 160, () -> true,
            () -> now[0], delay -> { now[0] += delay; pauses[0]++; }, 200);
        check(result, "actor drain and actual clean witness must complete");
        check(now[0] == 160 && pauses[0] == 3, "wait until actual drain, no unnecessary wait");
        now[0] = 100; pauses[0] = 0;
        check(!AndroidInsideRetirement.await(() -> false, () -> true, () -> now[0],
            delay -> { now[0] += delay; pauses[0]++; }, 53), "live actors cannot receive clean ACK");
        check(now[0] == 153 && pauses[0] == 3, "bounded final poll without timeout overshoot");
        check(!AndroidInsideRetirement.await(() -> true, () -> false, () -> now[0],
            delay -> { throw new AssertionError("drained failure must return"); }, 10),
            "drained process with failed task/input/focus cleanup remains pending");
        check(AndroidInsideRetirement.await(() -> true, () -> true, () -> now[0],
            delay -> { throw new AssertionError("clean actor set must return"); }, 0),
            "already clean requires no waiting");
        check(!AndroidInsideRetirement.await(() -> false, () -> true, () -> now[0],
            delay -> { throw new AssertionError("zero bound must not wait"); }, 0), "zero bound is refusal");
        try { AndroidInsideRetirement.await(() -> false, () -> true, () -> 1,
            delay -> { }, -1); throw new AssertionError("negative bound accepted"); }
        catch (IllegalArgumentException expected) { checks++; }
        System.out.println("AndroidInsideRetirementTests: " + checks + " assertions");
    }
}
