package dev.loopy.desktop;

import android.os.Handler;
import android.system.Os;
import java.lang.reflect.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;

/** Uses the production observer and DesktopCommands, with actual private host job files. */
public final class GuestReadySettingsHarness {
    private static final String FIRST = "abcdef123_100_234", NEXT = "abcdef123_101_999";
    private static Class<?> type;
    private static final List<String> applied = Collections.synchronizedList(new ArrayList<>());
    private static void check(boolean value, String reason) { if (!value) throw new AssertionError(reason); }
    private static void await(java.util.function.BooleanSupplier condition, String reason) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!condition.getAsBoolean() && System.nanoTime() < end) Thread.sleep(10);
        check(condition.getAsBoolean(), reason);
    }
    private static Object observer(Path directory) throws Exception {
        try { type = Class.forName("dev.loopy.desktop.GuestReadySettings"); }
        catch (ClassNotFoundException missing) { throw new AssertionError("No current-generation settings observer", missing); }
        Constructor<?> constructor = type.getDeclaredConstructor(Path.class, Handler.class, BiPredicate.class);
        constructor.setAccessible(true);
        return constructor.newInstance(directory, new Handler(android.os.Looper.getMainLooper()),
            (BiPredicate<Object, String>)(owner, value) -> { applied.add(owner + ":" + value); return true; });
    }
    private static void session(Object target, Object owner, String token) throws Exception {
        Method method = type.getDeclaredMethod("session", Object.class, String.class); method.setAccessible(true); method.invoke(target, owner, token);
    }
    private static void scale(Object target, String value) throws Exception {
        Method method = type.getDeclaredMethod("scale", String.class); method.setAccessible(true); method.invoke(target, value);
    }
    private static Object read(Path path, String token) throws Exception {
        Method method = type.getDeclaredMethod("read", Path.class, String.class); method.setAccessible(true); return method.invoke(null, path, token);
    }
    private static String record(String token, String signature) throws Exception {
        int uid = Os.getuid();
        return "{\"token\": \"" + token + "\", \"signature\": \"" + signature + "\", \"pid\": 123, \"uid\": " + uid + "}";
    }
    private static Path publish(Path directory, String token, String content) throws Exception {
        Path file = directory.resolve("actions-" + token + ".ready.json"), fresh = directory.resolve("fresh-record");
        Files.writeString(fresh, content); Files.setPosixFilePermissions(fresh, PosixFilePermissions.fromString("rw-------"));
        Files.move(fresh, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); return file;
    }
    private static List<Path> jobs(Path directory) throws Exception {
        try (java.util.stream.Stream<Path> paths = Files.list(directory)) {
            return paths.filter(p -> p.getFileName().toString().startsWith("command-") && p.toString().endsWith(".json")).sorted().toList();
        }
    }
    private static void awaitJobs(Path directory, int count) throws Exception {
        await(() -> { try { return jobs(directory).size() >= count; } catch (Exception e) { return false; } }, "expected " + count + " semantic jobs");
    }
    private static long stamp(Path job) throws Exception {
        java.util.regex.Matcher found = java.util.regex.Pattern.compile("\"created_ns\":([0-9]+)").matcher(Files.readString(job));
        check(found.find(), "fresh scale lacks compositor generation timestamp"); return Long.parseLong(found.group(1));
    }
    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args[1]); String mode = args[0];
        if (mode.equals("commands") || mode.equals("timestamps") || mode.equals("inactive")) {
            Path directory = Files.createDirectory(root.resolve("wayland"));
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
            List<String> errors = Collections.synchronizedList(new ArrayList<>());
            try (DesktopCommands commands = new DesktopCommands(new android.content.Context(root.toFile()), errors::add)) {
                if (mode.equals("inactive")) {
                    commands.session("old", false); commands.window("scale-150"); awaitJobs(directory, 1);
                    publish(directory, "old", record("old", FIRST)); Thread.sleep(700); Handler.drain();
                    check(Os.opens == 0 && jobs(directory).size() == 1, "non-Omarchy session started settings watcher");
                    commands.close(); commands.session("later", true); Thread.sleep(400); Handler.drain();
                    check(Os.opens == 0, "closed commands restarted settings watcher"); return;
                }
                commands.session("old", true);
                if (mode.equals("timestamps")) {
                    commands.query("get_tree", ignored -> { });
                    check(RuntimeSession.entered.await(1, TimeUnit.SECONDS), "ordered worker not delayed");
                    long before = System.nanoTime(); commands.window("scale-125"); long after = System.nanoTime();
                    Thread.sleep(250); long replacement = System.nanoTime();
                    publish(directory, "old", record("old", NEXT));
                    await(() -> Handler.size() == 1, "replacement settings callback absent"); Handler.drain();
                    check(jobs(directory).isEmpty(), "ordered producer was not blocked across ready replacement");
                    RuntimeSession.release.countDown(); awaitJobs(directory, 2);
                    check(before <= stamp(jobs(directory).get(0)) && stamp(jobs(directory).get(0)) <= after,
                        "queued old scale adopted replacement timestamp");
                    check(stamp(jobs(directory).get(0)) < replacement && stamp(jobs(directory).get(1)) >= replacement,
                        "old generation fencing or fresh recovery request lost");
                    System.out.println("CUTOFF " + replacement); return;
                }
                commands.window("scale-125"); commands.window("scale-175"); awaitJobs(directory, 2);
                publish(directory, "old", record("old", FIRST));
                await(() -> Handler.size() > 0, "first ready did not reapply scale"); Handler.drain(); awaitJobs(directory, 3);
                check(Files.readString(jobs(directory).get(2)).contains("scale-175"), "first ready did not use latest requested scale");
                long replacement = System.nanoTime(); publish(directory, "old", record("old", NEXT));
                await(() -> Handler.size() > 0, "replacement signature did not restore scale"); Handler.drain(); awaitJobs(directory, 4);
                check(Files.readString(jobs(directory).get(3)).contains("scale-175") && stamp(jobs(directory).get(3)) >= replacement,
                    "replacement scale is stale or wrong");
                publish(directory, "old", record("old", NEXT)); Thread.sleep(700); Handler.drain();
                check(jobs(directory).size() == 4 && errors.isEmpty(), "same signature duplicated or recovery reported error");
            }
            check(Os.live() == 0, "commands leaked ready file descriptors"); return;
        }
        Object target = observer(root);
        try {
            if (mode.equals("reader")) {
                Path file = publish(root, "old", record("old", FIRST)); check(read(file, "old") != null, "valid private worker ready rejected");
                for (String value : new String[]{record("other", FIRST), record("old", "bad_signature"),
                    record("old", FIRST).replace("\"pid\": 123", "\"pid\": true"), record("old", FIRST).replace("\"pid\": 123", "\"pid\": 0"),
                    record("old", FIRST).replace("\"pid\": 123", "\"pid\": 999999999999999999999999999999999999"),
                    record("old", FIRST).replace("\"pid\": 123", "\"pid\": \"123\""), record("old", FIRST).replace("}", ",\"extra\":1}"),
                    record("old", FIRST).replace("}", ",\"token\":\"old\"}")}) {
                    check(read(publish(root, "old", value), "old") == null, "invalid typed worker record accepted");
                }
                file = publish(root, "old", record("old", FIRST)); Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
                check(read(file, "old") == null, "public ready record accepted");
                file = publish(root, "old", record("old", FIRST)); Os.foreignFile = true;
                try { check(read(file, "old") == null, "foreign UID file accepted"); } finally { Os.foreignFile = false; }
            } else if (mode.equals("unsafe")) {
                Path file = publish(root, "old", record("old", FIRST));
                Path link = root.resolve("link"); Files.createSymbolicLink(link, file); check(read(link, "old") == null, "symlink ready accepted");
                check(read(root.resolve("fifo"), "old") == null, "FIFO ready accepted");
                check(read(publish(root, "old", "x".repeat(1025)), "old") == null, "oversized ready accepted");
                file = publish(root, "old", record("old", FIRST)); Os.unstable = true;
                try { check(read(file, "old") == null, "changing descriptor stat accepted"); } finally { Os.unstable = false; }
                Path parentLink = root.resolve("redirect"); Files.createSymbolicLink(parentLink, root);
                check(read(parentLink.resolve(file.getFileName()), "old") == null, "redirected ready parent accepted");
                Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwxr-xr-x"));
                try { check(read(file, "old") == null, "public ready parent accepted"); }
                finally { Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwx------")); }
                check(Os.maxRead <= 1025 && Os.live() == 0, "unbounded ready read or descriptor leak");
            } else if (mode.equals("dedup")) {
                scale(target, "scale-150"); session(target, "owner", "old"); publish(root, "old", record("old", FIRST));
                await(() -> Handler.size() == 1, "ready callback absent"); Handler.drain();
                publish(root, "old", record("old", FIRST)); Thread.sleep(650); Handler.drain();
                check(applied.equals(List.of("owner:scale-150")), "same-signature inode republish duplicated settings");
                publish(root, "old", record("old", NEXT)); await(() -> Handler.size() == 1, "new signature callback absent"); Handler.drain();
                check(applied.size() == 2, "new signature not applied");
            } else if (mode.equals("inflight")) {
                scale(target, "scale-150"); publish(root, "old", record("old", FIRST));
                Os.readEntered = new java.util.concurrent.CountDownLatch(1);
                Os.continueRead = new java.util.concurrent.CountDownLatch(1);
                try {
                    session(target, "retired", "old"); check(Os.readEntered.await(1, TimeUnit.SECONDS), "read did not enter controlled boundary");
                    session(target, "current", "old"); Os.continueRead.countDown();
                    await(() -> Handler.size() == 1, "successor read callback absent"); Handler.drain();
                    check(applied.equals(List.of("current:scale-150")), "inflight retired owner published settings");
                } finally { Os.continueRead.countDown(); Os.readEntered = null; Os.continueRead = null; }
            } else if (mode.equals("owners")) {
                scale(target, "scale-125"); session(target, "retired", "old"); publish(root, "old", record("old", FIRST));
                await(() -> Handler.size() == 1, "retired callback absent"); session(target, "current", "old");
                Thread.sleep(350); check(Handler.size() == 1, "session change grew UI callback queue"); Handler.drain();
                check(applied.isEmpty(), "same-token retired callback adopted new owner");
                await(() -> Handler.size() == 1, "current callback absent"); Handler.drain();
                check(applied.equals(List.of("current:scale-125")), "current owner did not restore settings");
                session(target, "renewed", "old"); Thread.sleep(650); Handler.drain();
                check(applied.size() == 1, "same signature rearm duplicated settings");
            } else if (mode.equals("callbacks")) {
                scale(target, "scale-100"); session(target, "old-owner", "old"); publish(root, "old", record("old", FIRST));
                await(() -> Handler.size() == 1, "old callback absent"); scale(target, "scale-200"); Handler.drain();
                check(applied.equals(List.of("old-owner:scale-200")), "delayed callback used stale scale");
                publish(root, "old", record("old", NEXT)); await(() -> Handler.size() == 1, "replacement callback absent");
                session(target, "new-owner", "new"); Handler.drain(); check(applied.size() == 1, "old token callback reached successor");
                publish(root, "new", record("new", FIRST)); await(() -> Handler.size() == 1, "new token callback absent");
                ((AutoCloseable)target).close(); Handler.drain(); check(applied.size() == 1, "closed callback applied settings");
                session(target, "restarted", "new"); int opens = Os.opens; Thread.sleep(650);
                check(opens == Os.opens, "closed observer rearmed");
            } else throw new AssertionError("unknown mode " + mode);
        } finally { ((AutoCloseable)target).close(); }
        check(Os.live() == 0, "observer leaked descriptor"); System.out.println("PASS " + mode);
    }
}
