package dev.loopy.desktop;

import android.os.Handler;
import android.system.Os;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Exercises the production observer and Android Os adapter, not a mirrored decoder. */
public final class GuestCommandErrorsHarness {
    private static final String MESSAGE = "Linux 명령 실행 실패 · 일부 입력이 적용됐을 수 있으니 현재 창을 확인하세요.";
    private static final List<String> errors = Collections.synchronizedList(new ArrayList<>());
    private static Class<?> type;
    private static void check(boolean value, String reason) { if (!value) throw new AssertionError(reason); }
    private static Object observer(Path directory) throws Exception {
        try { type = Class.forName("dev.loopy.desktop.GuestCommandErrors"); }
        catch (ClassNotFoundException absent) { throw new AssertionError("Guest execution errors have no observer", absent); }
        Constructor<?> constructor = type.getDeclaredConstructor(Path.class, Handler.class, Consumer.class);
        constructor.setAccessible(true);
        return constructor.newInstance(directory, new Handler(android.os.Looper.getMainLooper()), (Consumer<String>)errors::add);
    }
    private static void call(Object target, String name, Class<?> parameter, Object value) throws Exception {
        Method method = type.getDeclaredMethod(name, parameter); method.setAccessible(true); method.invoke(target, value);
    }
    private static void close(Object target) throws Exception { ((AutoCloseable)target).close(); }
    private static Object read(Path file) throws Exception {
        Method method = type.getDeclaredMethod("read", Path.class); method.setAccessible(true); return method.invoke(null, file);
    }
    private static Path publish(Path directory, String token, String text) throws Exception {
        Path destination = directory.resolve("error-" + token + ".log"), fresh = directory.resolve("new-error");
        Files.writeString(fresh, text); Files.move(fresh, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        return destination;
    }
    private static void await(java.util.function.BooleanSupplier condition, String reason) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
        check(condition.getAsBoolean(), reason);
    }
    public static void main(String[] args) throws Exception {
        Path directory = Paths.get(args[1]); String mode = args[0];
        if (mode.equals("default-off")) {
            try (DesktopCommands commands = new DesktopCommands(new android.content.Context(directory.toFile()), errors::add)) {
                Files.createDirectories(directory.resolve("wayland"));
                publish(directory.resolve("wayland"), "old", "Desktop command failed: ValueError\n");
                commands.session("old"); Thread.sleep(700); Handler.drain();
                check(Os.opens == 0 && errors.isEmpty(), "default constructor started guest-error observation");
                check(Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().equals("Loopy-guest-errors")),
                    "default constructor created observer thread");
            } return;
        }
        if (mode.equals("factory")) {
            Method factory;
            try { factory = DesktopCommands.class.getMethod("observingGuestErrors", android.content.Context.class, Consumer.class); }
            catch (NoSuchMethodException missing) { throw new AssertionError("Main has no opt-in guest-error factory", missing); }
            try (DesktopCommands commands = (DesktopCommands)factory.invoke(null,
                new android.content.Context(directory.toFile()), (Consumer<String>)errors::add)) {
                Path jobs = directory.resolve("wayland"); Files.createDirectories(jobs);
                publish(jobs, "old", "Desktop command failed: ValueError\n"); commands.session("old");
                await(() -> Handler.size() == 1, "opt-in DesktopCommands did not observe worker error"); Handler.drain();
                commands.session("old"); Thread.sleep(650); Handler.drain();
                check(errors.equals(List.of(MESSAGE)), "DesktopCommands reset same-token dedup");
                commands.session(null); int opens = Os.opens; Thread.sleep(650);
                check(Os.opens == opens, "DesktopCommands did not end observation");
            } return;
        }
        Object observer = observer(directory);
        try {
            if (mode.equals("parser")) {
                for (String valid : new String[]{"TimeoutExpired", "ValueError", "JSONDecodeError", "FileNotFoundError", "UnicodeDecodeError", "SubprocessError"})
                    check(read(publish(directory, "old", "Desktop command failed: " + valid + "\n")) != null, "known guest failure rejected: " + valid);
                for (String exit : new String[]{"0", "1", "127", "-9"})
                    check(read(publish(directory, "old", "Desktop command failed: CalledProcessError (exit " + exit + ")\n")) != null, "exit status rejected");
                for (String invalid : new String[]{"ValueError: secret text\n", "UnknownError\n", "CalledProcessError\n", "ValueError (exit 1)\n",
                    "ValueError\nextra", "ValueError\r\n", "ValueError\u0000", "ValueError한글\n", "CalledProcessError (exit 9999999999999999999)\n"})
                    check(read(publish(directory, "old", "Desktop command failed: " + invalid)) == null, "untrusted error content accepted: " + invalid);
                check(read(publish(directory, "old", "wrong prefix: ValueError\n")) == null, "wrong prefix accepted");
            } else if (mode.equals("adapter")) {
                Path regular = publish(directory, "old", "Desktop command failed: ValueError\n");
                check(read(regular) != null, "regular error rejected");
                Path link = directory.resolve("link"); Files.createSymbolicLink(link, regular);
                check(read(link) == null, "symlink followed");
                int reads = Os.reads; check(read(directory) == null, "directory read accepted");
                check(read(directory.resolve("fifo")) == null, "FIFO read accepted");
                check(Os.reads == reads, "nonregular descriptor read");
                check(read(directory.resolve("absent")) == null, "missing file accepted");
                check(Os.live() == 0 && Os.opens - Os.closes == 2, "descriptor leak after missing/symlink paths");
            } else if (mode.equals("bounded")) {
                check(read(publish(directory, "old", "x".repeat(2049))) == null, "oversized file accepted");
                check(Os.maxRead <= 2049 && Os.live() == 0, "read exceeded sentinel bound or leaked fd");
                Os.unstable = true;
                check(read(publish(directory, "old", "Desktop command failed: ValueError\n")) == null, "changing file accepted");
                check(Os.live() == 0, "changing file leaked fd");
            } else if (mode.equals("dedup")) {
                publish(directory, "old", "Desktop command failed: ValueError\n"); call(observer, "session", String.class, "old");
                await(() -> Handler.size() == 1, "first error not queued"); Handler.drain();
                call(observer, "session", String.class, "old"); Thread.sleep(1150); Handler.drain();
                check(errors.equals(List.of(MESSAGE)), "same published error repeated or leaked content");
                publish(directory, "old", "Desktop command failed: ValueError\n");
                await(() -> Handler.size() == 1, "new atomic inode with same failure not reported"); Handler.drain();
                check(errors.equals(List.of(MESSAGE, MESSAGE)), "replacement failure missed");
            } else if (mode.equals("session")) {
                publish(directory, "old", "Desktop command failed: ValueError\n"); call(observer, "session", String.class, "old");
                await(() -> Handler.size() == 1, "old callback not queued"); call(observer, "session", String.class, "new"); Handler.drain();
                check(errors.isEmpty(), "old session callback escaped to UI");
                publish(directory, "new", "Desktop command failed: TimeoutExpired\n");
                await(() -> Handler.size() == 1, "new token not observed"); call(observer, "session", String.class, null); Handler.drain();
                check(errors.isEmpty(), "stopped session callback escaped to UI");
                int opens = Os.opens; Thread.sleep(650); check(Os.opens == opens, "null session continued OS reads");
            } else if (mode.equals("inflight")) {
                publish(directory, "old", "Desktop command failed: ValueError\n");
                Os.readEntered = new CountDownLatch(1); Os.continueRead = new CountDownLatch(1);
                call(observer, "session", String.class, "old"); check(Os.readEntered.await(2, TimeUnit.SECONDS), "reader did not enter");
                call(observer, "session", String.class, "new"); Os.continueRead.countDown();
                Thread.sleep(650); Handler.drain(); check(errors.isEmpty(), "in-flight stale read notified new session");
                check(Os.live() == 0, "in-flight cancellation leaked descriptor");
            } else if (mode.equals("backlog")) {
                publish(directory, "old", "Desktop command failed: ValueError\n"); call(observer, "session", String.class, "old");
                await(() -> Handler.size() == 1, "first callback not queued");
                for (int i = 0; i < 3; i++) { publish(directory, "old", "Desktop command failed: TimeoutExpired\n"); Thread.sleep(550); }
                check(Handler.size() == 1, "observer accumulated UI callback backlog"); Handler.drain();
                await(() -> Handler.size() == 1, "latest failure dropped after UI resumed"); Handler.drain();
                check(errors.size() == 2, "callback coalescing lost latest failure or duplicated delivery");
            } else if (mode.equals("close")) {
                publish(directory, "old", "Desktop command failed: ValueError\n"); call(observer, "session", String.class, "old");
                await(() -> Handler.size() == 1, "callback not queued"); close(observer); Handler.drain();
                check(errors.isEmpty(), "close delivered stale failure");
                int opens = Os.opens; call(observer, "session", String.class, "old"); Thread.sleep(650);
                check(Os.opens == opens && Handler.size() == 0, "closed observer restarted");
            } else if (mode.equals("transition-backlog")) {
                publish(directory, "old", "Desktop command failed: ValueError\n"); call(observer, "session", String.class, "old");
                await(() -> Handler.size() == 1, "old callback not queued");
                for (String token : new String[]{"new", "third"}) {
                    publish(directory, token, "Desktop command failed: TimeoutExpired\n");
                    call(observer, "session", String.class, token); Thread.sleep(650);
                    check(Handler.size() == 1, "session transition accumulated stale UI callbacks");
                }
                Handler.drain(); check(errors.isEmpty(), "old callback reached replacement session");
                await(() -> Handler.size() == 1, "current session did not resume after stale callback released slot"); Handler.drain();
                check(errors.equals(List.of(MESSAGE)), "current failure not delivered exactly once");
            } else if (mode.equals("inactive")) {
                for (String invalid : new String[]{"", "../foreign", "bad/token", "x".repeat(65)})
                    call(observer, "session", String.class, invalid);
                Thread.sleep(650); check(Os.opens == 0, "invalid token caused file reads");
                publish(directory, "old", "Desktop command failed: TimeoutExpired\n");
                call(observer, "session", String.class, "old");
                await(() -> Handler.size() == 1, "valid session did not start"); Handler.drain();
                int opens = Os.opens; Thread.sleep(1150);
                check(Os.opens - opens >= 2 && Os.opens - opens <= 3, "observer did not use bounded 500ms fixed delay");
            } else throw new AssertionError("unknown mode");
        } finally { close(observer); }
        check(Os.live() == 0, "observer leaked descriptors");
        System.out.println("PASS " + mode);
    }
}
