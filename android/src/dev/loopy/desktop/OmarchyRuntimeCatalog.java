package dev.loopy.desktop;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Reads the trusted APK asset only; document providers never supply metadata. */
public final class OmarchyRuntimeCatalog {
    private static final Set<String> KEYS = new HashSet<>(Arrays.asList("schema", "id", "name", "release",
        "architecture", "format", "omarchy_commit", "archive_sha256", "archive_bytes", "materialized_bytes",
        "entries", "packages", "original_requests"));
    public final String id, name, release, commit;
    public final int packages;
    public final ArchRootfsInstaller.Spec spec;

    private OmarchyRuntimeCatalog(Map<String, String> fields) throws IOException {
        try {
            String hash = fields.get("archive_sha256");
            if (!fields.get("schema").equals("1") || !fields.get("architecture").equals("arm64-v8a")
                    || !fields.get("format").equals("zstd-pax") || !fields.get("original_requests").equals("158")
                    || !hash.matches("[0-9a-f]{64}") || !fields.get("omarchy_commit").matches("[0-9a-f]{40}")
                    || !fields.get("release").matches("[A-Za-z0-9._-]{1,64}")
                    || !fields.get("id").equals("omarchy-" + hash.substring(0, 16)))
                throw new IOException("Unsupported or inconsistent Omarchy catalog");
            id = fields.get("id"); name = fields.get("name"); release = fields.get("release"); commit = fields.get("omarchy_commit");
            if (name.isEmpty() || name.length() > 120) throw new IOException("Invalid runtime name");
            for (int i = 0; i < name.length(); i++) if (Character.isISOControl(name.charAt(i))) throw new IOException("Invalid runtime name");
            packages = Math.toIntExact(number(fields.get("packages")));
            if (packages < 158 || packages > 300000) throw new IOException("Invalid runtime package inventory");
            spec = new ArchRootfsInstaller.Spec(hash, number(fields.get("archive_bytes")),
                number(fields.get("materialized_bytes")), Math.toIntExact(number(fields.get("entries"))));
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            throw new IOException("Invalid runtime dimensions", invalid);
        }
    }

    public static OmarchyRuntimeCatalog read(InputStream trustedAsset) throws IOException {
        byte[] bytes;
        try (InputStream owned = trustedAsset; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[1024]; int count;
            while ((count = owned.read(chunk)) != -1) {
                if (count == 0) throw new IOException("Catalog made no read progress");
                if (count > 4096 - output.size()) throw new IOException("Runtime catalog exceeds byte budget");
                output.write(chunk, 0, count);
            }
            bytes = output.toByteArray();
        }
        String content = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        Map<String, String> fields = new HashMap<>();
        String[] lines = content.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.isEmpty() && i == lines.length - 1) continue;
            int split = line.indexOf('=');
            if (split <= 0) throw new IOException("Malformed runtime catalog record");
            String key = line.substring(0, split), value = line.substring(split + 1);
            if (!KEYS.contains(key) || fields.put(key, value) != null) throw new IOException("Unknown or duplicate catalog key");
        }
        if (!fields.keySet().equals(KEYS)) throw new IOException("Incomplete runtime catalog");
        return new OmarchyRuntimeCatalog(fields);
    }

    private static long number(String value) {
        if (!value.matches("[0-9]{1,20}")) throw new IllegalArgumentException("Invalid decimal inventory");
        return Long.parseLong(value);
    }
}
