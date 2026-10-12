package dev.loopy.desktop;

import android.content.Context;
import android.view.SurfaceView;
import android.view.View;

/** Exercises production callbacks; holder delivery and UI queue are Android boundaries only. */
public final class DesktopSurfaceGeometryTests {
    private static void require(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
    }
    private static final class Fixture implements DesktopSurface.Listener {
        final Context context = new Context();
        final DesktopSessionService service = new DesktopSessionService();
        final TerminalInput input = new TerminalInput();
        final DesktopSurface surface = new DesktopSurface(context, this);
        final DesktopLifecyclePolicy lifecycle = new DesktopLifecyclePolicy();
        int available, lost;
        boolean attachOnAvailable;
        Fixture() { surface.connect(service); surface.setInput(input); }
        SurfaceView.Holder holder() { return surface.fixtureHolder; }
        void measured(int width, int height) { surface.fixtureLayout(width, height); }
        void actual(int width, int height) { holder().deliver(width, height); }
        void settled() { measured(3200, 2000); actual(1920, 1200); }
        @Override public void available() {
            available++;
            if (attachOnAvailable && lifecycle.mayAttach()) surface.startHost();
        }
        @Override public void lost() { lost++; }
    }
    private static void sameFit() {
        Fixture f = new Fixture(); f.settled();
        int fixed = f.holder().fixedRequests;
        f.measured(3201, 2000);
        require(f.input.viewW == 3201 && f.input.viewH == 2000,
            "same-fit view change retained previous physical coordinate transform");
        require(f.input.bufferW == 1920 && f.input.bufferH == 1200, "same-fit input buffer changed");
        require(f.holder().fixedRequests == fixed, "same-fit view unnecessarily resized the holder");
    }
    private static void lateHolder() {
        Fixture f = new Fixture(); f.measured(3200, 1800); f.actual(1920, 1080);
        f.measured(3200, 2000); f.actual(1920, 1080);
        require(!f.surface.startHost(), "late old holder attached before current View buffer was ready");
        f.surface.onWindowFocusChanged(true); f.surface.fixtureDrain();
        require(f.holder().requestedW == 1920 && f.holder().requestedH == 1200,
            "late holder callback replaced latest View target");
        f.actual(1920, 1200);
        require(f.surface.startHost(), "latest matching holder was not attachable");
        require(f.service.lastW == 1920 && f.service.lastH == 1200, "attach used old cached extent");
    }
    private static void attachFence() {
        Fixture f = new Fixture(); f.measured(3200, 2000); f.actual(1920, 1080);
        require(!f.surface.startHost() && f.service.attaches == 0, "unsettled holder attached");
        f.actual(1920, 1200); f.holder().surface.valid = false;
        require(!f.surface.startHost() && f.service.attaches == 0, "invalid holder attached");
        f.holder().surface.valid = true;
        require(f.surface.startHost() && f.service.attaches == 1, "valid matching holder denied");
    }
    private static void resumeRetire() {
        Fixture f = new Fixture(); f.settled(); require(f.surface.startHost(), "initial attach");
        f.actual(1920, 1080); // Android callback from temporary bars geometry.
        f.surface.onWindowFocusChanged(true); f.surface.onWindowFocusChanged(true);
        require(f.surface.queued.size() == 1, "resume geometry sync was missing or not coalesced");
        Runnable dequeued = f.surface.queued.remove(0); // Removal cannot revoke work already dispatched by Android.
        int requests = f.holder().fixedRequests, callbacks = f.available;
        f.surface.stopHost(); dequeued.run(); f.surface.fixtureDrain();
        require(f.holder().fixedRequests == requests && f.available == callbacks && f.service.token == 0,
            "retired resume work changed geometry or reattached after stop");
        f.surface.onWindowFocusChanged(true); f.surface.fixtureDrain();
        require(f.holder().requestedH == 1200, "new focused recovery lost latest View extent");
    }
    private static void recreate() {
        Fixture f = new Fixture(); f.settled(); f.attachOnAvailable = true;
        require(f.surface.startHost(), "initial attach"); long old = f.service.token;
        f.surface.onWindowFocusChanged(true); f.holder().destroy();
        f.surface.fixtureDrain();
        require(f.service.token == 0 && f.lost == 1, "destroy did not retire attachment");
        f.holder().recreate(1920, 1200);
        require(f.service.token != 0 && f.service.token != old && f.service.attaches == 2,
            "same-size recreation reused old attachment or attached twice");
        f.service.detach(old);
        require(f.service.token != 0, "late old token detach retired new Surface");
    }
    private static void chromeInsets() {
        android.app.Activity activity = new android.app.Activity();
        View controls = new View(activity), status = new View(activity), menu = new View(activity);
        DesktopChrome chrome = new DesktopChrome(activity, controls, status, menu);
        chrome.fullscreen(true);
        int requests = activity.window.decor.insetRequests;
        chrome.restoreOnFocus();
        require(activity.window.decor.insetRequests > requests, "fullscreen focus restored bars without redispatching insets");
        require(activity.ime.hides == 0, "focus geometry recovery hid IME");
        chrome.fullscreen(false); int hides = activity.window.insets.hideCalls;
        chrome.restoreOnFocus();
        require(activity.window.insets.hideCalls == hides && controls.visibility == View.VISIBLE,
            "geometry recovery entered fullscreen from explicit controls");
    }
    private static void rotationIme() {
        Fixture f = new Fixture(); f.settled(); f.measured(2000, 3200);
        require(!f.surface.startHost(), "background rotation attached landscape holder");
        f.actual(1200, 1920); require(f.surface.startHost(), "rotated holder not attached");
        f.surface.stopHost(); f.measured(3200, 1600); f.actual(1920, 960);
        require(f.surface.startHost(), "visible IME extent not attached");
        f.surface.stopHost(); f.measured(3200, 2000);
        require(!f.surface.startHost(), "IME dismissal attached previous short extent");
        f.actual(1920, 1200); require(f.surface.startHost(), "IME dismissal did not restore actual buffer");
        require(f.context.ime.hides == 0, "geometry synchronization forced IME hide");
    }
    private static void failureLatch() {
        Fixture f = new Fixture(); f.settled();
        f.lifecycle.observeSurfaceFailure(true, false, false,
            "running: output=headless surfaceError=abandoned clipboard=0");
        require(!f.lifecycle.mayAttach(), "fixture did not latch presentation failure");
        f.attachOnAvailable = true; f.surface.onWindowFocusChanged(true); f.surface.fixtureDrain();
        f.actual(1920, 1200);
        require(!f.lifecycle.mayAttach() && f.service.attaches == 0,
            "geometry recovery bypassed explicit presentation retry");
    }
    public static void main(String[] args) {
        switch (args[0]) {
            case "same-fit": sameFit(); break;
            case "late-holder": lateHolder(); break;
            case "attach-fence": attachFence(); break;
            case "resume-retire": resumeRetire(); break;
            case "recreate": recreate(); break;
            case "chrome-insets": chromeInsets(); break;
            case "rotation-ime": rotationIme(); break;
            case "failure-latch": failureLatch(); break;
            default: throw new AssertionError("unknown test");
        }
        System.out.println("PASS " + args[0]);
    }
}
