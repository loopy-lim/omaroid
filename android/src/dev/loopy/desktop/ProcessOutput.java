package dev.loopy.desktop;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;

/** Drain even after the retention limit, preventing a child pipe from blocking. */
final class ProcessOutput implements Callable<ProcessOutput> {
    static final int LIMIT = 1024 * 1024;
    private final InputStream input;
    String text = "";
    boolean truncated;
    IOException error;

    ProcessOutput(InputStream input) { this.input = input; }

    @Override public ProcessOutput call() throws Exception {
        ByteArrayOutputStream retained = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int got;
        try {
            while ((got = input.read(buffer)) != -1) {
                int keep = Math.min(got, LIMIT - retained.size());
                retained.write(buffer, 0, keep);
                if (keep < got) truncated = true;
            }
        } catch (IOException interruptedByStop) {
            error = interruptedByStop;
        }
        text = new String(retained.toByteArray(), StandardCharsets.UTF_8);
        return this;
    }
}
