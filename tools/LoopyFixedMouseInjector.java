import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.MotionEvent;
import java.lang.reflect.Method;

/** Public fixed diagnostic. ROOT must verify its live, focused nonce window first. */
public final class LoopyFixedMouseInjector {
    private final Object manager;
    private final Method inject;
    private final Method actionButton;
    private final int device;
    private final long deadline;
    private boolean held;
    private long down;
    private int accepted;

    private LoopyFixedMouseInjector(long deadline) throws Exception {
        this.deadline = deadline;
        int chosen = Integer.MIN_VALUE;
        for (int candidate : new int[] {0, KeyCharacterMap.VIRTUAL_KEYBOARD}) {
            if (virtual(candidate)) { chosen = candidate; break; }
        }
        check(chosen == 0 || chosen == KeyCharacterMap.VIRTUAL_KEYBOARD);
        device = chosen;
        Class<?> type = Class.forName("android.hardware.input.InputManagerGlobal");
        manager = type.getMethod("getInstance").invoke(null);
        inject = type.getMethod("injectInputEvent", InputEvent.class, int.class);
        actionButton = MotionEvent.class.getMethod("setActionButton", int.class);
    }

    private static boolean virtual(int id) {
        InputDevice value = InputDevice.getDevice(id);
        return value != null && value.getId() == id && value.isVirtual();
    }

    private static void check(boolean value) {
        if (!value) throw new IllegalStateException("fixed-mouse-boundary");
    }

    private void event(int action, int buttons, float dx, float dy) throws Exception {
        MotionEvent.PointerProperties properties = new MotionEvent.PointerProperties();
        properties.id = 0; properties.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords coordinates = new MotionEvent.PointerCoords();
        // Captured mouse implementations use X/Y or relative axes; provide both.
        coordinates.x = dx; coordinates.y = dy; coordinates.pressure = buttons == 0 ? 0 : 1;
        coordinates.size = 1;
        coordinates.setAxisValue(MotionEvent.AXIS_RELATIVE_X, dx);
        coordinates.setAxisValue(MotionEvent.AXIS_RELATIVE_Y, dy);
        long now = SystemClock.uptimeMillis();
        MotionEvent motion = MotionEvent.obtain(down == 0 ? now : down, now, action, 1,
            new MotionEvent.PointerProperties[] {properties}, new MotionEvent.PointerCoords[] {coordinates},
            0, buttons, 1, 1, device, 0, InputDevice.SOURCE_MOUSE_RELATIVE, 0);
        try {
            check(motion.getDeviceId() == device && motion.getSource() == InputDevice.SOURCE_MOUSE_RELATIVE
                && motion.getButtonState() == buttons);
            if (action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE)
                actionButton.invoke(motion, MotionEvent.BUTTON_PRIMARY);
            // ASYNC avoids the framework's potentially long WAIT_FOR_FINISH timeout.
            check(Boolean.TRUE.equals(inject.invoke(manager, motion, 0)));
            accepted++;
        } finally { motion.recycle(); }
    }

    private void release() throws Exception {
        if (!held) return;
        boolean release = false, up = false;
        try { event(MotionEvent.ACTION_BUTTON_RELEASE, 0, 0, 0); release = true; }
        finally {
            try { event(MotionEvent.ACTION_UP, 0, 0, 0); up = true; }
            finally { if (up) held = false; }
        }
        check(release && up);
    }

    private void run() throws Exception {
        try {
            for (int index = 0; index < 12; index++) {
                check(SystemClock.uptimeMillis() < deadline && virtual(device));
                event(MotionEvent.ACTION_MOVE, 0, 2, 1);
                SystemClock.sleep(20);
                check(SystemClock.uptimeMillis() < deadline);
                down = SystemClock.uptimeMillis(); held = true;
                event(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, 0, 0);
                event(MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.BUTTON_PRIMARY, 0, 0);
                release();
                event(MotionEvent.ACTION_MOVE, 0, -2, -1);
                SystemClock.sleep(40);
            }
            check(!held && accepted == 72 && SystemClock.uptimeMillis() < deadline);
        } finally { release(); }
    }

    public static void main(String[] args) {
        try {
            check(args.length == 2 && "--nonce".equals(args[0]) && args[1].matches("[0-9a-f]{32}")
                && android.os.Process.myUid() == 2000);
            final long start = SystemClock.uptimeMillis();
            Thread watchdog = new Thread(() -> {
                SystemClock.sleep(2500);
                System.out.println("{\"status\":\"TIMEOUT\",\"physical\":false,\"balanced\":false}");
                Runtime.getRuntime().halt(2);
            }, "fixed-mouse-deadline");
            watchdog.setDaemon(true); watchdog.start();
            LoopyFixedMouseInjector fixture = new LoopyFixedMouseInjector(start + 2000);
            fixture.run();
            System.out.println("{\"status\":\"INJECTED\",\"nonce\":\"" + args[1]
                + "\",\"acceptedEvents\":72,\"buttonPairs\":12,\"motionEvents\":24,\"virtualDeviceId\":"
                + fixture.device + ",\"physical\":false,\"balanced\":true,\"deliveryVerified\":false}");
        } catch (Throwable failure) {
            System.out.println("{\"status\":\"FAILED\",\"physical\":false,\"deliveryVerified\":false}");
            System.exit(1);
        }
    }
}
