package io.pennyproof.core.raft;

/** What the log drives. The same commands in the same order must always give the same state. */
public interface StateMachine {
    byte[] apply(byte[] command);

    byte[] snapshot();

    /** Goes back to a snapshot. An empty one means the very beginning. */
    void restore(byte[] snapshot);
}
