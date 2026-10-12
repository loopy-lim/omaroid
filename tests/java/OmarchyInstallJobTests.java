package dev.loopy.desktop;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class OmarchyInstallJobTests {
    public static void main(String[] args) throws Exception {
        Class<?> type, sourceType, listenerType;
        try {
            type = Class.forName("dev.loopy.desktop.OmarchyInstallJob");
            sourceType = Class.forName("dev.loopy.desktop.OmarchyInstallJob$Source");
            listenerType = Class.forName("dev.loopy.desktop.OmarchyInstallJob$Listener");
        } catch (ClassNotFoundException missing) { throw new AssertionError("owned async Omarchy install job missing", missing); }
        Path files = Path.of(args[2]); Files.createDirectories(files);
        CountDownLatch finished = new CountDownLatch(1), reading = new CountDownLatch(1), closing = new CountDownLatch(1);
        AtomicInteger closes = new AtomicInteger(); Object[] last = {null};
        Object listener = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{listenerType}, (proxy, method, values) -> {
            Object snapshot = values[0]; last[0] = snapshot;
            String state = snapshot.getClass().getField("state").get(snapshot).toString();
            if (state.equals("READY") || state.equals("FAILED") || state.equals("CANCELLED")) finished.countDown();
            return null;
        });
        String hash = args[0].equals("hash") ? new String(new char[64]).replace('\0','0') : args[3];
        ArchRootfsInstaller.Spec spec = new ArchRootfsInstaller.Spec(hash, Files.size(Path.of(args[1])), 11, 1);
        Object job = type.getConstructor(Path.class, ArchRootfsInstaller.Spec.class, listenerType).newInstance(files, spec, listener);
        Object source = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{sourceType}, (proxy, method, values) -> {
            if (args[0].equals("open")) throw new IOException("fixture stream cannot open");
            return new FilterInputStream(Files.newInputStream(Path.of(args[1]))) {
                public int read(byte[] bytes, int offset, int length) throws IOException {
                    if (args[0].startsWith("cancel")) {
                        reading.countDown();
                        try { new CountDownLatch(1).await(); }
                        catch (InterruptedException cancelled) {
                            if (args[0].equals("cancel-close")) try { closing.await(); }
                            catch (InterruptedException again) { throw new IOException(again); }
                            throw new java.io.InterruptedIOException("fixture cancelled");
                        }
                    }
                    return super.read(bytes, offset, length);
                }
                public void close() throws IOException {
                    if (args[0].equals("cancel-close")) {
                        closing.countDown();
                        try { Thread.sleep(300); } catch (InterruptedException interrupted) { throw new IOException(interrupted); }
                    }
                    closes.incrementAndGet(); super.close();
                }
            };
        });
        if (!(Boolean)type.getMethod("start", sourceType).invoke(job, source)) throw new AssertionError("first install refused");
        if (args[0].startsWith("cancel")) {
            if (!reading.await(10, TimeUnit.SECONDS)) throw new AssertionError("installer never read selected source");
            if ((Boolean)type.getMethod("start", sourceType).invoke(job, source)) throw new AssertionError("second active install accepted");
            type.getMethod("cancel").invoke(job);
        }
        if (!finished.await(15, TimeUnit.SECONDS)) throw new AssertionError("install job did not terminate");
        String state = last[0].getClass().getField("state").get(last[0]).toString();
        String expected = args[0].equals("accept") ? "READY" : args[0].startsWith("cancel") ? "CANCELLED" : "FAILED";
        if (!state.equals(expected)) throw new AssertionError("incorrect final state " + state);
        if (closes.get() != (args[0].equals("open") ? 0 : 1)) throw new AssertionError("owned stream not closed once");
        try (java.util.stream.Stream<Path> children = Files.list(files)) {
            if (children.anyMatch(path -> path.getFileName().toString().startsWith("omarchy-staging-"))) throw new AssertionError("stage left behind");
        }
        System.out.println("PASS install job " + args[0]);
    }
}
