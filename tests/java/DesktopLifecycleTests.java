package dev.loopy.desktop;

public final class DesktopLifecycleTests {
    public static void main(String[] args) {
        DesktopLifecyclePolicy policy = new DesktopLifecyclePolicy();
        require(policy.canEnterFullscreen(true, false, false, true, "old", "old", true), "ready live session cannot enter fullscreen");
        require(!policy.canEnterFullscreen(false, true, true, true, "old", "old", true), "stale ready marker hid controls during guest cleanup");
        require(!DesktopLifecyclePolicy.recoveryNeeded(false, true, true), "queued explicit restart was treated as a finished failure");
        require(DesktopLifecyclePolicy.recoveryNeeded(false, true, false), "finished guest did not require explicit recovery");
        require(!policy.canEnterFullscreen(true, false, false, true, "old", "new", true), "old token authorized new session fullscreen");
        require(policy.canEnterFullscreen(true, false, false, true, "new", "new", true), "queued restart cannot enter when new session becomes ready");
        require(policy.observeSurfaceFailure(true, false, false,
            "running: output=headless surfaceError= clipboard= disconnect= renderer=headless").isEmpty(), "intentional detach requires an error retry");
        require(policy.mayAttach(), "intentional Surface replacement was blocked");
        require(policy.observeSurfaceFailure(true, false, true,
            "running: output=attached surfaceError= clipboard= renderer=cpu reason=EGL denied").isEmpty(), "successful CPU fallback was blocked");
        String error = policy.observeSurfaceFailure(true, false, false,
            "running: output=headless surfaceError=ANativeWindow_lock: -19 clipboard=private disconnect= renderer=headless");
        require(error.equals("ANativeWindow_lock: -19"), "presentation error was lost or exposed unrelated diagnostics");
        require(!policy.mayAttach(), "failed Surface kept automatically retrying");
        require(!policy.canEnterFullscreen(true, false, false, true, "new", "new", true), "presentation error retained hidden controls");
        require(!policy.observeSurfaceFailure(true, false, false,
            "running: output=headless surfaceError=ANativeWindow_lock: -19 clipboard=private").isEmpty(), "failure did not remain recoverable");
        policy.retryPresentation();
        require(policy.mayAttach(), "explicit desktop retry cannot reattach");
        require(policy.canEnterFullscreen(true, false, false, true, "new", "new", true), "explicit presentation retry did not restore fullscreen");
        require(policy.observeSurfaceFailure(false, true, false,
            "running: output=headless surfaceError=old error clipboard=").isEmpty(), "stopping guest acquired a presentation retry block");
        System.out.println("PASS lifecycle: stale markers, queued recovery, Surface failure, and explicit retry");
    }
    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
