package dev.loopy.desktop;

import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Exercise the production extractor against independent Python PAX archives. */
public final class ArchTarTests {
    public static void main(String[] args) throws Exception {
        Class<?> parser;
        try { parser = Class.forName("dev.loopy.desktop.ArchTarArchive"); }
        catch (ClassNotFoundException e) { throw new AssertionError("complete Arch PAX extractor is missing", e); }
        Path archive = Path.of(args[1]), destination = Path.of(args[2]);
        long bytes = Long.parseLong(args[3]);
        int entries = Integer.parseInt(args[4]);
        if (args[0].equals("interrupt")) Thread.currentThread().interrupt();
        try (InputStream input = Files.newInputStream(archive)) {
            Object result;
            try {
                result = parser.getMethod("extract", InputStream.class, Path.class, long.class, int.class)
                    .invoke(null, input, destination, bytes, entries);
            } catch (InvocationTargetException e) {
                if (args[0].equals("reject") && e.getCause() instanceof java.io.IOException
                        || args[0].equals("interrupt") && e.getCause() instanceof java.io.InterruptedIOException) {
                    if (Files.exists(destination.getParent().resolve("escape")))
                        throw new AssertionError("archive wrote outside its root");
                    System.out.println("PASS Arch " + args[0]); return;
                }
                throw e;
            }
            if (!args[0].equals("accept")) throw new AssertionError("unsafe archive was accepted");
            if ((int)result.getClass().getField("entries").get(result) != 3
                    || (long)result.getClass().getField("materializedBytes").get(result) != 36)
                throw new AssertionError("payload or hardlink accounting differs");
            Path source = destination.resolve(args[5]);
            if (!Files.readString(source).equals("LOOPY_ARCH_FIXTURE") || !source.toFile().canExecute())
                throw new AssertionError("long UTF-8 payload or executable mode lost");
            if (!Files.readString(destination.resolve("usr/bin/hard-alias")).equals("LOOPY_ARCH_FIXTURE"))
                throw new AssertionError("hardlink materialization lost data");
            if (!Files.isSymbolicLink(destination.resolve("usr/bin/long-alias"))
                    || !destination.resolve("usr/bin/long-alias").toRealPath().equals(source.toRealPath()))
                throw new AssertionError("long symlink differs");
            System.out.println("PASS Arch accept");
        }
    }
}
