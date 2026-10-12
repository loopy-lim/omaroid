package dev.loopy.desktop;
public final class DesktopSurface {
    public int inputReleases;
    public int deviceReleases;
    public boolean pointerCaptured;
    public void releaseInput() { inputReleases++; }
    public void releaseDevice(int id) { deviceReleases++; }
    public boolean hasPointerCapture() { return pointerCaptured; }
}
