package io.pennyproof.sim;

import io.pennyproof.core.ledger.Command;
import io.pennyproof.core.ledger.Ledger;
import io.pennyproof.core.ledger.Receipt;
import io.pennyproof.core.log.Entry;
import io.pennyproof.core.raft.Role;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Watches a cluster from the outside and throws a {@link Violation} the moment a promise is broken. */
public final class Checks implements Observer {
    /** A payment a customer was told about. */
    public record Confirmed(Command command, Receipt receipt) {}

    private final Map<Long, Integer> leaders = new HashMap<>();
    private final Map<Long, Entry> agreed = new HashMap<>();
    private final Map<String, Confirmed> confirmed = new HashMap<>();
    private final List<String> inOrder = new ArrayList<>();
    private long expectedMoney = -1;

    @Override
    public void roleChanged(int server, Role role, long term) {
        if (role != Role.LEADER) return;
        Integer other = leaders.putIfAbsent(term, server);
        if (other != null && other != server) {
            throw new Violation("servers " + (other + 1) + " and " + (server + 1) + " both lead term " + term);
        }
    }

    @Override
    public void applied(int server, Entry entry, Ledger ledger) {
        Entry first = agreed.putIfAbsent(entry.index(), entry);
        if (first != null && (first.term() != entry.term() || !Arrays.equals(first.data(), entry.data()))) {
            throw new Violation("servers disagree about entry " + entry.index());
        }
        if (ledger.held() != ledger.issued()) {
            throw new Violation("server " + (server + 1) + " holds " + ledger.held() + " but issued " + ledger.issued());
        }
        ledger.accounts().forEach((account, cents) -> {
            if (cents < 0) throw new Violation(account + " is below zero");
        });
    }

    /** From here on no money is added, so the total may never change again. */
    public void expectMoney(long cents) {
        expectedMoney = cents;
    }

    public void confirmed(Command command, Receipt receipt) {
        Confirmed before = confirmed.putIfAbsent(command.key(), new Confirmed(command, receipt));
        if (before == null) inOrder.add(command.key());
        else if (before.receipt().number() != receipt.number() || before.receipt().status() != receipt.status()) {
            throw new Violation("payment " + command.key() + " got two different answers");
        }
    }

    public int confirmedCount() {
        return inOrder.size();
    }

    /** A read must include everything that had been confirmed when it was asked for. */
    public void read(int confirmedWhenAsked, Ledger ledger) {
        for (String key : inOrder.subList(0, confirmedWhenAsked)) {
            if (ledger.find(key) == null) throw new Violation("a balance was read without confirmed payment " + key);
        }
        checkMoney(ledger);
    }

    private void checkMoney(Ledger ledger) {
        if (expectedMoney >= 0 && ledger.held() != expectedMoney) {
            throw new Violation("expected " + expectedMoney + " cents but found " + ledger.held());
        }
    }

    /** The full check once everything has settled. */
    public void books(int server, Ledger ledger) {
        String who = "server " + (server + 1);
        String wrong = ledger.audit();
        if (wrong != null) throw new Violation(who + ": " + wrong);
        checkMoney(ledger);
        for (Confirmed payment : confirmed.values()) {
            Ledger.Line line = ledger.find(payment.command().key());
            if (line == null) throw new Violation(who + " lost confirmed payment " + payment.command().key());
            if (line.number() != payment.receipt().number() || line.status() != payment.receipt().status()
                    || !line.command().equals(payment.command())) {
                throw new Violation(who + " changed confirmed payment " + payment.command().key());
            }
        }
        // Count by what the customers asked for, not by our own keys, so a charge under another name shows up.
        Map<String, Integer> charges = new HashMap<>();
        for (Ledger.Line line : ledger.lines()) {
            String asked = line.command().key().split("/", 2)[0];
            if (charges.merge(asked, 1, Integer::sum) > 1) throw new Violation("payment " + asked + " was charged twice");
        }
    }
}
