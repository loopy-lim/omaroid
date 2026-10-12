/** Verify semantic Android key mappings without constructing an Android event. */
public final class InputKeyTests {
    public static void main(String[] args) throws Exception {
        Class<?> keys = Class.forName("dev.loopy.desktop.EvdevKeys");
        java.lang.reflect.Method map = keys.getDeclaredMethod("fromAndroid", int.class);
        int[][] examples = {{29,30}, {54,44}, {7,11}, {8,2}, {66,28}, {62,57}, {67,14},
            {61,15}, {59,42}, {60,54}, {113,29}, {114,97}, {57,56}, {58,100},
            {21,105}, {22,106}, {19,103}, {20,108}, {92,104}, {93,109}, {4,0}, {24,0}};
        for (int[] sample : examples) {
            if (((Integer) map.invoke(null, sample[0])) != sample[1]) {
                throw new AssertionError("wrong evdev code for Android " + sample[0]);
            }
        }
        System.out.println("PASS input mappings: " + examples.length + " semantic cases");
    }
}
