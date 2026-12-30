package io.pennyproof.server;

import io.pennyproof.core.ledger.Ledger;
import io.pennyproof.core.raft.RaftNode;
import io.pennyproof.core.raft.Role;
import io.prometheus.metrics.core.metrics.Counter;
import io.prometheus.metrics.core.metrics.Gauge;
import io.prometheus.metrics.core.metrics.Histogram;

/** What Prometheus reads. */
final class Metrics {
    private static final Gauge LEADING = gauge("pennyproof_leading", "1 when this server leads");
    private static final Gauge TERM = gauge("pennyproof_term", "Current election term");
    private static final Gauge CONFIRMED = gauge("pennyproof_confirmed_index", "Last confirmed log entry");
    private static final Gauge ISSUED = gauge("pennyproof_issued_cents", "Money handed out");
    private static final Gauge HELD = gauge("pennyproof_held_cents", "Money customers hold. Always equals issued");
    private static final Gauge QUEUE = gauge("pennyproof_queue", "Work waiting for the server's thread");
    static final Counter ELECTIONS = Counter.builder().name("pennyproof_elections_won_total")
            .help("Elections this server has won").register();
    static final Counter REQUESTS = Counter.builder().name("pennyproof_requests_total").labelNames("result")
            .help("Answered requests").register();
    static final Histogram CONFIRM = Histogram.builder().name("pennyproof_confirm_seconds").classicOnly()
            .classicUpperBounds(.001, .0025, .005, .01, .025, .05, .1, .25, .5, 1, 2.5)
            .help("Time from receiving a request to confirming it").register();
    static final Histogram SAVE = Histogram.builder().name("pennyproof_flush_seconds").classicOnly()
            .classicUpperBounds(.0005, .001, .0025, .005, .01, .025, .05, .1, .25)
            .help("Time to save, confirm and send one batch").register();

    private Metrics() {}

    private static Gauge gauge(String name, String help) {
        return Gauge.builder().name(name).help(help).register();
    }

    static void look(RaftNode node, Ledger ledger, int waiting) {
        LEADING.set(node.role() == Role.LEADER ? 1 : 0);
        TERM.set(node.term());
        CONFIRMED.set(node.commitIndex());
        ISSUED.set(ledger.issued());
        HELD.set(ledger.held());
        QUEUE.set(waiting);
    }
}
