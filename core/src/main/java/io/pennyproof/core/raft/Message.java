package io.pennyproof.core.raft;

import io.pennyproof.core.log.Entry;
import java.util.List;

/** What servers say to each other. */
public sealed interface Message {
    long term();

    /** Asks for a vote. A trial run asks "would you vote for me?" without changing anyone's term. */
    record VoteRequest(long term, boolean trial, long lastIndex, long lastTerm) implements Message {}

    /** Answers a vote request. When granted, {@code term} is the term that was asked about. */
    record VoteReply(long term, boolean trial, boolean granted) implements Message {}

    /** The leader's entries. With none, it is just a heartbeat. */
    record Append(long term, long prevIndex, long prevTerm, List<Entry> entries, long commitIndex, long round)
            implements Message {}

    /** On success {@code index} is the last entry known to match, otherwise the place to try next. */
    record AppendReply(long term, boolean success, long index, long round) implements Message {}

    /** Sent to a server that needs entries the leader has already folded into its snapshot. */
    record Snapshot(long term, long lastIndex, long lastTerm, byte[] state, long round) implements Message {}
}
