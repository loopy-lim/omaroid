package dev.loopy.desktop;

import android.os.FileObserver;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/** One Android inotify watch per directory, shared by independent IPC consumers. */
final class DirectoryEvents {
    private static final Map<String, Watch> WATCHES = new HashMap<>();

    static Subscription observe(File directory, Consumer<String> listener) {
        String path = directory.getAbsoluteFile().toPath().normalize().toString();
        synchronized (WATCHES) {
            Watch watch = WATCHES.get(path);
            boolean created = watch == null;
            if (created) { watch = new Watch(path); WATCHES.put(path, watch); }
            Subscription subscription = new Subscription(watch, listener);
            watch.listeners.add(subscription);
            if (created) watch.observer.startWatching();
            return subscription;
        }
    }

    static final class Subscription implements AutoCloseable {
        private final Watch watch;
        private final Consumer<String> listener;
        private volatile boolean closed;

        private Subscription(Watch watch, Consumer<String> listener) {
            this.watch = watch; this.listener = listener;
        }

        @Override public void close() {
            synchronized (WATCHES) {
                if (closed) return;
                closed = true;
                watch.listeners.remove(this);
                if (watch.listeners.isEmpty()) {
                    watch.observer.stopWatching();
                    WATCHES.remove(watch.path);
                }
            }
        }
    }

    private static final class Watch {
        final String path;
        final ArrayList<Subscription> listeners = new ArrayList<>();
        final FileObserver observer;

        Watch(String path) {
            this.path = path;
            observer = new FileObserver(path, FileObserver.MOVED_TO) {
                @Override public void onEvent(int event, String name) {
                    if ((event & FileObserver.MOVED_TO) == 0 || name == null) return;
                    ArrayList<Subscription> current;
                    synchronized (WATCHES) { current = new ArrayList<>(listeners); }
                    for (Subscription subscription : current)
                        if (!subscription.closed) subscription.listener.accept(name);
                }
            };
        }
    }

    private DirectoryEvents() { }
}
