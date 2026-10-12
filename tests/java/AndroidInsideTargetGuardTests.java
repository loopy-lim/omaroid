package dev.loopy.desktop;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Pure pre-start refusal and task-ownership tests; no Android calls or private app launches. */
public final class AndroidInsideTargetGuardTests {
    private static final String COMPONENT = "public.toy/public.toy.Main";
    private static final String ALIAS = "com.android.chrome/com.google.android.apps.chrome.Main";
    private static final String REAL = "com.android.chrome/org.chromium.chrome.browser.ChromeTabbedActivity";
    private static final String APK = "/data/app/public-owned/base.apk";
    private static final int UID = 10346;
    private static int assertions, starts;
    private interface Attempt { void run(); }
    private static void require(boolean value) {
        if (!value) throw new AssertionError("target-guard-assertion"); assertions++;
    }
    private static void refused(AndroidInsideTargetGuard.Reason expected, Attempt action) {
        try { action.run(); } catch (AndroidInsideTargetGuard.Refused denial) {
            require(denial.reason == expected); require(denial.getMessage().equals(expected.name())); return;
        }
        throw new AssertionError("target-guard-refusal-missing");
    }
    private static AndroidInsideTargetGuard.Descriptor descriptor(int mode, int document, String alias, int flags) {
        return new AndroidInsideTargetGuard.Descriptor(COMPONENT, UID, mode, document, alias, flags);
    }
    private static AndroidInsideTargetGuard.TaskRecord task(int id, int display, int uid, String base, String top) {
        return new AndroidInsideTargetGuard.TaskRecord(id, display, uid, base, top);
    }
    private static AndroidInsideTargetGuard.Snapshot snapshot(List<AndroidInsideTargetGuard.TaskRecord> tasks) {
        return new AndroidInsideTargetGuard.Snapshot(true, 257, tasks);
    }
    private static AndroidInsideTargetGuard.Ticket beforeStart(AndroidInsideTargetGuard.Descriptor target,
            AndroidInsideTargetGuard.Snapshot tasks) {
        AndroidInsideTargetGuard.Ticket ticket = AndroidInsideTargetGuard.admit(target, tasks);
        starts++; return ticket;
    }
    private static AndroidInsideTargetGuard.Ticket ticket() {
        return AndroidInsideTargetGuard.admit(descriptor(0, 0, null, 0x0200), snapshot(Collections.emptyList()));
    }
    public static void main(String[] args) {
        for (int mode : new int[] {1, 3}) {
            final int value = mode;
            refused(AndroidInsideTargetGuard.Reason.TARGET_UNSUPPORTED,
                () -> beforeStart(descriptor(value, 0, null, 0), snapshot(Collections.emptyList())));
        }
        for (int document = 1; document <= 3; document++) {
            final int value = document;
            refused(AndroidInsideTargetGuard.Reason.TARGET_UNSUPPORTED,
                () -> beforeStart(descriptor(0, value, null, 0), snapshot(Collections.emptyList())));
        }
        refused(AndroidInsideTargetGuard.Reason.TARGET_UNSUPPORTED,
            () -> beforeStart(descriptor(0, 0, "public.toy.Other", 0), snapshot(Collections.emptyList())));
        for (int flag : new int[] {0x0040, 0x1000, 0x1040}) {
            refused(AndroidInsideTargetGuard.Reason.TARGET_UNSUPPORTED,
                () -> beforeStart(descriptor(0, 0, null, flag), snapshot(Collections.emptyList())));
        }
        require(starts == 0);
        refused(AndroidInsideTargetGuard.Reason.SNAPSHOT_UNAVAILABLE,
            () -> beforeStart(descriptor(0, 0, null, 0), new AndroidInsideTargetGuard.Snapshot(false, 257, Collections.emptyList())));
        refused(AndroidInsideTargetGuard.Reason.SNAPSHOT_UNAVAILABLE,
            () -> beforeStart(descriptor(0, 0, null, 0), new AndroidInsideTargetGuard.Snapshot(true, 2, Collections.emptyList())));
        List<AndroidInsideTargetGuard.TaskRecord> capped = new ArrayList<>();
        for (int i = 0; i < 257; i++) capped.add(task(i + 1, 0, 11000, "other.app/other.app.Main", null));
        refused(AndroidInsideTargetGuard.Reason.SNAPSHOT_UNAVAILABLE,
            () -> beforeStart(descriptor(0, 0, null, 0), snapshot(capped)));
        for (AndroidInsideTargetGuard.TaskRecord conflict : Arrays.asList(
                task(12, 0, UID, COMPONENT, COMPONENT),
                task(13, 7, 11000, "public.toy/public.toy.Other", null),
                task(14, 0, 11000, "other.app/other.app.Main", COMPONENT))) {
            refused(AndroidInsideTargetGuard.Reason.TASK_CONFLICT,
                () -> beforeStart(descriptor(0, 0, null, 0), snapshot(Collections.singletonList(conflict))));
        }
        refused(AndroidInsideTargetGuard.Reason.SNAPSHOT_UNAVAILABLE,
            () -> beforeStart(descriptor(0, 0, null, 0), snapshot(Arrays.asList(
                task(15, 0, 11000, "other.app/other.app.Main", null),
                task(15, 0, 11000, "other.app/other.app.Main", null)))));
        require(starts == 0);
        AndroidInsideTargetGuard.TaskRecord own = task(182, 15, UID, COMPONENT, COMPONENT);
        AndroidInsideTargetGuard.Ticket first = beforeStart(descriptor(0, 0, null, 0x0200), snapshot(Collections.emptyList()));
        require(starts == 1); require(!first.mayRemove(own));
        refused(AndroidInsideTargetGuard.Reason.LAUNCH_UNCONFIRMED,
            () -> first.claim(15, Collections.singletonList(own)));
        first.started(0);
        require(first.claim(15, Collections.emptyList()) == 0);
        require(first.claim(15, Collections.singletonList(own)) == 182);
        require(first.mayRemove(own)); require(first.mayReleaseDisplay(15, Collections.singletonList(own)));
        require(first.mayReleaseDisplay(15, Collections.emptyList()));
        require(!first.mayRemove(task(183, 15, UID, COMPONENT, COMPONENT)));
        require(!first.mayRemove(task(182, 0, UID, COMPONENT, COMPONENT)));
        require(!first.mayReleaseDisplay(15, Collections.singletonList(task(183, 15, UID, COMPONENT, COMPONENT))));
        refused(AndroidInsideTargetGuard.Reason.TASK_CHANGED,
            () -> first.claim(15, Collections.singletonList(task(183, 15, UID, COMPONENT, COMPONENT))));
        List<AndroidInsideTargetGuard.TaskRecord> prior = new ArrayList<>();
        prior.add(task(77, 0, 11000, "other.app/other.app.Main", null));
        AndroidInsideTargetGuard.Ticket copied = AndroidInsideTargetGuard.admit(descriptor(0, 0, null, 0), snapshot(prior));
        prior.clear(); copied.started(0);
        AndroidInsideTargetGuard.TaskRecord reused = task(77, 15, UID, COMPONENT, COMPONENT);
        refused(AndroidInsideTargetGuard.Reason.PRIOR_TASK, () -> copied.claim(15, Collections.singletonList(reused)));
        require(!copied.mayRemove(reused)); require(!copied.mayReleaseDisplay(15, Collections.singletonList(reused)));
        AndroidInsideTargetGuard.Ticket failed = ticket();
        refused(AndroidInsideTargetGuard.Reason.LAUNCH_UNCONFIRMED, () -> failed.started(2));
        require(!failed.mayRemove(own)); require(!failed.mayReleaseDisplay(15, Collections.singletonList(own)));
        require(failed.mayReleaseDisplay(15, Collections.emptyList()));
        AndroidInsideTargetGuard.Ticket wrong = ticket(); wrong.started(0);
        refused(AndroidInsideTargetGuard.Reason.TASK_CHANGED,
            () -> wrong.claim(15, Collections.singletonList(task(190, 0, UID, COMPONENT, COMPONENT))));
        refused(AndroidInsideTargetGuard.Reason.TASK_CHANGED,
            () -> wrong.claim(15, Collections.singletonList(task(190, 15, 11000, COMPONENT, COMPONENT))));
        refused(AndroidInsideTargetGuard.Reason.TASK_CHANGED,
            () -> wrong.claim(15, Collections.singletonList(task(190, 15, UID, "public.toy/public.toy.Other", COMPONENT))));
        refused(AndroidInsideTargetGuard.Reason.TASK_CHANGED,
            () -> wrong.claim(15, Arrays.asList(own, task(191, 15, UID, COMPONENT, COMPONENT))));
        require(!wrong.mayRemove(own));
        AndroidInsideTargetGuard.Ticket initial = AndroidInsideTargetGuard.admit(descriptor(0, 0, null, 0),
            snapshot(Collections.singletonList(task(80, 0, 11000, "other.app/other.app.Main", null))));
        refused(AndroidInsideTargetGuard.Reason.TASK_CONFLICT,
            () -> initial.recheck(snapshot(Collections.singletonList(own))));
        AndroidInsideTargetGuard.Ticket current = initial.recheck(snapshot(Collections.singletonList(
            task(81, 0, 11000, "other.app/other.app.Main", null))));
        current.started(0);
        for (int id : new int[] {80, 81}) {
            refused(AndroidInsideTargetGuard.Reason.PRIOR_TASK,
                () -> current.claim(15, Collections.singletonList(task(id, 15, UID, COMPONENT, COMPONENT))));
        }
        refused(AndroidInsideTargetGuard.Reason.LAUNCH_UNCONFIRMED,
            () -> current.recheck(snapshot(Collections.emptyList())));
        singleTaskFirstLaunchLease();
        singleTaskConflictsBeforeStart();
        singleTaskMetadataBoundaries();
        modeFourNewTaskLease();
        aliasBoundMetadata();
        System.out.println("AndroidInsideTargetGuardTests " + assertions + " assertions");
    }
    /** A first singleTask launch may claim only a confirmed task that did not exist before start. */
    private static void singleTaskFirstLaunchLease() {
        AndroidInsideTargetGuard.Descriptor direct = descriptor(2, 0, null, 0x10200);
        AndroidInsideTargetGuard.Ticket empty;
        try {
            empty = AndroidInsideTargetGuard.admit(direct, snapshot(Collections.emptyList()));
        } catch (AndroidInsideTargetGuard.Refused failure) {
            throw new AssertionError("singleTask direct/doc0 first launch with no existing task must be admitted", failure);
        }
        AndroidInsideTargetGuard.TaskRecord own = task(280, 23, UID, COMPONENT, COMPONENT);
        require(!empty.mayRemove(own)); require(!empty.mayReleaseDisplay(23, Collections.singletonList(own)));
        refused(AndroidInsideTargetGuard.Reason.LAUNCH_UNCONFIRMED,
            () -> empty.claim(23, Collections.singletonList(own)));
        AndroidInsideTargetGuard.Ticket checked = empty.recheck(direct, snapshot(Collections.emptyList()));
        checked.started(0); require(checked.claim(23, Collections.emptyList()) == 0);
        require(checked.claim(23, Collections.singletonList(own)) == 280);
        require(checked.mayRemove(own)); require(checked.mayReleaseDisplay(23, Collections.singletonList(own)));
        require(!checked.mayRemove(task(280, 0, UID, COMPONENT, COMPONENT)));
        require(!checked.mayRemove(task(280, 23, UID + 1, COMPONENT, COMPONENT)));
        require(!checked.mayRemove(task(281, 23, UID, COMPONENT, COMPONENT)));
        AndroidInsideTargetGuard.TaskRecord chrome = new AndroidInsideTargetGuard.TaskRecord(
            131, 0, 10313, ALIAS, REAL, REAL, ALIAS);
        AndroidInsideTargetGuard.Ticket prior = AndroidInsideTargetGuard.admit(direct,
            snapshot(Arrays.asList(chrome, task(269, 0, 11000, "other.app/other.app.Main", null))));
        AndroidInsideTargetGuard.Ticket current = prior.recheck(direct, snapshot(Arrays.asList(chrome,
            task(270, 7, 11000, "other.app/other.app.Main", null))));
        current.started(0);
        for (int id : new int[] {131, 269, 270}) {
            AndroidInsideTargetGuard.TaskRecord reused = task(id, 23, UID, COMPONENT, COMPONENT);
            refused(AndroidInsideTargetGuard.Reason.PRIOR_TASK,
                () -> current.claim(23, Collections.singletonList(reused)));
            require(!current.mayRemove(reused)); require(!current.mayReleaseDisplay(23, Collections.singletonList(reused)));
        }
        require(current.claim(23, Collections.singletonList(own)) == 280);
        require(current.mayRemove(own)); require(!current.mayRemove(chrome));
        AndroidInsideTargetGuard.Ticket failed = AndroidInsideTargetGuard.admit(direct, snapshot(Collections.emptyList()));
        refused(AndroidInsideTargetGuard.Reason.LAUNCH_UNCONFIRMED, () -> failed.started(2));
        refused(AndroidInsideTargetGuard.Reason.LAUNCH_UNCONFIRMED,
            () -> failed.claim(23, Collections.singletonList(own)));
        require(!failed.mayRemove(own)); require(!failed.mayReleaseDisplay(23, Collections.singletonList(own)));
    }
    /** Every existing target witness still refuses before the start boundary, on every display. */
    private static void singleTaskConflictsBeforeStart() {
        AndroidInsideTargetGuard.Descriptor direct = descriptor(2, 0, null, 0x10200);
        int before = starts;
        for (int display : new int[] {0, 7, 23}) {
            for (AndroidInsideTargetGuard.TaskRecord conflict : Arrays.asList(
                    task(280, display, UID, COMPONENT, COMPONENT),
                    task(290, display, UID, "other.app/other.app.Main", null),
                    task(291, display, 11000, "public.toy/public.toy.Other", null),
                    task(292, display, 11000, "other.app/other.app.Main", COMPONENT),
                    new AndroidInsideTargetGuard.TaskRecord(293, display, 11000,
                        "other.app/other.app.Main", null, COMPONENT, null),
                    new AndroidInsideTargetGuard.TaskRecord(294, display, 11000,
                        "other.app/other.app.Main", null, null, COMPONENT))) {
                refused(AndroidInsideTargetGuard.Reason.TASK_CONFLICT,
                    () -> beforeStart(direct, snapshot(Collections.singletonList(conflict))));
                AndroidInsideTargetGuard.Ticket fresh = AndroidInsideTargetGuard.admit(direct, snapshot(Collections.emptyList()));
                refused(AndroidInsideTargetGuard.Reason.TASK_CONFLICT,
                    () -> fresh.recheck(direct, snapshot(Collections.singletonList(conflict))));
                require(!fresh.mayRemove(conflict));
            }
        }
        require(starts == before);
    }
    /** Only direct/doc0 survives; alias, document policy and changed PM metadata never gain a lease. */
    private static void singleTaskMetadataBoundaries() {
        for (int document : new int[] {1, 2, 3}) unsupported(descriptor(2, document, null, 0x10200));
        for (int flag : new int[] {0x0040, 0x1000, 0x1040}) unsupported(descriptor(2, 0, null, flag));
        unsupported(alias(activity(ALIAS, "com.android.chrome", APK, UID, 2, 0,
            "org.chromium.chrome.browser.ChromeTabbedActivity", 0x10200, true, true, true, null),
            activity(REAL, "com.android.chrome", APK, UID, 2, 0, null, 0x10200, true, true, true, null)));
        AndroidInsideTargetGuard.Descriptor direct = new AndroidInsideTargetGuard.Descriptor(
            activity(COMPONENT, "public.toy", APK, UID, 2, 0, null, 0x10200, true, true, true, null), null);
        AndroidInsideTargetGuard.Ticket captured = AndroidInsideTargetGuard.admit(direct, snapshot(Collections.emptyList()));
        for (AndroidInsideTargetGuard.Activity changed : Arrays.asList(
                activity(COMPONENT, "public.toy", APK + ".updated", UID, 2, 0, null, 0x10200, true, true, true, null),
                activity(COMPONENT, "public.toy", APK, UID + 1, 2, 0, null, 0x10200, true, true, true, null),
                activity(COMPONENT, "public.toy", APK, UID, 2, 0, null, 0x10200, true, true, true, "public.changed-permission"),
                activity(COMPONENT, "public.toy", APK, UID, 2, 0, null, 0x0200, true, true, true, null),
                activity(COMPONENT, "public.toy", APK, UID, 0, 0, null, 0x10200, true, true, true, null))) {
            refused(AndroidInsideTargetGuard.Reason.TARGET_CHANGED,
                () -> captured.recheck(new AndroidInsideTargetGuard.Descriptor(changed, null), snapshot(Collections.emptyList())));
        }
        require(!captured.mayRemove(task(280, 23, UID, COMPONENT, COMPONENT)));
    }
    /** SingleInstancePerTask with NEW_TASK|MULTIPLE_TASK still needs a new, exact task lease. */
    private static void modeFourNewTaskLease() {
        AndroidInsideTargetGuard.TaskRecord own = task(210, 20, UID, COMPONENT, COMPONENT);
        for (int document : new int[] {0, 3}) {
            AndroidInsideTargetGuard.Descriptor direct = descriptor(4, document, null, 0x0200);
            AndroidInsideTargetGuard.Ticket ticket = AndroidInsideTargetGuard.admit(direct,
                snapshot(Collections.singletonList(task(200, 0, 11000, "other.app/other.app.Main", null))));
            require(!ticket.mayRemove(own));
            require(!ticket.mayReleaseDisplay(20, Collections.singletonList(own)));
            refused(AndroidInsideTargetGuard.Reason.LAUNCH_UNCONFIRMED,
                () -> ticket.claim(20, Collections.singletonList(own)));
            AndroidInsideTargetGuard.Ticket checked = ticket.recheck(snapshot(Collections.singletonList(
                task(201, 0, 11000, "other.app/other.app.Main", null))));
            checked.started(0);
            require(checked.claim(20, Collections.emptyList()) == 0);
            for (int id : new int[] {200, 201}) {
                AndroidInsideTargetGuard.TaskRecord reused = task(id, 20, UID, COMPONENT, COMPONENT);
                refused(AndroidInsideTargetGuard.Reason.PRIOR_TASK,
                    () -> checked.claim(20, Collections.singletonList(reused)));
                require(!checked.mayRemove(reused));
                require(!checked.mayReleaseDisplay(20, Collections.singletonList(reused)));
            }
            require(checked.claim(20, Collections.singletonList(own)) == 210);
            require(checked.mayRemove(own));
            require(checked.mayReleaseDisplay(20, Collections.singletonList(own)));
            require(!checked.mayRemove(task(210, 0, UID, COMPONENT, COMPONENT)));
            require(!checked.mayRemove(task(210, 20, 11000, COMPONENT, COMPONENT)));
            AndroidInsideTargetGuard.Ticket failed = AndroidInsideTargetGuard.admit(direct,
                snapshot(Collections.emptyList()));
            refused(AndroidInsideTargetGuard.Reason.LAUNCH_UNCONFIRMED, () -> failed.started(2));
            require(!failed.mayRemove(own));
            refused(AndroidInsideTargetGuard.Reason.LAUNCH_UNCONFIRMED,
                () -> failed.claim(20, Collections.singletonList(own)));
            for (AndroidInsideTargetGuard.TaskRecord conflict : Arrays.asList(
                    task(211, 0, UID, "other.app/other.app.Main", null),
                    task(212, 7, 11000, "public.toy/public.toy.Other", null),
                    task(213, 0, 11000, "other.app/other.app.Main", COMPONENT))) {
                refused(AndroidInsideTargetGuard.Reason.TASK_CONFLICT,
                    () -> AndroidInsideTargetGuard.admit(direct, snapshot(Collections.singletonList(conflict))));
            }
        }
        for (int document : new int[] {1, 2}) {
            refused(AndroidInsideTargetGuard.Reason.TARGET_UNSUPPORTED,
                () -> AndroidInsideTargetGuard.admit(descriptor(4, document, null, 0), snapshot(Collections.emptyList())));
        }
    }
    private static AndroidInsideTargetGuard.Activity activity(String component, String packageName, String apk,
            int uid, int mode, int doc, String target, int flags, boolean exported, boolean enabled,
            boolean appEnabled, String permission) {
        return new AndroidInsideTargetGuard.Activity(component, packageName, apk, uid, mode, doc, target,
            flags, exported, enabled, appEnabled, permission);
    }
    private static AndroidInsideTargetGuard.Activity launcher(int doc) {
        return activity(ALIAS, "com.android.chrome", APK, UID, 4, doc,
            "org.chromium.chrome.browser.ChromeTabbedActivity", 0x710000, true, true, true, null);
    }
    private static AndroidInsideTargetGuard.Activity real(int doc) {
        return activity(REAL, "com.android.chrome", APK, UID, 4, doc, null, 0x410000,
            false, true, true, "public.private-target-permission");
    }
    private static AndroidInsideTargetGuard.Descriptor alias(AndroidInsideTargetGuard.Activity from,
            AndroidInsideTargetGuard.Activity actual) {
        return new AndroidInsideTargetGuard.Descriptor(from, actual);
    }
    private static AndroidInsideTargetGuard.TaskRecord aliasTask(int id, String base, String real, String original) {
        return new AndroidInsideTargetGuard.TaskRecord(id, 21, UID, base, REAL, real, original);
    }
    private static void unsupported(AndroidInsideTargetGuard.Descriptor value) {
        refused(AndroidInsideTargetGuard.Reason.TARGET_UNSUPPORTED,
            () -> AndroidInsideTargetGuard.admit(value, snapshot(Collections.emptyList())));
    }
    private static void aliasBoundMetadata() {
        for (int doc : new int[] {0, 3}) {
            AndroidInsideTargetGuard.Descriptor target = alias(launcher(doc), real(doc));
            AndroidInsideTargetGuard.Ticket ticket = AndroidInsideTargetGuard.admit(target, snapshot(Collections.emptyList()));
            AndroidInsideTargetGuard.TaskRecord owned = aliasTask(220, ALIAS, REAL, ALIAS);
            require(!ticket.mayRemove(owned));
            require(!ticket.mayReleaseDisplay(21, Collections.singletonList(owned)));
            ticket = ticket.recheck(alias(launcher(doc), real(doc)), snapshot(Collections.emptyList()));
            ticket.started(0); require(ticket.claim(21, Collections.singletonList(owned)) == 220);
            require(ticket.mayRemove(owned)); require(ticket.mayReleaseDisplay(21, Collections.singletonList(owned)));
            for (AndroidInsideTargetGuard.TaskRecord wrong : Arrays.asList(
                    aliasTask(220, REAL, REAL, ALIAS), aliasTask(220, ALIAS, null, ALIAS),
                    aliasTask(220, ALIAS, REAL, null), aliasTask(220, ALIAS, ALIAS, ALIAS),
                    aliasTask(220, ALIAS, REAL, REAL))) {
                final AndroidInsideTargetGuard.Ticket current = ticket;
                refused(AndroidInsideTargetGuard.Reason.TASK_CHANGED,
                    () -> current.claim(21, Collections.singletonList(wrong)));
                require(!ticket.mayRemove(wrong)); require(!ticket.mayReleaseDisplay(21, Collections.singletonList(wrong)));
            }
            // Foreign top never authorizes capture, but cannot erase this already-owned base cleanup lease.
            require(ticket.mayRemove(new AndroidInsideTargetGuard.TaskRecord(220, 21, UID, ALIAS,
                "other.app/other.app.Main", REAL, ALIAS)));
            for (AndroidInsideTargetGuard.TaskRecord conflict : Arrays.asList(
                    task(221, 0, UID, "other.app/other.app.Main", null),
                    task(222, 0, 11000, REAL, null),
                    new AndroidInsideTargetGuard.TaskRecord(223, 0, 11000, "other.app/other.app.Main", null, REAL, null),
                    new AndroidInsideTargetGuard.TaskRecord(224, 0, 11000, "other.app/other.app.Main", null, null, ALIAS))) {
                refused(AndroidInsideTargetGuard.Reason.TASK_CONFLICT,
                    () -> AndroidInsideTargetGuard.admit(target, snapshot(Collections.singletonList(conflict))));
            }
            AndroidInsideTargetGuard.Ticket prior = AndroidInsideTargetGuard.admit(target, snapshot(Collections.singletonList(
                task(225, 0, 11000, "other.app/other.app.Main", null))));
            prior.started(0);
            AndroidInsideTargetGuard.TaskRecord reused = aliasTask(225, ALIAS, REAL, ALIAS);
            refused(AndroidInsideTargetGuard.Reason.PRIOR_TASK, () -> prior.claim(21, Collections.singletonList(reused)));
            require(!prior.mayRemove(reused)); require(!prior.mayReleaseDisplay(21, Collections.singletonList(reused)));
        }
        AndroidInsideTargetGuard.Activity from = launcher(0), actual = real(0);
        // Actual Chrome's resolved class prefix and distinct flags do not change its APK identity.
        AndroidInsideTargetGuard.admit(alias(from, activity(REAL, "com.android.chrome", APK, UID,
            4, 0, null, 0x410000, true, true, true, null)), snapshot(Collections.emptyList()));
        unsupported(alias(from, null));
        unsupported(alias(from, activity(REAL, "com.android.chrome", APK, UID + 1, 4, 0, null,
            0x710000, false, true, true, null)));
        unsupported(alias(from, activity("other.app/org.chromium.chrome.browser.ChromeTabbedActivity", "other.app", APK,
            UID, 4, 0, null, 0x710000, false, true, true, null)));
        unsupported(alias(from, activity(REAL, "other.app", APK, UID, 4, 0, null,
            0x710000, false, true, true, null)));
        unsupported(alias(from, activity(REAL, "com.android.chrome", APK + ".changed", UID, 4, 0, null,
            0x710000, false, true, true, null)));
        unsupported(alias(from, activity(REAL, "com.android.chrome", APK, UID, 4, 0, "org.chromium.OtherAlias",
            0x710000, false, true, true, null)));
        unsupported(alias(from, activity(REAL, "com.android.chrome", APK, UID, 4, 0, null,
            0x710000, false, false, true, null)));
        unsupported(alias(from, activity(REAL, "com.android.chrome", APK, UID, 4, 0, null,
            0x710000, false, true, false, null)));
        for (int flag : new int[] {0x0040, 0x1000}) {
            unsupported(alias(from, activity(REAL, "com.android.chrome", APK, UID, 4, 0, null,
                flag, false, true, true, null)));
            unsupported(alias(activity(ALIAS, "com.android.chrome", APK, UID, 4, 0,
                "org.chromium.chrome.browser.ChromeTabbedActivity", flag, true, true, true, null), actual));
        }
        for (int mode : new int[] {0, 1, 2, 3}) {
            unsupported(alias(from, activity(REAL, "com.android.chrome", APK, UID, mode, 0, null,
                0x710000, false, true, true, null)));
            unsupported(alias(activity(ALIAS, "com.android.chrome", APK, UID, mode, 0,
                "org.chromium.chrome.browser.ChromeTabbedActivity", 0x710000, true, true, true, null),
                activity(REAL, "com.android.chrome", APK, UID, mode, 0, null, 0x410000,
                    false, true, true, null)));
        }
        for (int doc : new int[] {1, 2, 3}) {
            unsupported(alias(from, real(doc)));
        }
        unsupported(alias(activity(ALIAS, "com.android.chrome", APK, UID, 4, 0,
            "org.chromium.NotTheResolvedTarget", 0x710000, true, true, true, null), actual));
        unsupported(alias(activity(ALIAS, "com.android.chrome", APK, UID, 4, 0,
            "org.chromium.chrome.browser.ChromeTabbedActivity", 0x710000, false, true, true, null), actual));
        unsupported(alias(activity(ALIAS, "com.android.chrome", "", UID, 4, 0,
            "org.chromium.chrome.browser.ChromeTabbedActivity", 0x710000, true, true, true, null),
            activity(REAL, "com.android.chrome", "", UID, 4, 0, null, 0x710000, false, true, true, null)));
        AndroidInsideTargetGuard.Ticket captured = AndroidInsideTargetGuard.admit(alias(from, actual), snapshot(Collections.emptyList()));
        for (AndroidInsideTargetGuard.Descriptor changed : Arrays.asList(
                alias(activity(ALIAS, "com.android.chrome", APK, UID, 4, 0,
                    "org.chromium.chrome.browser.ChromeTabbedActivity", 0x710200, true, true, true, null), actual),
                alias(activity(ALIAS, "com.android.chrome", APK, UID, 4, 0,
                    "org.chromium.chrome.browser.ChromeTabbedActivity", 0x710000, true, true, true, "public.changed-permission"), actual),
                alias(from, activity(REAL, "com.android.chrome", APK, UID, 4, 0, null, 0x710000,
                    true, true, true, "public.private-target-permission")),
                alias(activity(ALIAS, "com.android.chrome", APK + ".updated", UID, 4, 0,
                    "org.chromium.chrome.browser.ChromeTabbedActivity", 0x710000, true, true, true, null),
                    activity(REAL, "com.android.chrome", APK + ".updated", UID, 4, 0, null, 0x710000,
                        false, true, true, "public.private-target-permission")),
                alias(launcher(3), real(3)))) {
            refused(AndroidInsideTargetGuard.Reason.TARGET_CHANGED,
                () -> captured.recheck(changed, snapshot(Collections.emptyList())));
        }
        require(!captured.mayRemove(aliasTask(220, ALIAS, REAL, ALIAS)));
    }
}
