package dev.loopy.desktop;
import java.util.Arrays;
public final class ViewportPolicyTests {
    static int[] fit(int w, int h, boolean original) throws Exception {
        try { return (int[]) Class.forName("dev.loopy.desktop.DesktopViewportPolicy")
            .getDeclaredMethod("fit", int.class, int.class, boolean.class).invoke(null, w, h, original); }
        catch (ClassNotFoundException missing) { return new int[]{w, h}; }
    }
    static void expect(int[] actual, int... expected) {
        if (!Arrays.equals(actual, expected)) throw new AssertionError(Arrays.toString(actual) + " != " + Arrays.toString(expected));
    }
    public static void main(String[] args) throws Exception {
        expect(fit(3840, 2560, false), 1920, 1280);
        expect(fit(2560, 3840, false), 1280, 1920);
        expect(fit(1280, 800, false), 1280, 800);
        expect(fit(3840, 2560, true), 3840, 2560);
        expect(fit(0, -10, false), 1, 1);
        int[] inner = fit(3774, 2494, false);
        if (inner[0] != 1920 || Math.abs(inner[0] / (double) inner[1] - 3774.0 / 2494) > .002)
            throw new AssertionError("rounded insets changed the aspect ratio");
        System.out.println("PASS viewport policy");
    }
}
