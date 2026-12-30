package io.pennyproof.core.log;

import java.io.IOException;

/** One append-only file. The real one is a file on disk, the simulated one can crash, tear and rot. */
public interface Disk {
    /** The whole file, or an empty array when there is none yet. */
    byte[] read() throws IOException;

    /** Adds bytes to the end. They may be lost in a crash until {@link #sync()} returns. */
    void append(byte[] bytes) throws IOException;

    void sync() throws IOException;

    /** Swaps the whole file for new contents, durably. After a crash the file is all old or all new. */
    void replace(byte[] bytes) throws IOException;
}
