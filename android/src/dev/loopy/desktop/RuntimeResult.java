package dev.loopy.desktop;

public final class RuntimeResult {
    public final int exitCode;
    public final String stdout;
    public final String stderr;
    public final boolean timedOut;
    public final boolean truncated;

    RuntimeResult(int exitCode, String stdout, String stderr, boolean timedOut, boolean truncated) {
        this.exitCode = exitCode;
        this.stdout = stdout;
        this.stderr = stderr;
        this.timedOut = timedOut;
        this.truncated = truncated;
    }
}
