package io.pennyproof.sim;

import io.pennyproof.core.ledger.Ledger;
import io.pennyproof.core.log.Entry;
import io.pennyproof.core.raft.Message;
import io.pennyproof.core.raft.Role;

/** Sees everything that happens in a simulated cluster. */
public interface Observer {
    /** @param arrivesAt when it gets there, or -1 when it never does */
    default void sent(int from, int to, Message message, long arrivesAt) {}

    default void roleChanged(int server, Role role, long term) {}

    default void applied(int server, Entry entry, Ledger ledger) {}

    default void stopped(int server, String why) {}

    default void started(int server, boolean refused) {}
}
