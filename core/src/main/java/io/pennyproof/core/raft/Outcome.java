package io.pennyproof.core.raft;

/** How a request to a server ended. */
public sealed interface Outcome {
    /** Saved by a majority and applied. */
    record Done(byte[] result) implements Outcome {}

    /** Nothing was done. {@code leader} is who to ask instead, or -1 when there isn't one we know of. */
    record NotLeader(int leader) implements Outcome {}

    /** It may or may not go through. Sending it again with the same key is safe and gives the real answer. */
    record Unknown() implements Outcome {}
}
