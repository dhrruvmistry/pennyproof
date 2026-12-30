package io.pennyproof.live;

import io.pennyproof.core.ledger.Command;
import io.pennyproof.core.ledger.Ledger;
import io.pennyproof.core.ledger.Receipt;
import io.pennyproof.core.log.Entry;
import io.pennyproof.core.raft.Message;
import io.pennyproof.core.raft.Outcome;
import io.pennyproof.core.raft.RaftConfig;
import io.pennyproof.core.raft.RaftNode;
import io.pennyproof.core.raft.Role;
import io.pennyproof.sim.Checks;
import io.pennyproof.sim.Observer;
import io.pennyproof.sim.SimCluster;
import io.pennyproof.sim.Violation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * One visitor's private cluster: the real protocol and ledger on a simulated network, slowed down enough to watch. Not
 * safe for use by several threads at once.
 */
public final class Playground {
    public static final int SERVERS = 5;
    public static final List<String> PEOPLE = List.of("Ana", "Ben", "Chloe", "Dev");
    public static final long EACH = 250_000;
    private static final RaftConfig SLOW = new RaftConfig(700, 2_400, 500, 50);
    private static final SimCluster.Network CALM = new SimCluster.Network(240, 420, 0, 0);
    private static final SimCluster.Network LOSSY = new SimCluster.Network(240, 700, 0.3, 0);
    private static final long RETRY = 1_600, AUTOPAY = 1_500, RESTART = 2_500;
    private static final int MOST_WAITING = 6, REPEATS = 100;

    private static final class Payment {
        final int id;
        final long at;
        final Command.Pay command;
        int copies = 1;
        String state = "waiting";
        long number;

        Payment(int id, long at, Command.Pay command) {
            this.id = id;
            this.at = at;
            this.command = command;
        }

        boolean waiting() {
            return state.equals("waiting");
        }
    }

    private final Random random;
    private final Checks checks = new Checks();
    private final SimCluster cluster;
    private final List<Frame.Flight> flights = new ArrayList<>();
    private final List<Frame.Note> notes = new ArrayList<>();
    private final Map<Integer, Payment> changed = new LinkedHashMap<>();
    private final List<Payment> waiting = new ArrayList<>();
    private final Role[] roles = new Role[SERVERS];
    private Payment last;
    private int payments;
    private int guess;
    private boolean ready;
    private boolean autopay = true;
    private boolean losing;
    private boolean noMajorityTold;
    private String broken;
    private long actual;
    private Map<String, Long> balances = Map.of();

    public Playground(long seed) {
        random = new Random(seed);
        cluster = new SimCluster(SERVERS, random.nextLong(), SLOW, new SimCluster.Network(1, 5, 0, 0), new Watcher(),
                null);
        // Hire the leader and fund the accounts out of sight, so a visitor arrives at a working system.
        for (String person : PEOPLE) {
            quietly(new Command.Open("open-" + person, person));
            quietly(new Command.Deposit("deposit-" + person, person, EACH));
        }
        checks.expectMoney(EACH * PEOPLE.size());
        cluster.network(CALM);
        flights.clear();
        notes.clear();
        ready = true;
        note("good", "Five servers are running. Server " + (guess + 1) + " leads and copies every payment to the others.");
        cluster.after(600, this::autopay);
        look();
    }

    private void quietly(Command command) {
        boolean[] done = new boolean[1];
        for (int i = 0; !done[0]; i++) {
            if (i > 10_000) throw new IllegalStateException("the cluster never got going");
            int target = i % SERVERS;
            cluster.send(target, command, outcome -> {
                if (!(outcome instanceof Outcome.Done d)) return;
                checks.confirmed(command, Receipt.decode(d.result()));
                guess = target;
                done[0] = true;
            });
            cluster.runUntil(cluster.now() + 50);
        }
    }

    // What the visitor can do

    public void kill(int server) {
        if (!cluster.isUp(server)) return;
        boolean leading = cluster.node(server).role() == Role.LEADER;
        cluster.stop(server, "killed");
        roles[server] = null;
        note("bad", leading ? "You killed Server " + (server + 1) + ", the leader. The others will notice the silence and vote."
                : "You killed Server " + (server + 1) + ". It wasn't leading, so payments carry on.");
        if (up() == 2) note("warn", "Only two servers are left. That's no majority, so new payments have to wait.");
    }

    public void start(int server) {
        if (cluster.isUp(server)) return;
        cluster.start(server);
        note("info", "Server " + (server + 1) + " is back. It reads its own log, then the leader sends what it missed.");
    }

    /** Cuts the network in two, with these servers on one side. */
    public void split(List<Integer> side) {
        int[] groups = new int[SERVERS];
        side.stream().filter(i -> i >= 0 && i < SERVERS).forEach(i -> groups[i] = 1);
        int smaller = (int) side.stream().distinct().count();
        if (smaller == 0 || smaller == SERVERS) return;
        cluster.split(groups);
        note("bad", "You cut the network. Servers " + names(groups, 1) + " can't reach " + names(groups, 0) + ".");
    }

    public void heal() {
        if (!isSplit()) return;
        cluster.split(new int[SERVERS]);
        note("good", "The network is whole again. Servers that fell behind now catch up.");
    }

    public void loseMessages(boolean on) {
        if (losing == on) return;
        losing = on;
        cluster.network(on ? LOSSY : CALM);
        note(on ? "bad" : "good", on ? "Now about a third of all messages get lost on the way."
                : "Messages arrive reliably again.");
    }

    public void pay() {
        if (waiting.size() >= 2 * MOST_WAITING) return;
        last = newPayment();
        attempt(last);
    }

    /** Sends one payment a hundred times, all under the same key. */
    public void repeat() {
        if (waiting.size() >= 2 * MOST_WAITING) return;
        Payment payment = newPayment();
        payment.copies = REPEATS;
        note("info", "You sent the same " + euros(payment.command.cents()) + " payment " + REPEATS + " times.");
        for (int i = 1; i < REPEATS; i++) cluster.after(random.nextLong(900), () -> submit(payment));
        attempt(payment);
    }

    public void crashEverything() {
        note("bad", "You crashed all five servers at once. All that's left is what they saved.");
        for (int i = 0; i < SERVERS; i++) {
            int server = i;
            cluster.stop(i, "killed");
            roles[i] = null;
            cluster.after(RESTART + 300L * i, () -> cluster.start(server));
        }
        cluster.after(RESTART, () -> note("info", "The servers start again, each reading its own log."));
    }

    public void autopay(boolean on) {
        autopay = on;
    }

    // Payments

    private void autopay() {
        if (autopay && waiting.size() < MOST_WAITING) pay();
        cluster.after(AUTOPAY, this::autopay);
    }

    private Payment newPayment() {
        // Mostly what people can afford, so refusals are the exception.
        int from = random.nextInt(PEOPLE.size());
        int to = (from + 1 + random.nextInt(PEOPLE.size() - 1)) % PEOPLE.size();
        int id = ++payments;
        Payment payment = new Payment(id, cluster.now(), new Command.Pay("pay-" + id, PEOPLE.get(from), PEOPLE.get(to),
                100 + random.nextInt(24_900)));
        waiting.add(payment);
        changed.put(id, payment);
        return payment;
    }

    /** Keeps trying until there is a real answer. The key makes that safe. */
    private void attempt(Payment payment) {
        if (!payment.waiting()) return;
        submit(payment);
        cluster.after(RETRY, () -> {
            if (!payment.waiting()) return;
            // Nobody answered. Try someone else.
            guess = (guess + 1) % SERVERS;
            attempt(payment);
        });
    }

    private void submit(Payment payment) {
        int target = guess;
        cluster.send(target, payment.command, outcome -> {
            switch (outcome) {
                case Outcome.Done d -> {
                    guess = target;
                    settle(payment, Receipt.decode(d.result()));
                }
                case Outcome.NotLeader n -> {
                    if (n.leader() >= 0 && n.leader() != target) guess = n.leader();
                }
                case Outcome.Unknown u -> {
                    if (payment.waiting()) {
                        note("warn", "Payment " + payment.id + " was cut off before a majority had it. It's sent again "
                                + "with the same key, so it can't be charged twice.");
                    }
                }
            }
        });
    }

    private void settle(Payment payment, Receipt receipt) {
        checks.confirmed(payment.command, receipt);
        if (!payment.waiting()) return;
        payment.state = receipt.status() == Receipt.Status.OK ? "confirmed" : "declined";
        payment.number = receipt.number();
        waiting.remove(payment);
        changed.put(payment.id, payment);
        if (payment.copies > 1) {
            note("good", payment.state.equals("confirmed")
                    ? REPEATS + " copies arrived and " + payment.command.from() + " was charged once."
                    : REPEATS + " copies arrived. All were declined, because there wasn't enough money.");
        }
        noMajorityTold = false;
    }

    // Time passing

    /** Moves on by this many milliseconds and says what happened. */
    public Frame advance(long millis) {
        if (broken == null) {
            try {
                cluster.runUntil(cluster.now() + millis);
                look();
            } catch (Violation e) {
                broken = e.getMessage();
                note("bad", "A promise was broken: " + broken);
            }
        }
        Payment stuck = waiting.isEmpty() ? null : waiting.getFirst();
        if (stuck != null && !noMajorityTold && cluster.now() - stuck.at > 5_000 && biggestGroup() < 3) {
            noMajorityTold = true;
            note("warn", "No three servers can reach each other, so nobody confirms anything. Waiting beats guessing.");
        }
        Frame frame = new Frame(cluster.now(), servers(), List.copyOf(flights), List.copyOf(notes),
                changed.values().stream().map(this::view).toList(),
                new Frame.Money(EACH * PEOPLE.size(), actual, checks.confirmedCount() - 2 * PEOPLE.size(), broken,
                        balances), losing);
        flights.clear();
        notes.clear();
        changed.clear();
        return frame;
    }

    /** Reads the books of whichever running server is furthest ahead. */
    private void look() {
        Ledger best = null;
        long furthest = -1;
        for (int i = 0; i < SERVERS; i++) {
            if (cluster.isUp(i) && cluster.node(i).appliedIndex() > furthest) {
                furthest = cluster.node(i).appliedIndex();
                best = cluster.ledger(i);
            }
        }
        // A server that has just restarted knows less until it hears what is confirmed, so wait for a leader's word.
        boolean known = best != null && best.accounts().size() == PEOPLE.size() && best.held() > 0;
        if (best == null) actual = -1;
        else if (known) {
            actual = best.held();
            balances = best.accounts();
        }
    }

    private List<Frame.ServerView> servers() {
        List<Frame.ServerView> views = new ArrayList<>();
        for (int i = 0; i < SERVERS; i++) {
            RaftNode node = cluster.node(i);
            views.add(node == null ? new Frame.ServerView(false, "DOWN", 0, -1, -1, 0, 0, cluster.group(i), 0, -1)
                    : new Frame.ServerView(true, node.role().name(), node.term(), node.votedFor(), node.leader(),
                            node.appliedIndex(), node.lastIndex(), cluster.group(i), reach(i), cluster.ledger(i).held()));
        }
        return views;
    }

    private Frame.PaymentView view(Payment p) {
        return new Frame.PaymentView(p.id, p.at, p.command.from(), p.command.to(), p.command.cents(), p.state, p.copies,
                p.number);
    }

    private int up() {
        int up = 0;
        for (int i = 0; i < SERVERS; i++) if (cluster.isUp(i)) up++;
        return up;
    }

    private int reach(int server) {
        int reach = 0;
        for (int i = 0; i < SERVERS; i++) if (cluster.isUp(i) && cluster.group(i) == cluster.group(server)) reach++;
        return reach;
    }

    private int biggestGroup() {
        int biggest = 0;
        for (int i = 0; i < SERVERS; i++) if (cluster.isUp(i)) biggest = Math.max(biggest, reach(i));
        return biggest;
    }

    private boolean isSplit() {
        for (int i = 1; i < SERVERS; i++) if (cluster.group(i) != cluster.group(0)) return true;
        return false;
    }

    private static String names(int[] groups, int group) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < groups.length; i++) if (groups[i] == group) names.add(Integer.toString(i + 1));
        return names.size() == 1 ? names.getFirst()
                : String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.getLast();
    }

    private static String euros(long cents) {
        return String.format(java.util.Locale.ROOT, "€%,d.%02d", cents / 100, cents % 100);
    }

    private void note(String tone, String text) {
        notes.add(new Frame.Note(cluster == null ? 0 : cluster.now(), tone, text));
    }

    private final class Watcher implements Observer {
        @Override
        public void sent(int from, int to, Message message, long arrivesAt) {
            if (!ready) return;
            String kind = switch (message) {
                case Message.VoteRequest m -> m.trial() ? "trial" : "ask";
                case Message.VoteReply m -> m.granted() ? m.trial() ? "trial" : "vote" : "no";
                case Message.Append m -> m.entries().isEmpty() ? "beat" : "copy";
                case Message.AppendReply m -> m.success() ? "ok" : "no";
                case Message.Snapshot m -> "copy";
            };
            long now = cluster.now();
            flights.add(new Frame.Flight(from, to, kind, now, arrivesAt < 0 ? now + 330 : arrivesAt, arrivesAt < 0));
        }

        @Override
        public void roleChanged(int server, Role role, long term) {
            checks.roleChanged(server, role, term);
            Role before = roles[server];
            roles[server] = role;
            if (!ready || before == role) return;
            String name = "Server " + (server + 1);
            if (role == Role.CANDIDATE) note("info", name + " hears no leader and asks the others for their vote.");
            if (role == Role.LEADER) note("good", name + " won the votes of a majority. It leads now.");
            if (before == Role.LEADER) {
                note("warn", reach(server) < 3 ? name + " can't reach a majority, so it stops taking payments."
                        : name + " found a newer leader and steps back.");
            }
        }

        @Override
        public void applied(int server, Entry entry, Ledger ledger) {
            checks.applied(server, entry, ledger);
        }
    }
}
