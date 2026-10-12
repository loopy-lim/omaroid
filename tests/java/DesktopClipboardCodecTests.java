package dev.loopy.desktop;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** A file is either bounded UTF-8 text or a zero-byte clear record. */
public final class DesktopClipboardCodecTests {
    public static void main(String[] args) {
        equal("한글 🌿", DesktopClipboardCodec.decode(DesktopClipboardCodec.encode("한글 🌿")));
        equal("", DesktopClipboardCodec.decode(new byte[0]));
        equal(65536, DesktopClipboardCodec.encode("a".repeat(65536)).length);
        reject(() -> DesktopClipboardCodec.encode("a".repeat(65537)));
        reject(() -> DesktopClipboardCodec.encode("한".repeat(21846))); // byte boundary, not char count
        reject(() -> DesktopClipboardCodec.decode(new byte[]{(byte) 0xc3, 0x28}));
        reject(() -> DesktopClipboardCodec.decode(new byte[]{0}));
        reject(() -> DesktopClipboardCodec.encode("a\0b"));
        byte[] tooLarge = new byte[65537]; Arrays.fill(tooLarge, (byte) 'x');
        reject(() -> DesktopClipboardCodec.decode(tooLarge));
        equal("abc", DesktopClipboardCodec.decode("abc".getBytes(StandardCharsets.UTF_8)));
        equal(true, DesktopClipboardCodec.validToken("12345678-abcd-4abc-8abc-123456789abc"));
        equal(false, DesktopClipboardCodec.validToken("../../other-session"));
        equal(false, DesktopClipboardCodec.validToken(""));
        System.out.println("DesktopClipboardCodec: 13 tests passed");
    }
    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError(expected + " != " + actual);
    }
    private static void reject(Runnable action) {
        try { action.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("invalid clipboard record accepted");
    }
}
