package org.omaroid.surface;

import static org.omaroid.surface.Controls.Contact.*;
import java.util.ArrayList;
import java.util.List;

public final class ControlsTest {
    static final List<String> log = new ArrayList<>();

    static void expect(String... events) {
        if (!log.equals(List.of(events))) throw new AssertionError(log);
        log.clear();
    }

    static void gestures(Controls c) {
        c.finger(7,DOWN,1,0,10,10,0,100,100);
        c.finger(7,MOVE,1,20,12,10,0,120,100);
        expect("1:100:100");
        c.finger(7,UP,1,80,12,10,0,120,100);
        expect("2:272:1","1:120:100","2:272:0");

        c.finger(7,DOWN,1,0,10,10,0,100,100);
        c.finger(7,MOVE,1,40,30,10,0,300,100);
        c.cancelPointer(7);
        c.finger(7,UP,1,80,30,10,0,300,100);
        expect("1:100:100","2:272:1","1:300:100","2:272:0","12:0:0");

        c.finger(7,DOWN,1,0,10,10,0,100,100);
        c.finger(7,MOVE,1,40,30,10,0,300,100);
        c.finger(7,MOVE,1,60,40,10,0,400,100);
        c.finger(7,UP,1,80,45,10,0,450,100);
        expect("1:100:100","2:272:1","1:300:100","1:400:100","1:450:100","2:272:0");

        for (int duration : new int[]{150,500}) {
            c.finger(7,DOWN,1,0,10,10,0,100,100);
            c.finger(7,DOWN,2,30,60,10,100,100,100);
            c.finger(7,UP,2,90,60,10,100,100,100);
            c.remainingFinger(7,10,10);
            expect("1:100:100");
            c.finger(7,UP,1,duration,10,10,0,100,100);
            if (duration==150) expect("2:273:1","2:273:0"); else expect();
        }

        c.finger(7,DOWN,1,0,10,10,0,100,100);
        c.finger(7,DOWN,2,30,60,10,100,100,100);
        c.finger(7,UP,2,90,60,10,100,100,100);
        c.remainingFinger(7,10,10);
        c.finger(7,MOVE,1,120,45,10,0,450,100);
        c.finger(7,UP,1,150,10,10,0,100,100);
        expect("1:100:100");

        c.finger(7,DOWN,1,0,10,10,0,100,100);
        c.finger(7,DOWN,2,30,60,10,100,100,100);
        c.finger(7,UP,2,90,60,10,100,100,100);
        c.remainingFinger(7,10,10);
        c.finger(7,MOVE,1,120,10,40,0,100,400);
        c.finger(7,UP,1,150,10,10,0,100,100);
        expect("1:100:100");

        c.buttons(8,1);
        c.finger(7,DOWN,1,0,10,10,0,100,100);
        c.finger(7,DOWN,2,30,60,10,100,100,100);
        c.finger(7,MOVE,2,60,60,42,100,100,420);
        c.finger(7,UP,2,90,60,42,100,100,420);
        c.finger(7,MOVE,1,120,10,80,0,100,800);
        c.finger(7,UP,1,150,10,80,0,100,800);
        expect("2:272:1","1:100:100","4:0:-120");
        c.buttons(8,0);
        expect("2:272:0");

        c.key(8,Controls.CTRL,true);
        c.finger(7,DOWN,1,0,10,10,0,100,100);
        c.finger(7,DOWN,2,30,60,10,100,100,100);
        c.finger(7,MOVE,2,60,60,10,140,100,100);
        c.finger(7,MOVE,2,80,60,10,100,100,100);
        c.finger(7,UP,2,90,60,10,100,100,100);
        c.finger(7,UP,1,120,10,10,0,100,100);
        expect("3:29:1","1:100:100","3:42:1","3:13:1","3:13:0","3:42:0","3:12:1","3:12:0");
        c.key(8,Controls.CTRL,false);
        expect("3:29:0");

        for (int direction : new int[]{-1,1}) {
            c.finger(7,DOWN,1,0,10,10,0,100,100);
            c.finger(7,DOWN,2,30,60,10,100,100,100);
            c.finger(7,DOWN,3,50,110,10,0,100,100);
            c.finger(7,MOVE,3,100,110+direction*80,10,0,100,100);
            c.finger(7,MOVE,3,140,110+direction*100,10,0,100,100);
            c.finger(7,UP,3,160,110,10,0,100,100);
            c.finger(7,UP,2,180,60,10,100,100,100);
            c.finger(7,UP,1,200,10,10,0,100,100);
            int code=direction>0 ? 104 : 109;
            expect("1:100:100","3:29:1","3:125:1","3:"+code+":1","3:"+code+":0","3:29:0","3:125:0");
        }
        c.finger(7,DOWN,1,0,10,10,0,100,100);
        c.finger(7,DOWN,2,30,60,10,100,100,100);
        c.finger(7,UP,2,90,60,10,100,100,100);
        c.cancelPointers();
        c.finger(7,UP,1,120,10,10,0,100,100);
        expect("1:100:100","12:0:0");
    }

    public static void main(String[] args) {
        Controls c = new Controls((kind,a,b) -> log.add(kind+":"+a+":"+b));
        c.key(1,29,true);
        c.chord(2,30,true,6);
        c.chord(2,30,true,6);
        c.chord(2,31,true,6);
        c.chord(2,30,false,0);
        c.remove(2);
        c.key(1,29,false);
        expect("3:29:1","3:56:1","3:30:1","3:31:1","3:30:0","3:31:0","3:56:0","12:0:0","3:29:0");
        c.chord(1,2,true,9);
        c.reset();
        c.chord(1,2,false,0);
        c.chord(1,2,true,0);
        c.chord(1,2,false,0);
        expect("3:42:1","3:125:1","3:2:1","5:0:0","3:2:1","3:2:0");
        c.key(1,29,true);
        c.key(1,29,true);
        c.key(2,29,true);
        c.buttons(2,3);
        c.buttons(3,1);
        c.cancelPointer(2);
        c.remove(2);
        expect("3:29:1", "2:272:1", "2:273:1", "2:273:0", "12:0:0", "12:0:0");
        c.key(1,29,false);
        c.cancelPointers();
        expect("3:29:0", "2:272:0", "12:0:0");
        c.stick(8,-.8f,0);
        c.stick(8,-.33f,0);
        c.key(9,105,true);
        c.remove(8);
        c.key(9,105,false);
        expect("3:105:1", "12:0:0", "3:105:0");
        c.stick(10,1,0);
        c.reset();
        c.stick(10,1,0);
        c.clear();
        c.stick(10,1,0);
        c.stick(10,.2f,0);
        expect("3:106:1", "5:0:0", "3:106:1", "3:106:1", "3:106:0");
        c.scroll(4,1,-1);
        c.scroll(4,.003,0);
        c.scroll(5,.003,0);
        c.scroll(4,.003,0);
        expect("4:0:-120", "4:1:-120", "4:0:-1");
        c.cancelPointer(5);
        c.scroll(5,.003,Double.NaN);
        c.remove(5);
        c.scroll(5,.003,0);
        c.cancelPointers();
        c.scroll(5,.003,0);
        c.reset();
        c.scroll(5,.003,0);
        expect("12:0:0", "12:0:0", "12:0:0", "5:0:0");
        gestures(c);
        System.out.println("Keyboard, high-resolution wheel, gamepad ownership, hysteresis, reset and gestures passed");
    }
}
