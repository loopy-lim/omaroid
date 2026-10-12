package dev.loopy.desktop;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;

/** Runs the production bounded reader without constructing Android UI objects. */
public final class AndroidAppsRequestTests {
    public static void main(String[] arguments) throws Exception {
        Method read = AndroidApps.class.getDeclaredMethod("readRequest", Path.class);
        read.setAccessible(true);
        Path folder = Files.createTempDirectory("loopy-app-request-");
        try {
            Path request = folder.resolve("request");
            Files.write(request, "launch\tpackage/Activity\n한글🙂".getBytes(StandardCharsets.UTF_8));
            check(read(read, request).equals("launch\tpackage/Activity\n한글🙂"), "UTF-8 request changed");
            byte[] limit = new byte[4096]; Arrays.fill(limit, (byte) 'x');
            Files.write(request, limit);
            check(read(read, request).length() == 4096, "exact limit rejected");
            Files.write(request, new byte[4097]);
            reject(read, request, "oversized request accepted");
            Files.write(request, new byte[]{(byte) 0xc3, 0x28});
            reject(read, request, "malformed UTF-8 accepted");
            Files.write(request, "browser".getBytes(StandardCharsets.UTF_8));
            Path link = folder.resolve("link"); Files.createSymbolicLink(link, request);
            reject(read, link, "symbolic link followed");
            System.out.println("PASS Android app request reader: 5 cases");
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(folder)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.delete(path);
            }
        }
    }
    private static String read(Method method, Path path) throws Exception {
        try { return (String) method.invoke(null, path); }
        catch (InvocationTargetException error) {
            if (error.getCause() instanceof IOException) throw (IOException) error.getCause();
            throw error;
        }
    }
    private static void reject(Method method, Path path, String message) throws Exception {
        try { read(method, path); }
        catch (IOException expected) { return; }
        throw new AssertionError(message);
    }
    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
