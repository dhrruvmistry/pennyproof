package io.pennyproof.core.ledger;

import io.pennyproof.core.raft.StateMachine;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Double-entry books in whole cents. Every amount leaves one account and enters another, so all balances always add up
 * to zero. Only the system's cash account may go below zero, and by exactly the money that has been handed out.
 */
public final class Ledger implements StateMachine {
    public static final String CASH = "@cash";
    public static final long MAX_CENTS = 1_000_000_000_000L;
    private static final int MAX_TEXT = 100;

    /** One line in the books. Refused requests are kept too, so that repeating one gives the same answer. */
    public record Line(long number, Command command, Receipt.Status status) {}

    private final Map<String, Long> balances = new TreeMap<>();
    private final Map<String, Line> byKey = new HashMap<>();
    private final List<Line> lines = new ArrayList<>();

    public Ledger() {
        balances.put(CASH, 0L);
    }

    @Override
    public byte[] apply(byte[] command) {
        return apply(Command.decode(command)).encode();
    }

    public Receipt apply(Command command) {
        Line before = byKey.get(command.key());
        if (before != null) {
            return before.command().equals(command) ? new Receipt(before.status(), before.number(), true)
                    : new Receipt(Receipt.Status.KEY_REUSED, 0, false);
        }
        if (!isName(command.key())) return new Receipt(Receipt.Status.INVALID, 0, false);
        Line line = new Line(lines.size() + 1L, command, execute(command));
        lines.add(line);
        byKey.put(command.key(), line);
        return new Receipt(line.status(), line.number(), false);
    }

    private Receipt.Status execute(Command command) {
        return switch (command) {
            case Command.Open c -> {
                if (!isName(c.account()) || c.account().startsWith("@")) yield Receipt.Status.INVALID;
                yield balances.putIfAbsent(c.account(), 0L) == null ? Receipt.Status.OK : Receipt.Status.ACCOUNT_EXISTS;
            }
            case Command.Deposit c -> move(CASH, c.account(), c.cents());
            case Command.Pay c -> c.from().equals(CASH) ? Receipt.Status.INVALID : move(c.from(), c.to(), c.cents());
        };
    }

    private Receipt.Status move(String debit, String credit, long cents) {
        if (cents <= 0 || cents > MAX_CENTS || debit.equals(credit) || credit.equals(CASH)) {
            return Receipt.Status.INVALID;
        }
        Long from = balances.get(debit);
        Long to = balances.get(credit);
        if (from == null || to == null) return Receipt.Status.NO_SUCH_ACCOUNT;
        if (!debit.equals(CASH) && from < cents) return Receipt.Status.NOT_ENOUGH_MONEY;
        if (from < Long.MIN_VALUE + cents || to > Long.MAX_VALUE - cents) return Receipt.Status.INVALID;
        balances.put(debit, from - cents);
        balances.put(credit, to + cents);
        return Receipt.Status.OK;
    }

    private static boolean isName(String text) {
        return !text.isBlank() && text.length() <= MAX_TEXT;
    }

    /** All customer accounts and their balances. */
    public Map<String, Long> accounts() {
        Map<String, Long> customers = new TreeMap<>(balances);
        customers.remove(CASH);
        return customers;
    }

    /** A customer's balance, or null when there is no such customer. */
    public Long balance(String account) {
        return account.equals(CASH) ? null : balances.get(account);
    }

    public List<Line> lines() {
        return Collections.unmodifiableList(lines);
    }

    public Line find(String key) {
        return byKey.get(key);
    }

    /** All the money ever handed out. */
    public long issued() {
        return -balances.get(CASH);
    }

    /** All the money customers hold. Must equal {@link #issued()}. */
    public long held() {
        return balances.entrySet().stream().filter(e -> !e.getKey().equals(CASH)).mapToLong(Map.Entry::getValue).sum();
    }

    /** Adds the books up again from the first line. Returns what is wrong, or null when everything is right. */
    public String audit() {
        Ledger again = new Ledger();
        for (Line line : lines) {
            if (again.apply(line.command()).status() != line.status()) return "line " + line.number() + " changed";
        }
        if (!again.balances.equals(balances)) return "balances don't match the lines";
        if (issued() != held()) return "issued " + issued() + " but customers hold " + held();
        for (Map.Entry<String, Long> account : accounts().entrySet()) {
            if (account.getValue() < 0) return account.getKey() + " is below zero";
        }
        return null;
    }

    /** The lines are the truth and balances follow from them, so a snapshot is just the lines. */
    @Override
    public byte[] snapshot() {
        List<byte[]> commands = lines.stream().map(line -> line.command().encode()).toList();
        ByteBuffer out = ByteBuffer.allocate(commands.stream().mapToInt(c -> 4 + c.length).sum());
        for (byte[] command : commands) out.putInt(command.length).put(command);
        return out.array();
    }

    @Override
    public void restore(byte[] snapshot) {
        balances.clear();
        balances.put(CASH, 0L);
        byKey.clear();
        lines.clear();
        ByteBuffer in = ByteBuffer.wrap(snapshot);
        while (in.hasRemaining()) {
            byte[] command = new byte[in.getInt()];
            in.get(command);
            apply(Command.decode(command));
        }
    }
}
