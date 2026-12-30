package io.pennyproof.core.raft;

/**
 * @param heartbeat     milliseconds between a leader's heartbeats
 * @param election      a follower waits between one and two of these without a leader before standing itself
 * @param snapshotEvery fewest applied entries between snapshots
 * @param maxBatch      most entries in one message
 */
public record RaftConfig(long heartbeat, long election, int snapshotEvery, int maxBatch) {
    public static final RaftConfig DEFAULT = new RaftConfig(50, 300, 10_000, 1_000);
}
