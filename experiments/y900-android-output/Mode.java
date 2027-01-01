package org.omaroid.surface;

enum Mode {
    ECO("균형",1920,1280,60), BALANCED("고성능",1920,1280,120),
    DETAIL("고화질",2544,1696,60), SAVER("절전",1440,960,60),
    GAME("게임",1920,1280,144), QUALITY("16:10",2560,1600,120),
    UHD("UHD",3840,2160,60), NATIVE("원본",3840,2560,60);

    final int width, height, hz;
    private final String label;
    Mode(String label, int w, int h, int rate) { this.label = label; width = w; height = h; hz = rate; }
    static Mode saved(String name) {
        for (Mode value:values()) if (value.name().equals(name)) return value;
        return ECO;
    }
    Host start(int instance, int uid, Runnable ended) {
        return new Host(instance, uid, width, height, hz * 1000, ended);
    }
    Mode next() { return values()[(ordinal()+1) % values().length]; }
    @Override public String toString() { return label+" · "+width+"×"+height+" · "+hz+" Hz"; }
}
