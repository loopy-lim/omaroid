package dev.loopy.desktop;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import dev.loopy.desktop.AndroidInsideProtocol.Stamp;
import dev.loopy.desktop.AndroidInsideProtocol.Target;
import dev.loopy.desktop.AndroidInsideTargetGuard.Descriptor;
import dev.loopy.desktop.AndroidInsideTargetGuard.TaskRecord;

/** One shell generation's task ownership. No Android/peer callbacks execute under the registry mutex. */
public final class AndroidInsideTaskGroup {
    public interface Owned { boolean permits(Descriptor target, TaskRecord actual) throws Exception; }
    private static final int OPENING = 1, ACTIVE = 2, RETIRING = 3, FINISHED = 4;
    private final Object lock = new Object();
    private final String session;
    private final long generation;
    private final Map<Integer, Scope> scopes = new HashMap<>();
    private final Set<Reservation> entries = new HashSet<>();
    private boolean failed;
    private static final class Scope {
        long epoch;
        int retiring;
        Reservation opening;
        final Set<Reservation> entries = new HashSet<>();
    }
    public AndroidInsideTaskGroup(String session, long generation) {
        new Stamp(session, "00000000000000000000000000000000", generation);
        this.session = session; this.generation = generation;
    }
    /** Busy is an immediate refusal; other actors never wait for launch or retirement under a global lock. */
    public Reservation begin(Stamp stamp, Target target) {
        synchronized (lock) {
            require(!failed && stamp != null && target != null && session.equals(stamp.session)
                && generation == stamp.generation && entries.size() < 8);
            for (Reservation entry : entries) require(!entry.stamp.window.equals(stamp.window));
            Scope scope = scopes.get(target.uid);
            if (scope == null) { scope = new Scope(); scopes.put(target.uid, scope); }
            require(scope.opening == null && scope.retiring == 0);
            Reservation entry = new Reservation(stamp, target, scope);
            entries.add(entry); scope.entries.add(entry); scope.opening = entry; return entry;
        }
    }
    public final class Reservation implements AndroidInsideTargetGuard.SharedTasks {
        private final Stamp stamp;
        private final Target target;
        private final Scope scope;
        private final long epoch;
        private int state = OPENING;
        private Owned owned;
        private Reservation(Stamp stamp, Target target, Scope scope) {
            this.stamp = stamp; this.target = target; this.scope = scope; epoch = scope.epoch;
        }
        private void usable() {
            require(!failed && entries.contains(this) && (state == OPENING || state == ACTIVE));
            if (state == OPENING) require(scope.opening == this && scope.retiring == 0 && epoch == scope.epoch);
        }
        public void check() { synchronized (lock) { usable(); } }
        /** Shell calls only after its new task is independently claimed and observed. */
        public void publish(Owned proof) {
            synchronized (lock) {
                usable(); require(state == OPENING && proof != null);
                owned = proof; state = ACTIVE; scope.opening = null;
            }
        }
        public boolean permits(Descriptor descriptor, TaskRecord actual) {
            List<Reservation> owners = new ArrayList<>(); List<Owned> proofs = new ArrayList<>();
            synchronized (lock) {
                usable(); require(state == OPENING);
                for (Reservation entry : scope.entries) {
                    if (entry != this && entry.state == ACTIVE && entry.owned != null) {
                        owners.add(entry); proofs.add(entry.owned);
                    }
                }
            }
            for (int i = 0; i < proofs.size(); i++) {
                boolean permitted;
                try { permitted = proofs.get(i).permits(descriptor, actual); }
                catch (Exception unavailable) { throw new IllegalStateException("inside-task-owner-unavailable"); }
                synchronized (lock) {
                    usable(); Reservation owner = owners.get(i);
                    require(owner.state == ACTIVE && owner.owned == proofs.get(i) && entries.contains(owner));
                    if (permitted) return true;
                }
            }
            synchronized (lock) { usable(); return false; }
        }
        /** Unpublish immediately; retain a tombstone through targeted input/task/display/focus/FD cleanup. */
        public void retire() {
            synchronized (lock) {
                if (state == RETIRING || state == FINISHED) return;
                require(entries.contains(this)); state = RETIRING; owned = null; scope.retiring++;
                if (scope.opening == this) scope.opening = null;
                if (scope.epoch == Long.MAX_VALUE) failed = true; else scope.epoch++;
            }
        }
        /** Trusted shell proof only. A failed retirement never makes its budget or scope reusable. */
        public void finish(boolean clean) {
            synchronized (lock) {
                if (state == FINISHED) return;
                require(state == RETIRING && entries.contains(this));
                if (!clean) { failed = true; return; }
                state = FINISHED; entries.remove(this); scope.entries.remove(this); scope.retiring--;
                if (scope.entries.isEmpty()) scopes.remove(target.uid);
            }
        }
    }
    private static void require(boolean value) { if (!value) throw new IllegalStateException("inside-task-group-unavailable"); }
}
