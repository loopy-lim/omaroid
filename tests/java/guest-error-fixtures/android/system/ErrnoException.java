package android.system;

public final class ErrnoException extends Exception {
    public ErrnoException(String operation, int errno) { super(operation + ": " + errno); }
}
