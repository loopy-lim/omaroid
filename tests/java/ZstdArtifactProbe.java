package dev.loopy.desktop;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

/** Host JNI verification of a complete public runtime archive without extracting it. */
public final class ZstdArtifactProbe {
    public static void main(String[] args) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long bytes = 0;
        try (InputStream decoded = new ZstdInputStream(Files.newInputStream(Path.of(args[0])),
                                                      ZstdInputStream.MAX_DECODED_BYTES)) {
            byte[] buffer = new byte[65536]; int count;
            while ((count = decoded.read(buffer)) != -1) { bytes += count; digest.update(buffer, 0, count); }
        }
        StringBuilder hash = new StringBuilder();
        for (byte value : digest.digest()) hash.append(String.format("%02x", value & 255));
        System.out.println("{\"decoded_bytes\":" + bytes + ",\"sha256\":\"" + hash + "\"}");
    }
}
