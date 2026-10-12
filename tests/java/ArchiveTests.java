import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;

/** The archive parser must reject writes through malicious paths or links. */
public final class ArchiveTests {
    private static Class<?> extractor;

    public static void main(String[] args) throws Exception {
        try {
            extractor = Class.forName("dev.loopy.desktop.TarArchive");
        } catch (ClassNotFoundException missing) {
            throw new AssertionError("safe rootfs extraction is not implemented", missing);
        }
        validFileAndLinks();
        rejectTraversal();
        rejectSymlinkEscape();
        rejectWriteThroughSymlink();
        rejectTruncatedBody();
        rejectCorruptHeader();
        rejectLargeHeaderAtDefaultLimit();
        acceptLargeHeaderAtVerifiedRootfsLimit();
        rejectLimitAboveVerifiedRootfsMaximum();
        rejectHeaderAboveVerifiedRootfsLimit();
        hardLinkCopiesCountAgainstBudget();
        selectedDataDoesNotInstallOtherPayloads();
        selectedDataHasSeparateBudget();
        selectedDataRejectsLinks();
        System.out.println("PASS archive safety: 14 scenarios");
    }

    private static void selectedDataDoesNotInstallOtherPayloads() throws Exception {
        Path root = Files.createTempDirectory("loopy-selected-test-");
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        entry(tar, "bin/tool", '0', "binary".getBytes(StandardCharsets.UTF_8), "");
        entry(tar, "profiles/zshrc", '0', "profile".getBytes(StandardCharsets.UTF_8), "");
        selected(tar.toByteArray(), root, 8);
        require(!Files.exists(root.resolve("bin")), "selected profile installed another runtime payload");
        require(Files.readString(root.resolve("profiles/zshrc")).equals("profile"), "selected profile data lost");
    }

    private static void selectedDataHasSeparateBudget() throws Exception {
        Path root = Files.createTempDirectory("loopy-selected-test-");
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        entry(tar, "profiles/zshrc", '0', new byte[9], "");
        try { selected(tar.toByteArray(), root, 8); }
        catch (java.io.IOException expected) {
            require(expected.getMessage().contains("selected profile exceeds"), "selected budget failed elsewhere");
            require(!Files.exists(root.resolve("profiles/zshrc")), "selected budget wrote an oversized profile");
            return;
        }
        throw new AssertionError("selected data escaped its separate budget");
    }

    private static void selectedDataRejectsLinks() throws Exception {
        Path root = Files.createTempDirectory("loopy-selected-test-");
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        entry(tar, "profiles/zshrc", '2', new byte[0], "/user-home/.zshrc");
        try { selected(tar.toByteArray(), root, 8); }
        catch (java.io.IOException expected) {
            require(!Files.exists(root.resolve("profiles/zshrc"), java.nio.file.LinkOption.NOFOLLOW_LINKS), "selected link published");
            return;
        }
        throw new AssertionError("selected profile accepted a link");
    }

    private static void selected(byte[] tar, Path root, long budget) throws Exception {
        try {
            java.util.function.Predicate<String> filter = name -> name.startsWith("profiles/");
            extractor.getMethod("extractSelected", java.io.InputStream.class, Path.class, long.class, long.class,
                java.util.function.Predicate.class).invoke(null, new ByteArrayInputStream(tar), root, 1024L, budget, filter);
        } catch (InvocationTargetException wrapped) {
            if (wrapped.getCause() instanceof Exception) throw (Exception) wrapped.getCause();
            throw wrapped;
        }
    }

    private static void validFileAndLinks() throws Exception {
        Path root = Files.createTempDirectory("loopy-archive-test-");
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        entry(tar, "bin/tool", '0', "hello".getBytes(StandardCharsets.UTF_8), "");
        entry(tar, "bin/sh", '2', new byte[0], "/bin/tool");
        entry(tar, "bin/copy", '1', new byte[0], "bin/tool");
        extract(tar.toByteArray(), root);
        require("hello".equals(new String(Files.readAllBytes(root.resolve("bin/sh")), StandardCharsets.UTF_8)), "absolute guest links must stay inside rootfs");
        require(java.util.Arrays.equals(Files.readAllBytes(root.resolve("bin/tool")), Files.readAllBytes(root.resolve("bin/copy"))), "hard link payload lost");
        require(!Files.isSameFile(root.resolve("bin/tool"), root.resolve("bin/copy")), "Android payload must not require hard-link permission");
        require(Files.isExecutable(root.resolve("bin/copy")), "materialized executable lost its mode");
    }

    private static void hardLinkCopiesCountAgainstBudget() throws Exception {
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        entry(tar, "tool", '0', new byte[8], "");
        entry(tar, "alias", '1', new byte[0], "tool");
        Path root = Files.createTempDirectory("loopy-archive-test-");
        try {
            extract(tar.toByteArray(), root, 8);
        } catch (java.io.IOException expected) {
            require(expected.getMessage().contains("limit"), "hard link failed for a different reason");
            require(!Files.exists(root.resolve("alias")), "oversized hard link copy was written");
            return;
        }
        throw new AssertionError("hard link materialization escaped extraction budget");
    }

    private static void rejectTraversal() throws Exception {
        Path root = Files.createTempDirectory("loopy-archive-test-");
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        entry(tar, "../outside", '0', new byte[]{1}, "");
        rejected(tar.toByteArray(), root);
        require(!Files.exists(root.getParent().resolve("outside")), "archive escaped destination");
    }

    private static void rejectSymlinkEscape() throws Exception {
        Path root = Files.createTempDirectory("loopy-archive-test-");
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        entry(tar, "bad", '2', new byte[0], "../../outside");
        rejected(tar.toByteArray(), root);
    }

    private static void rejectWriteThroughSymlink() throws Exception {
        Path root = Files.createTempDirectory("loopy-archive-test-");
        Files.createSymbolicLink(root.resolve("linked"), root.getParent());
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        entry(tar, "linked/outside", '0', new byte[]{1}, "");
        rejected(tar.toByteArray(), root);
    }

    private static void rejectTruncatedBody() throws Exception {
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        entry(tar, "file", '0', "hello".getBytes(StandardCharsets.UTF_8), "");
        byte[] cut = java.util.Arrays.copyOf(tar.toByteArray(), 514);
        rejected(cut, Files.createTempDirectory("loopy-archive-test-"));
    }

    private static void rejectCorruptHeader() throws Exception {
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        entry(tar, "file", '0', new byte[]{1}, "");
        byte[] bytes = tar.toByteArray();
        bytes[0] ^= 1;
        rejected(bytes, Files.createTempDirectory("loopy-archive-test-"));
    }

    private static void rejectLargeHeaderAtDefaultLimit() throws Exception {
        byte[] tar = headerOnly("large", 257L * 1024 * 1024);
        Path root = Files.createTempDirectory("loopy-archive-test-");
        rejected(tar, root);
        require(!Files.exists(root.resolve("large")), "default limit wrote an oversized file");
    }

    private static void acceptLargeHeaderAtVerifiedRootfsLimit() throws Exception {
        byte[] tar = headerOnly("large", 257L * 1024 * 1024);
        Path root = Files.createTempDirectory("loopy-archive-test-");
        try {
            extract(tar, root, 512L * 1024 * 1024);
        } catch (java.io.EOFException expected) {
            require(expected.getMessage().contains("body"), "large header was rejected before body read");
            return;
        }
        throw new AssertionError("truncated body was accepted");
    }

    private static void rejectLimitAboveVerifiedRootfsMaximum() throws Exception {
        Path root = Files.createTempDirectory("loopy-archive-test-");
        try {
            extract(headerOnly("file", 0), root, 1025L * 1024 * 1024);
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("unbounded extraction limit was accepted");
    }

    private static void rejectHeaderAboveVerifiedRootfsLimit() throws Exception {
        Path root = Files.createTempDirectory("loopy-archive-test-");
        try {
            extract(headerOnly("large", 512L * 1024 * 1024 + 1), root, 512L * 1024 * 1024);
        } catch (java.io.IOException expected) {
            require(expected.getMessage().contains("limit"), "oversized header failed for another reason");
            require(!Files.exists(root.resolve("large")), "oversized header created a file");
            return;
        }
        throw new AssertionError("header above 512 MiB was accepted");
    }

    private static byte[] headerOnly(String name, long size) throws Exception {
        byte[] header = new byte[512];
        field(header, 0, 100, name);
        field(header, 100, 8, "0000755");
        field(header, 124, 12, String.format("%011o", size));
        java.util.Arrays.fill(header, 148, 156, (byte) ' ');
        header[156] = '0';
        field(header, 257, 6, "ustar");
        int sum = 0;
        for (byte b : header) sum += b & 255;
        field(header, 148, 8, String.format("%06o", sum));
        return header;
    }

    private static void rejected(byte[] tar, Path root) throws Exception {
        try {
            extract(tar, root);
        } catch (java.io.IOException expected) {
            return;
        }
        throw new AssertionError("unsafe or malformed archive was accepted");
    }

    private static void extract(byte[] tar, Path root) throws Exception {
        try {
            extractor.getMethod("extract", java.io.InputStream.class, Path.class)
                .invoke(null, new ByteArrayInputStream(tar), root);
        } catch (InvocationTargetException wrapped) {
            if (wrapped.getCause() instanceof Exception) throw (Exception) wrapped.getCause();
            throw wrapped;
        }
    }

    private static void extract(byte[] tar, Path root, long maxBytes) throws Exception {
        try {
            extractor.getMethod("extract", java.io.InputStream.class, Path.class, long.class)
                .invoke(null, new ByteArrayInputStream(tar), root, maxBytes);
        } catch (InvocationTargetException wrapped) {
            if (wrapped.getCause() instanceof Exception) throw (Exception) wrapped.getCause();
            throw wrapped;
        }
    }

    private static void entry(ByteArrayOutputStream out, String name, char kind, byte[] body, String link) throws Exception {
        byte[] header = new byte[512];
        field(header, 0, 100, name);
        field(header, 100, 8, "0000755");
        field(header, 124, 12, String.format("%011o", body.length));
        java.util.Arrays.fill(header, 148, 156, (byte) ' ');
        header[156] = (byte) kind;
        field(header, 157, 100, link);
        field(header, 257, 6, "ustar");
        int sum = 0;
        for (byte b : header) sum += b & 255;
        field(header, 148, 8, String.format("%06o", sum));
        out.write(header);
        out.write(body);
        out.write(new byte[(512 - body.length % 512) % 512]);
    }

    private static void field(byte[] header, int start, int length, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(bytes, 0, header, start, Math.min(bytes.length, length - 1));
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
