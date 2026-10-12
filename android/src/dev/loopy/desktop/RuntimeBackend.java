package dev.loopy.desktop;

import java.util.List;

/** A user-owned guest runs until it exits or its owner explicitly closes it. */
public interface RuntimeBackend extends AutoCloseable {
    RuntimeResult runPersistent(List<String> command) throws Exception;
    @Override void close();
}
