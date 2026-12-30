package org.omaroid.surface;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

final class Controls {
    interface Sink { void send(int kind, int a, int b); }
    static final int CTRL=29, ALT=56, SHIFT=42, ESCAPE=1, TAB=15, ENTER=28, BACKSPACE=14;
    private static final String PLAIN="\0\0"+"1234567890"+"-="+"\0\0"+"qwertyuiop"+"[]"+"\0\0"+"asdfghjkl"+";'`"+"\0"+"\\"+"zxcvbnm"+",./";
    private static final String SHIFTED="\0\0"+"!@#$%^&*()"+"_+"+"\0\0"+"\0\0\0\0\0\0\0\0\0\0"+"{}"+"\0\0"+"\0\0\0\0\0\0\0\0\0"+":\"~"+"\0"+"|"+"\0\0\0\0\0\0\0"+"<>?";

    static int scan(char c) {
        if (c>='A'&&c<='Z') c+=32;
        int code=PLAIN.indexOf(c);
        return code>=0 ? code : SHIFTED.indexOf(c);
    }

    static boolean shifted(char c) { return c>='A'&&c<='Z' || SHIFTED.indexOf(c)>=0; }

    private final Sink sink;
    private final Map<Integer, Set<Integer>> keys = new HashMap<>();
    private final int[] owners = new int[768];
    private final Map<Integer, Integer> buttons = new HashMap<>();
    private final Map<Integer, Integer> axes = new HashMap<>();
    private final Map<Integer, double[]> scrollRemainders = new HashMap<>();
    private static final int[] PAD = {105, 106, 103, 108};

    Controls(Sink target) { sink = target; }

    private void transition(int code, boolean down) {
        int count = owners[code] += down ? 1 : -1;
        if (count == (down ? 1 : 0)) sink.send(code >= 272 && code <= 276 ? 2 : 3, code, down ? 1 : 0);
    }

    void key(int device, int code, boolean down) {
        if (code <= 0 || code >= owners.length || (code >= 272 && code <= 276)) return;
        Set<Integer> held = keys.computeIfAbsent(device, k -> new HashSet<>());
        if (down ? held.add(code) : held.remove(code)) transition(code, down);
    }

    void buttons(int device, int now) {
        int changed = buttons.getOrDefault(device, 0) ^ now;
        for (int i = 0; i < 5; i++) if ((changed & (1 << i)) != 0) transition(272 + i, (now & (1 << i)) != 0);
        buttons.put(device, now);
    }

    void scroll(int device, double vertical, double horizontal) {
        double[] remainder = scrollRemainders.computeIfAbsent(device, k -> new double[2]);
        for (int axis = 0; axis < 2; axis++) {
            double ticks = (axis == 0 ? -vertical : horizontal) * 120;
            if (!Double.isFinite(ticks) || ticks == 0) continue;
            double total = Math.max(-12000, Math.min(12000, ticks)) + remainder[axis];
            int whole = (int)Math.rint(total);
            remainder[axis] = total - whole;
            if (whole != 0) sink.send(4, axis, whole);
        }
    }

    void stick(int device, float x, float y) {
        int before = axes.getOrDefault(device, 0), after = 0;
        for (int i = 0; i < 4; i++) {
            float v = (i < 2 ? x : y) * ((i % 2 == 0) ? -1 : 1);
            boolean held = (before & (1 << i)) != 0;
            boolean down = v > (held ? .28f : .5f);
            if (down) after |= 1 << i;
            if (held != down) transition(PAD[i], down);
        }
        axes.put(device, after);
    }

    void remove(int device) {
        Set<Integer> held = keys.remove(device);
        if (held != null) for (int code : held) transition(code, false);
        buttons(device, 0);
        stick(device, 0, 0);
        scrollRemainders.remove(device);
        buttons.remove(device);
        axes.remove(device);
        sink.send(12, 0, 0);
    }

    void forget(int device) {
        Set<Integer> held = keys.remove(device);
        if (held != null) for (int code : held) transition(code, false);
    }

    void cancelPointer(int device) {
        scrollRemainders.remove(device);
        buttons(device, 0);
        sink.send(12, 0, 0);
    }

    void cancelPointers() {
        scrollRemainders.clear();
        for (int device : new HashSet<>(buttons.keySet())) buttons(device, 0);
        sink.send(12, 0, 0);
    }

    void clear() {
        keys.clear();
        scrollRemainders.clear();
        buttons.clear();
        axes.clear();
        java.util.Arrays.fill(owners, 0);
    }

    void reset() {
        clear();
        sink.send(5, 0, 0);
    }
}
