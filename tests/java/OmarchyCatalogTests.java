package dev.loopy.desktop;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class OmarchyCatalogTests {
    public static void main(String[] args) throws Exception {
        Class<?> catalog;
        try { catalog = Class.forName("dev.loopy.desktop.OmarchyRuntimeCatalog"); }
        catch (ClassNotFoundException missing) { throw new AssertionError("trusted Omarchy catalog reader is missing", missing); }
        int[] closes = {0};
        ByteArrayInputStream input = new ByteArrayInputStream(Files.readAllBytes(Path.of(args[1]))) {
            public void close() { closes[0]++; }
        };
        try {
            Object parsed = catalog.getMethod("read", java.io.InputStream.class).invoke(null, input);
            if (args[0].equals("reject")) throw new AssertionError("invalid trusted descriptor accepted");
            Object spec = catalog.getField("spec").get(parsed);
            if (spec.getClass().getField("archiveBytes").getLong(spec) != 2619367366L
                    || spec.getClass().getField("materializedBytes").getLong(spec) != 8557922249L
                    || spec.getClass().getField("entries").getInt(spec) != 254715
                    || catalog.getField("packages").getInt(parsed) != 921)
                throw new AssertionError("large image dimensions were truncated");
        } catch (InvocationTargetException failure) {
            if (!args[0].equals("reject") || !(failure.getCause() instanceof IOException)) throw failure;
        }
        if (closes[0] != 1) throw new AssertionError("catalog stream must close exactly once");
        System.out.println("PASS catalog " + args[0]);
    }
}
