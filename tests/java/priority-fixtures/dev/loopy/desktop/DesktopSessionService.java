package dev.loopy.desktop;
public final class DesktopSessionService {
    public static DesktopSessionService session;
    public static DesktopSessionService current() { return session; }
    public boolean running() { return true; }
    public DisplayProfile profile() { return DisplayProfile.DESKTOP; }
}
