package dev.loopy.desktop;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/** Shared-file protocol: strict UTF-8, empty file clears, no NUL, at most 64 KiB. */
final class DesktopClipboardCodec {
    static final int MAX_BYTES = 65536;
    private static final Pattern TOKEN = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private DesktopClipboardCodec() { }

    static boolean validToken(String token) { return token != null && TOKEN.matcher(token).matches(); }

    static byte[] encode(String text) {
        if (text == null || text.length() > MAX_BYTES || text.indexOf('\0') >= 0)
            throw new IllegalArgumentException("invalid clipboard text");
        try {
            ByteBuffer bytes = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(text));
            if (bytes.remaining() > MAX_BYTES) throw new IllegalArgumentException("clipboard text too large");
            byte[] record = new byte[bytes.remaining()];
            bytes.get(record);
            return record;
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException("clipboard text is not UTF-8 encodable", invalid);
        }
    }

    static String decode(byte[] bytes) {
        if (bytes == null || bytes.length > MAX_BYTES) throw new IllegalArgumentException("clipboard record too large");
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString();
            if (text.indexOf('\0') >= 0) throw new IllegalArgumentException("clipboard record contains NUL");
            return text;
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException("clipboard record is not UTF-8", invalid);
        }
    }
}
