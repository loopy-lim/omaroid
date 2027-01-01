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
    private final Map<Integer,Map<Integer,Integer>> chords = new HashMap<>();
    private static final int[] MODIFIERS = {SHIFT, CTRL, ALT, 125};

    void chord(int device, int code, boolean down, int mask) {
        if (code<=0 || code>=owners.length || (code>=272 && code<=276)) return;
        Map<Integer,Integer> active=chords.computeIfAbsent(device,k->new HashMap<>());
        if (down) {
            if (active.putIfAbsent(code,mask)!=null) return;
            modifiers(mask,true);
            transition(code,true);
        } else {
            Integer held=active.remove(code);
            if (held==null) return;
            transition(code,false);
            modifiers(held,false);
        }
    }

    private void modifiers(int mask, boolean down) {
        for (int i=0;i<MODIFIERS.length;i++) if ((mask & (1<<i))!=0) transition(MODIFIERS[i],down);
    }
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

    enum Contact { DOWN, MOVE, UP }
    private enum Gesture { TAP, DRAG, PAIR, RIGHT_TAP, SCROLL, PINCH, SWIPE, DONE }
    private final Map<Integer, Fingers> fingers = new HashMap<>();

    private static final class Fingers {
        Gesture mode = Gesture.TAP;
        float x, y;
        double span;

        void anchor(float x, float y, double span) {
            this.x=x;
            this.y=y;
            this.span=span;
        }
    }

    private void shortcut(int device, int code, int mask) {
        chord(device,code,true,mask);
        chord(device,code,false,0);
    }

    void finger(int device, Contact event, int count, long elapsed, float x, float y, double span, int u, int v) {
        if (event==Contact.DOWN && count==1) {
            buttons(device,0);
            Fingers start=new Fingers();
            start.anchor(x,y,0);
            fingers.put(device,start);
            sink.send(1,u,v);
            return;
        }
        Fingers f=fingers.get(device);
        if (f==null) return;
        if (event==Contact.DOWN) {
            if (count==2 && f.mode==Gesture.TAP) f.mode=Gesture.PAIR;
            else if (count==3 && f.mode==Gesture.PAIR) f.mode=Gesture.SWIPE;
            else {
                buttons(device,0);
                f.mode=Gesture.DONE;
            }
            f.anchor(x,y,span);
            return;
        }
        boolean up=event==Contact.UP;
        if (up && count==1) fingers.remove(device);
        float dx=x-f.x, dy=y-f.y;
        double distance=Math.hypot(dx,dy), spread=span-f.span;
        if (f.mode==Gesture.TAP || f.mode==Gesture.DRAG) {
            if (f.mode==Gesture.TAP && (up || distance>=8)) {
                buttons(device,1);
                f.mode=Gesture.DRAG;
            }
            if (f.mode==Gesture.DRAG) sink.send(1,u,v);
            if (up) buttons(device,0);
        } else if (f.mode==Gesture.RIGHT_TAP) {
            if (distance>=12) f.mode=Gesture.DONE;
            else if (up && elapsed<=300) {
                buttons(device,2);
                buttons(device,0);
            }
        } else if (f.mode==Gesture.SWIPE) {
            if (Math.abs(dx)>=72 && Math.abs(dx)>1.5*Math.abs(dy)) {
                shortcut(device,dx>0 ? 104 : 109,10);
                f.mode=Gesture.DONE;
            } else if (up) f.mode=Gesture.DONE;
        } else if (f.mode!=Gesture.DONE) {
            if (f.mode==Gesture.PAIR) {
                if (Math.abs(spread)>=16 && Math.abs(spread)>distance) f.mode=Gesture.PINCH;
                else if (distance>=10) f.mode=Gesture.SCROLL;
            }
            if (f.mode==Gesture.SCROLL) {
                scroll(device,dy/32.,-dx/32.);
                f.anchor(x,y,span);
            } else if (f.mode==Gesture.PINCH && Math.abs(spread)>=32) {
                shortcut(device,spread>0 ? scan('+') : scan('-'),spread>0 ? 3 : 2);
                f.span=span;
            }
            if (up) f.mode=f.mode==Gesture.PAIR ? Gesture.RIGHT_TAP : Gesture.DONE;
        }
    }

    void remainingFinger(int device,float x,float y) {
        Fingers f=fingers.get(device);
        if (f!=null && f.mode==Gesture.RIGHT_TAP) f.anchor(x,y,0);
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
        fingers.remove(device);
        forget(device);
        buttons(device, 0);
        stick(device, 0, 0);
        scrollRemainders.remove(device);
        buttons.remove(device);
        axes.remove(device);
        sink.send(12, 0, 0);
    }

    void forget(int device) {
        Map<Integer,Integer> active=chords.remove(device);
        if (active!=null) active.forEach((code,mask)->{ transition(code,false); modifiers(mask,false); });
        Set<Integer> held = keys.remove(device);
        if (held != null) for (int code : held) transition(code, false);
    }

    void cancelPointer(int device) {
        fingers.remove(device);
        scrollRemainders.remove(device);
        buttons(device, 0);
        sink.send(12, 0, 0);
    }

    void cancelPointers() {
        fingers.clear();
        scrollRemainders.clear();
        for (int device : new HashSet<>(buttons.keySet())) buttons(device, 0);
        sink.send(12, 0, 0);
    }

    void clear() {
        fingers.clear();
        chords.clear();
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
