package org.omaroid.surface;

enum Mode {
    BALANCED(1920,1280,120), GAME(1920,1280,144), QUALITY(2560,1600,120),
    UHD(3840,2160,60), NATIVE(3840,2560,60), ECO(1920,1280,60);

    final int width, height, hz;
    Mode(int w, int h, int rate) { width = w; height = h; hz = rate; }
    Host start(int instance, int uid, Runnable ended) {
        return new Host(instance, uid, width, height, hz * 1000, ended);
    }
    Mode next() { return values()[(ordinal()+1) % values().length]; }
    @Override public String toString() { return name()+" · "+width+"×"+height+" · "+hz+" Hz"; }
}
