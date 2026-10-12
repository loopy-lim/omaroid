package dev.loopy.desktop;

import android.os.Looper;
import android.os.SystemClock;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** Test-only observation of actual evdev delivery, preserving the real output. */
final class KeyboardDeliveryProbe implements AutoCloseable {
    private final MainActivity activity;
    private final JSONArray events = new JSONArray();
    private KeyboardRouter keyboard;
    private Field outputField;
    private KeyboardRouter.Output original;
    private KeyboardRouter.Output observed;
    private boolean closed;

    KeyboardDeliveryProbe(MainActivity activity) throws Exception {
        this.activity = activity;
        onMain(() -> {
            TerminalInput input = (TerminalInput) field(MainActivity.class, "input").get(activity);
            keyboard = (KeyboardRouter) field(TerminalInput.class, "keyboard").get(input);
            outputField = field(KeyboardRouter.class, "output");
            original = (KeyboardRouter.Output) outputField.get(keyboard);
            observed = new KeyboardRouter.Output() {
                @Override public void key(int code, boolean pressed) {
                    original.key(code, pressed);
                    JSONObject event = new JSONObject();
                    try {
                        event.put("code", code).put("pressed", pressed)
                            .put("uptimeMillis", SystemClock.uptimeMillis());
                        synchronized (events) { events.put(event); }
                    } catch (org.json.JSONException impossible) {
                        throw new AssertionError(impossible);
                    }
                }
                @Override public void shortcut(KeyboardRouter.Shortcut action) {
                    original.shortcut(action);
                }
            };
            outputField.set(keyboard, observed);
            return null;
        });
    }

    JSONObject snapshot() throws Exception {
        return onMain(() -> {
            JSONArray recorded;
            synchronized (events) { recorded = new JSONArray(events.toString()); }
            Map<?, ?> held = (Map<?, ?>) field(KeyboardRouter.class, "held").get(keyboard);
            Map<?, ?> counts = (Map<?, ?>) field(KeyboardRouter.class, "counts").get(keyboard);
            JSONArray heldKeys = new JSONArray();
            TreeMap<Long, Integer> orderedHeld = new TreeMap<>();
            for (Map.Entry<?, ?> entry : held.entrySet())
                orderedHeld.put((Long) entry.getKey(), (Integer) entry.getValue());
            for (Map.Entry<Long, Integer> entry : orderedHeld.entrySet()) {
                long id = entry.getKey();
                heldKeys.put(new JSONObject().put("deviceId", (int) (id >> 32))
                    .put("androidCode", (int) id).put("evdevCode", entry.getValue()));
            }
            JSONObject heldCounts = new JSONObject();
            TreeMap<Integer, Integer> orderedCounts = new TreeMap<>();
            for (Map.Entry<?, ?> entry : counts.entrySet())
                orderedCounts.put((Integer) entry.getKey(), (Integer) entry.getValue());
            for (Map.Entry<Integer, Integer> entry : orderedCounts.entrySet())
                heldCounts.put(Integer.toString(entry.getKey()), entry.getValue());
            return new JSONObject().put("events", recorded).put("held", heldKeys)
                .put("counts", heldCounts).put("closed", closed);
        });
    }

    @Override public void close() throws Exception {
        onMain(() -> {
            if (!closed) {
                if (outputField.get(keyboard) == observed) outputField.set(keyboard, original);
                closed = true;
            }
            return null;
        });
    }

    private static Field field(Class<?> owner, String name) throws Exception {
        Field result = owner.getDeclaredField(name);
        result.setAccessible(true);
        return result;
    }

    private <T> T onMain(Callable<T> action) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return action.call();
        FutureTask<T> task = new FutureTask<>(action);
        activity.runOnUiThread(task);
        try {
            return task.get(5, TimeUnit.SECONDS);
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new AssertionError(cause);
        } catch (Exception failure) {
            task.cancel(false);
            throw failure;
        }
    }
}
