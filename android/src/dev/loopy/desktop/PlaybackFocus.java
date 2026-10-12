package dev.loopy.desktop;

/** A continuous Linux stream cannot steal focus back after Android takes it. */
final class PlaybackFocus {
    private boolean held, allowed, blocked, transientLoss, permanentLoss;
    private float volume = 1f;
    synchronized boolean mayRequest() { return !held && !blocked; }
    synchronized boolean mayPlay() { return allowed; }
    synchronized boolean waitingForGain() { return transientLoss; }
    synchronized float volume() { return volume; }
    synchronized void requested(boolean granted) { held = allowed = granted; blocked = !granted; }
    synchronized void gained(boolean duck) { if (permanentLoss) return; held = allowed = true; blocked = transientLoss = false; volume = duck ? .2f : 1f; }
    synchronized void lost(boolean permanent) { allowed = false; held = !permanent; blocked = permanentLoss = permanent; transientLoss = !permanent; }
    synchronized void idle() { held = allowed = transientLoss = false; blocked = permanentLoss; volume = 1f; }
    synchronized void userResume() { permanentLoss = false; idle(); }
}
