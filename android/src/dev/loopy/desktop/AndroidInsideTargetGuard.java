package dev.loopy.desktop;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Refuse task-reusing launches before Android calls. Caller supplies actual PM/task observations. */
public final class AndroidInsideTargetGuard {
    public static final int MAX_TASKS = 256, QUERY_LIMIT = MAX_TASKS + 1;
    /** Server-owned live leases only; this interface is never supplied by client protocol fields. */
    public interface SharedTasks { void check(); boolean permits(Descriptor target, TaskRecord actual); }
    public static final SharedTasks NONE = new SharedTasks() {
        public void check() { }
        public boolean permits(Descriptor target, TaskRecord actual) { return false; }
    };
    private static final int REPARENT_OR_RELINQUISH = 0x0040 | 0x1000;
    public enum Reason {
        TARGET_UNSUPPORTED, TARGET_CHANGED, SNAPSHOT_UNAVAILABLE, TASK_CONFLICT,
        LAUNCH_UNCONFIRMED, PRIOR_TASK, TASK_CHANGED
    }
    public static final class Refused extends IllegalStateException {
        public final Reason reason;
        private Refused(Reason reason) { super(reason.name()); this.reason = reason; }
    }
    /** Actual PM metadata. Java class names may differ from the owning APK package. */
    public static final class Activity {
        public final String component, packageName, sourceDir, permission, targetActivity;
        public final int uid, launchMode, documentLaunchMode, flags;
        public final boolean exported, enabled, applicationEnabled;
        public Activity(String component, String packageName, String sourceDir, int uid,
                int launchMode, int documentLaunchMode, String targetActivity, int flags,
                boolean exported, boolean enabled, boolean applicationEnabled, String permission) {
            this.component = component; this.packageName = packageName; this.sourceDir = sourceDir;
            this.uid = uid; this.launchMode = launchMode; this.documentLaunchMode = documentLaunchMode;
            this.targetActivity = targetActivity; this.flags = flags; this.exported = exported;
            this.enabled = enabled; this.applicationEnabled = applicationEnabled; this.permission = permission;
        }
        private boolean valid() {
            return component(component) && packageOf(component).equals(packageName)
                && sourceDir != null && sourceDir.length() <= 4096 && uid > 0 && uid < 100000 && uid != 2000;
        }
        private boolean same(Activity other) {
            return other != null && java.util.Objects.equals(component, other.component)
                && java.util.Objects.equals(packageName, other.packageName)
                && java.util.Objects.equals(sourceDir, other.sourceDir)
                && java.util.Objects.equals(permission, other.permission)
                && java.util.Objects.equals(targetActivity, other.targetActivity)
                && uid == other.uid && launchMode == other.launchMode
                && documentLaunchMode == other.documentLaunchMode && flags == other.flags
                && exported == other.exported && enabled == other.enabled && applicationEnabled == other.applicationEnabled;
        }
    }
    public static final class Descriptor {
        public final String component, targetActivity;
        public final int uid, launchMode, documentLaunchMode, flags;
        private final Activity launcher, actual;
        public Descriptor(String component, int uid, int launchMode, int documentLaunchMode,
                String targetActivity, int flags) {
            this(new Activity(component, component(component) ? packageOf(component) : null, "", uid,
                launchMode, documentLaunchMode, targetActivity, flags, true, true, true, null), null);
        }
        public Descriptor(Activity launcher, Activity actual) {
            this.launcher = launcher; this.actual = actual == null && launcher != null
                && launcher.targetActivity == null ? launcher : actual;
            component = launcher == null ? null : launcher.component; uid = launcher == null ? 0 : launcher.uid;
            launchMode = launcher == null ? -1 : launcher.launchMode;
            documentLaunchMode = launcher == null ? -1 : launcher.documentLaunchMode;
            targetActivity = launcher == null ? null : launcher.targetActivity; flags = launcher == null ? 0 : launcher.flags;
        }
        private boolean same(Descriptor other) {
            return other != null && launcher.same(other.launcher) && actual.same(other.actual);
        }
    }
    /** No titles, task contents, intent extras, accounts or pixel data. */
    public static final class TaskRecord {
        public final int taskId, displayId, effectiveUid;
        public final String baseComponent, topComponent, realComponent, originalComponent;
        public TaskRecord(int taskId, int displayId, int effectiveUid, String baseComponent, String topComponent) {
            this(taskId, displayId, effectiveUid, baseComponent, topComponent, null, null);
        }
        public TaskRecord(int taskId, int displayId, int effectiveUid, String baseComponent, String topComponent,
                String realComponent, String originalComponent) {
            this.taskId = taskId; this.displayId = displayId; this.effectiveUid = effectiveUid;
            this.baseComponent = baseComponent; this.topComponent = topComponent;
            this.realComponent = realComponent; this.originalComponent = originalComponent;
        }
        private boolean valid() {
            return taskId > 0 && displayId >= 0 && effectiveUid > 0 && component(baseComponent)
                && (topComponent == null || component(topComponent))
                && (realComponent == null || component(realComponent))
                && (originalComponent == null || component(originalComponent));
        }
    }
    /** authorized means the actual shell has full task-observation permission; never a client claim. */
    public static final class Snapshot {
        public final boolean authorized;
        public final int queryLimit;
        private final List<TaskRecord> tasks;
        public Snapshot(boolean authorized, int queryLimit, List<TaskRecord> tasks) {
            this.authorized = authorized; this.queryLimit = queryLimit;
            this.tasks = tasks == null || tasks.size() > QUERY_LIMIT ? null
                : Collections.unmodifiableList(new ArrayList<>(tasks));
        }
    }
    public static Ticket admit(Descriptor target, Snapshot beforeCreate) {
        return admit(target, beforeCreate, NONE);
    }
    public static Ticket admit(Descriptor target, Snapshot beforeCreate, SharedTasks shared) {
        descriptor(target);
        check(shared != null, Reason.SNAPSHOT_UNAVAILABLE);
        return new Ticket(target, prior(target, beforeCreate, shared), shared);
    }
    private static void descriptor(Descriptor value) {
        check(value != null && value.launcher != null && value.actual != null, Reason.TARGET_UNSUPPORTED);
        Activity from = value.launcher, actual = value.actual;
        check(from.valid() && actual.valid() && from.exported && from.enabled && from.applicationEnabled
            && actual.enabled && actual.applicationEnabled && from.uid == actual.uid
            && from.packageName.equals(actual.packageName) && from.sourceDir.equals(actual.sourceDir)
            && actual.targetActivity == null && from.launchMode == actual.launchMode
            && from.documentLaunchMode == actual.documentLaunchMode
            && ((from.flags | actual.flags) & REPARENT_OR_RELINQUISH) == 0, Reason.TARGET_UNSUPPORTED);
        boolean alias = from.targetActivity != null;
        check(alias ? !from.sourceDir.isEmpty()
            && actual.component.equals(from.packageName + "/" + from.targetActivity)
            && !from.component.equals(actual.component) : from.same(actual), Reason.TARGET_UNSUPPORTED);
        check((actual.launchMode == 0 || actual.launchMode == 2) && actual.documentLaunchMode == 0 && !alias
            || actual.launchMode == 4 && (actual.documentLaunchMode == 0 || actual.documentLaunchMode == 3),
            Reason.TARGET_UNSUPPORTED);
    }
    private static Set<Integer> prior(Descriptor target, Snapshot snapshot, SharedTasks shared) {
        shared.check();
        check(snapshot != null && snapshot.authorized && snapshot.queryLimit == QUERY_LIMIT
            && snapshot.tasks != null && snapshot.tasks.size() < QUERY_LIMIT, Reason.SNAPSHOT_UNAVAILABLE);
        Set<Integer> ids = new HashSet<>(); String name = packageOf(target.component);
        for (TaskRecord task : snapshot.tasks) {
            check(task != null && task.valid() && ids.add(task.taskId), Reason.SNAPSHOT_UNAVAILABLE);
            boolean unrelated = task.effectiveUid != target.uid && !name.equals(packageOf(task.baseComponent))
                && !samePackage(name, task.topComponent) && !samePackage(name, task.realComponent)
                && !samePackage(name, task.originalComponent);
            check(unrelated || target.launchMode == 4 && target.documentLaunchMode == 0
                && shared.permits(target, task), Reason.TASK_CONFLICT);
        }
        shared.check();
        return ids;
    }
    public static final class Ticket {
        private final Descriptor target;
        private final Set<Integer> priorIds;
        private final SharedTasks shared;
        private boolean attempted, succeeded;
        private int displayId, claimedTaskId;
        private Ticket(Descriptor target, Set<Integer> priorIds, SharedTasks shared) {
            this.target = target; this.priorIds = Collections.unmodifiableSet(new HashSet<>(priorIds));
            this.shared = shared;
        }
        /** Immediately before start, return a new ticket retaining both immutable prior-ID snapshots. */
        public Ticket recheck(Snapshot immediatelyBeforeStart) {
            return recheck(target, immediatelyBeforeStart);
        }
        public Ticket recheck(Descriptor current, Snapshot immediatelyBeforeStart) {
            check(!attempted, Reason.LAUNCH_UNCONFIRMED);
            descriptor(current); check(target.same(current), Reason.TARGET_CHANGED);
            Set<Integer> ids = prior(target, immediatelyBeforeStart, shared); ids.addAll(priorIds);
            return new Ticket(target, ids, shared);
        }
        /** Only START_SUCCESS(0) permits a lease. A failed/reused start cannot later become successful. */
        public void started(int result) {
            check(!attempted, Reason.LAUNCH_UNCONFIRMED); attempted = true;
            check(result == 0, Reason.LAUNCH_UNCONFIRMED); succeeded = true;
        }
        /** Caller must independently pin its created private VD. Empty rows do not acquire a task. */
        public int claim(int ownDisplayId, List<TaskRecord> rows) {
            check(succeeded, Reason.LAUNCH_UNCONFIRMED);
            check(ownDisplayId > 0 && (displayId == 0 || displayId == ownDisplayId)
                && rows != null && rows.size() <= 1, Reason.TASK_CHANGED);
            displayId = ownDisplayId;
            if (rows.isEmpty()) return 0;
            TaskRecord row = rows.get(0);
            check(matches(row, ownDisplayId), Reason.TASK_CHANGED);
            check(!priorIds.contains(row.taskId), Reason.PRIOR_TASK);
            check(claimedTaskId == 0 || claimedTaskId == row.taskId, Reason.TASK_CHANGED);
            claimedTaskId = row.taskId; return claimedTaskId;
        }
        /** Cleanup never acquires ownership. Foreign top activities do not alter this new task's base lease. */
        public boolean mayRemove(TaskRecord actual) {
            return claimedTaskId > 0 && actual != null && actual.taskId == claimedTaskId
                && matches(actual, displayId) && !priorIds.contains(actual.taskId);
        }
        /** A confirmed mode4/doc0 lease may exempt only its exact live task, never cleanup acquisition. */
        public boolean mayShare(Descriptor requested, TaskRecord actual) {
            try {
                descriptor(requested);
                return target.launchMode == 4 && target.documentLaunchMode == 0 && target.same(requested)
                    && mayRemove(actual) && samePackage(packageOf(target.component), actual.topComponent);
            } catch (Refused denied) { return false; }
        }
        /** DESTROY_CONTENT_ON_REMOVAL is safe only for an empty VD or this ticket's claimed new task. */
        public boolean mayReleaseDisplay(int ownDisplayId, List<TaskRecord> actual) {
            if (ownDisplayId <= 0 || displayId != 0 && displayId != ownDisplayId
                    || actual == null || actual.size() > 1) return false;
            return actual.isEmpty() || mayRemove(actual.get(0));
        }
        private boolean matches(TaskRecord row, int expectedDisplay) {
            return row != null && row.valid() && row.displayId == expectedDisplay
                && row.effectiveUid == target.uid && target.component.equals(row.baseComponent)
                && (target.targetActivity == null || target.actual.component.equals(row.realComponent)
                    && target.component.equals(row.originalComponent));
        }
    }
    private static boolean component(String value) {
        if (value == null || value.length() > 512) return false;
        return value.matches("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)*/[A-Za-z0-9_.$]+");
    }
    private static String packageOf(String component) { return component.substring(0, component.indexOf('/')); }
    private static boolean samePackage(String name, String component) {
        return component != null && name.equals(packageOf(component));
    }
    private static void check(boolean allowed, Reason reason) { if (!allowed) throw new Refused(reason); }
    private AndroidInsideTargetGuard() { }
}
