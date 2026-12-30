package io.pennyproof.sim;

import io.pennyproof.core.ledger.Command;
import io.pennyproof.core.ledger.Ledger;
import io.pennyproof.core.ledger.Receipt;
import io.pennyproof.core.log.Entry;
import io.pennyproof.core.raft.Message;
import io.pennyproof.core.raft.Outcome;
import io.pennyproof.core.raft.RaftConfig;
import io.pennyproof.core.raft.Role;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.zip.CRC32C;

/** One run of random payments and random disasters, decided entirely by its seed. */
public final class ChaosRun {
    /** @param fingerprint a checksum of everything that happened. Same seed, same fingerprint */
    public record Report(long seed, String violation, long violatedAt, long fingerprint, int confirmed, int crashes,
            int splits, int powerCuts, int failedSaves, int damagedDisks, long messages, long lostMessages,
            int elections, long simulatedMillis) {}

    private static final int SERVERS = 5, ACCOUNTS = 6;
    private static final long DEPOSIT = 100_000, CHAOS_FOR = 20_000, SETTLE_WITHIN = 60_000, TIMEOUT = 700,
            MOST_MESSAGES = 300_000;

    private final long seed;
    private final Random random;
    private final SimCluster cluster;
    private final Checks checks = new Checks();
    private final Consumer<String> story;
    private final CRC32C fingerprint = new CRC32C();
    private final int customers;
    private boolean chaos;
    /** Longest time a stopped server stays down, and the chances of stopping one at the worst moments. */
    private final long downFor;
    private double leadersDieYoung, votersDie;
    private int crashes, splits, powerCuts, failedSaves, damagedDisks, elections;
    private long messages, lostMessages;
    private int gone;

    private ChaosRun(long seed, PlantedBug bug, Consumer<String> story) {
        this.seed = seed;
        this.story = story;
        random = new Random(seed);
        customers = 1 + random.nextInt(5);
        downFor = random.nextInt(3) == 0 ? 30 : 3_000;
        // Small snapshots in some runs, so catching up by snapshot is well exercised.
        RaftConfig config = new RaftConfig(50, 300, random.nextBoolean() ? 20 : 10_000, random.nextInt(3) == 0 ? 1 : 1 + random.nextInt(50));
        cluster = new SimCluster(SERVERS, random.nextLong(), config, new SimCluster.Network(1, 10, 0, 0),
                new Watcher(), bug);
    }

    public static Report run(long seed, PlantedBug bug, Consumer<String> story) {
        ChaosRun run = new ChaosRun(seed, bug, story);
        String violation = null;
        try {
            run.play();
        } catch (Violation e) {
            violation = e.getMessage();
        } catch (RuntimeException e) {
            // A server that falls over on its own is as broken as one that gives a wrong answer.
            StackTraceElement at = e.getStackTrace().length > 0 ? e.getStackTrace()[0] : null;
            violation = "server code failed: " + e + " at " + at;
        }
        if (violation != null) run.tell("BROKEN: " + violation);
        return new Report(seed, violation, violation == null ? -1 : run.cluster.now(), run.fingerprint.getValue(),
                run.checks.confirmedCount(), run.crashes, run.splits, run.powerCuts, run.failedSaves, run.damagedDisks,
                run.messages, run.lostMessages, run.elections, run.cluster.now());
    }

    private void tell(String text) {
        if (story != null) story.accept(String.format("%7d ms  %s", cluster.now(), text));
    }

    private final class Watcher implements Observer {
        private void note(long... values) {
            for (long value : values) {
                for (int shift = 0; shift < 64; shift += 8) fingerprint.update((int) (value >>> shift));
            }
        }

        @Override
        public void sent(int from, int to, Message message, long arrivesAt) {
            if (++messages > MOST_MESSAGES) throw new Violation("stuck: the servers flood each other with messages");
            if (arrivesAt < 0) lostMessages++;
            note(from, to, message.term(), arrivesAt);
            boolean vote = message instanceof Message.VoteReply v && v.granted() && !v.trial();
            if (vote && chaos && random.nextDouble() < votersDie) cluster.after(0, () -> crash(from));
        }

        @Override
        public void roleChanged(int server, Role role, long term) {
            note(server, role.ordinal(), term);
            if (role == Role.LEADER) {
                elections++;
                tell("server " + (server + 1) + " is elected leader of round " + term);
                if (chaos && random.nextDouble() < leadersDieYoung) {
                    cluster.after(random.nextLong(3 * cluster.network().maxDelay()), () -> crash(server));
                }
            }
            checks.roleChanged(server, role, term);
        }

        @Override
        public void applied(int server, Entry entry, Ledger ledger) {
            note(server, entry.index(), entry.term(), ledger.lines().size());
            checks.applied(server, entry, ledger);
        }

        @Override
        public void stopped(int server, String why) {
            tell("server " + (server + 1) + " " + why);
            if (why.contains("power")) powerCuts++;
            if (why.contains("disk")) failedSaves++;
            cluster.after(1 + random.nextLong(downFor), () -> cluster.start(server));
        }

        @Override
        public void started(int server, boolean refused) {
            // The first five starts happen while the cluster is still being built.
            if (cluster == null) return;
            tell("server " + (server + 1) + (refused ? " found damaged data and refused to start" : " started"));
            if (refused && ++gone > 2) throw new Violation("more servers refused to start than were damaged");
        }
    }

    private void play() {
        openAccounts();
        checks.expectMoney(ACCOUNTS * DEPOSIT);
        chaos = true;
        for (int i = 0; i < customers; i++) pay(i, 0);
        plan();
        cluster.runUntil(cluster.now() + CHAOS_FOR);
        tell("the trouble ends");
        chaos = false;
        settle();
    }

    private void openAccounts() {
        for (int i = 0; i < ACCOUNTS; i++) {
            untilConfirmed(new Command.Open("open-" + i, "account-" + i));
            untilConfirmed(new Command.Deposit("deposit-" + i, "account-" + i, DEPOSIT));
        }
    }

    private void untilConfirmed(Command command) {
        boolean[] done = new boolean[1];
        long deadline = cluster.now() + SETTLE_WITHIN;
        while (!done[0]) {
            if (cluster.now() > deadline) throw new Violation("stuck: nothing can be confirmed");
            cluster.send(random.nextInt(SERVERS), command, outcome -> {
                if (outcome instanceof Outcome.Done d) {
                    checks.confirmed(command, Receipt.decode(d.result()));
                    done[0] = true;
                }
            });
            cluster.runUntil(cluster.now() + 100);
        }
    }

    // Customers

    private void pay(int customer, int number) {
        if (!chaos) return;
        int from = random.nextInt(ACCOUNTS);
        int to = (from + 1 + random.nextInt(ACCOUNTS - 1)) % ACCOUNTS;
        Command command = new Command.Pay("pay-" + customer + "-" + number, "account-" + from, "account-" + to,
                1 + random.nextInt(60_000));
        boolean[] done = new boolean[1];
        attempt(command, random.nextInt(SERVERS), 12, done, () -> {
            look();
            cluster.after(random.nextLong(200), () -> pay(customer, number + 1));
        });
    }

    /** Keeps sending one payment until it is answered, sometimes several copies at once, and sometimes gives up. */
    private void attempt(Command command, int server, int triesLeft, boolean[] done, Runnable next) {
        if (done[0]) return;
        if (triesLeft == 0) {
            done[0] = true;
            next.run();
            return;
        }
        int copies = random.nextInt(5) == 0 ? 2 + random.nextInt(4) : 1;
        int[] hint = {random.nextInt(SERVERS)};
        for (int i = 0; i < copies; i++) {
            cluster.send(server, command, outcome -> {
                if (outcome instanceof Outcome.Done d) {
                    checks.confirmed(command, Receipt.decode(d.result()));
                    if (!done[0]) {
                        done[0] = true;
                        next.run();
                    }
                } else if (outcome instanceof Outcome.NotLeader n && n.leader() >= 0) {
                    hint[0] = n.leader();
                }
            });
        }
        cluster.after(50 + random.nextLong(TIMEOUT), () -> attempt(command, hint[0], triesLeft - 1, done, next));
    }

    /** Asks every server for the balances. Only a true leader may answer. */
    private void look() {
        int known = checks.confirmedCount();
        for (int i = 0; i < SERVERS; i++) {
            cluster.read(i, ledger -> {
                checks.read(known, ledger);
                return true;
            }, answer -> {});
        }
    }

    // Trouble. Each run turns on its own mix, because some bugs only show when other faults stay out of the way.

    private void plan() {
        if (random.nextInt(4) == 0) {
            unluckyLeaders();
            return;
        }
        if (random.nextBoolean()) repeat(200 + random.nextLong(3_000), this::crashOne);
        if (random.nextBoolean()) repeat(500 + random.nextLong(4_000), this::splitUp);
        if (random.nextInt(3) == 0) repeat(1_000 + random.nextLong(5_000), this::crashAll);
        if (random.nextBoolean()) repeat(300 + random.nextLong(3_000), this::pauseOne);
        if (random.nextInt(4) == 0) repeat(2_000 + random.nextLong(8_000), this::damageOne);
        if (random.nextInt(3) == 0) cluster.powerCuts(random.nextDouble() * 0.004);
        if (random.nextInt(3) == 0) cluster.failedSaves(random.nextDouble() * 0.01);
        if (random.nextInt(3) == 0) leadersDieYoung = random.nextDouble();
        if (random.nextInt(3) == 0) votersDie = random.nextDouble();
        if (random.nextBoolean()) {
            cluster.network(new SimCluster.Network(1, 1 + random.nextLong(150), random.nextDouble() * 0.3,
                    random.nextDouble() * 0.2));
        }
    }

    /** Leaders that keep dying just as they take over, on a slow network. The hardest case for a new leader. */
    private void unluckyLeaders() {
        leadersDieYoung = 0.6 + random.nextDouble() * 0.4;
        long slowest = 20 + random.nextLong(130);
        cluster.network(new SimCluster.Network(1, slowest, random.nextDouble() * 0.4, 0));
        if (random.nextBoolean()) repeat(200 + random.nextLong(800), this::splitUp);
    }

    private void repeat(long every, Runnable trouble) {
        cluster.after(1 + random.nextLong(2 * every), () -> {
            if (!chaos) return;
            trouble.run();
            repeat(every, trouble);
        });
    }

    private void crash(int server) {
        if (!cluster.isUp(server)) return;
        crashes++;
        cluster.stop(server, "crashed");
    }

    private void crashOne() {
        // The leader is the most interesting one to lose.
        int target = random.nextInt(SERVERS);
        for (int i = 0; i < SERVERS; i++) {
            if (cluster.isUp(i) && cluster.node(i).role() == Role.LEADER && random.nextBoolean()) target = i;
        }
        crash(target);
    }

    private void crashAll() {
        tell("every server crashes");
        for (int i = 0; i < SERVERS; i++) crash(i);
    }

    private void splitUp() {
        int[] groups = random.ints(SERVERS, 0, 2 + random.nextInt(2)).toArray();
        splits++;
        cluster.split(groups);
        tell("the network splits: " + sides(groups));
        cluster.after(100 + random.nextLong(5_000), () -> {
            cluster.split(new int[SERVERS]);
            tell("the network joins up again");
        });
    }

    /** Who can still reach whom, as in "1 and 4 | 2, 3 and 5". */
    private static String sides(int[] groups) {
        Map<Integer, List<String>> sides = new TreeMap<>();
        for (int i = 0; i < groups.length; i++) {
            sides.computeIfAbsent(groups[i], g -> new ArrayList<>()).add(Integer.toString(i + 1));
        }
        if (sides.size() == 1) return "nobody is cut off this time";
        return sides.values().stream().map(side -> side.size() == 1 ? side.getFirst()
                : String.join(", ", side.subList(0, side.size() - 1)) + " and " + side.getLast())
                .collect(Collectors.joining(" | "));
    }

    private void pauseOne() {
        int target = random.nextInt(SERVERS);
        cluster.pause(target, 100 + random.nextLong(2_000));
        tell("server " + (target + 1) + " freezes for a while");
    }

    /** At most two disks, because five servers can only promise to survive losing two. */
    private void damageOne() {
        int target = random.nextInt(SERVERS);
        if (damagedDisks >= 2 || cluster.refused(target) || cluster.disk(target).damaged()) return;
        if (!cluster.disk(target).rot()) return;
        damagedDisks++;
        tell("server " + (target + 1) + "'s saved data is damaged");
    }

    // Afterwards everyone still alive must agree and be useful again

    private void settle() {
        cluster.network(new SimCluster.Network(1, 10, 0, 0));
        cluster.powerCuts(0);
        cluster.failedSaves(0);
        cluster.split(new int[SERVERS]);
        for (int i = 0; i < SERVERS; i++) {
            cluster.pause(i, 0);
            cluster.start(i);
        }
        untilConfirmed(new Command.Pay("last", "account-0", "account-1", 1));
        long deadline = cluster.now() + SETTLE_WITHIN;
        while (!agree()) {
            if (cluster.now() > deadline) throw new Violation("stuck: the servers never agree again");
            cluster.runUntil(cluster.now() + 100);
        }
        Ledger reference = null;
        for (int i = 0; i < SERVERS; i++) {
            if (!cluster.isUp(i)) continue;
            Ledger ledger = cluster.ledger(i);
            checks.books(i, ledger);
            if (reference != null && !reference.lines().equals(ledger.lines())) {
                throw new Violation("the servers ended with different books");
            }
            reference = ledger;
        }
        tell("all books agree after " + checks.confirmedCount() + " confirmed requests");
    }

    private boolean agree() {
        long applied = -1;
        for (int i = 0; i < SERVERS; i++) {
            if (cluster.refused(i)) continue;
            if (!cluster.isUp(i)) return false;
            long here = cluster.node(i).appliedIndex();
            if (here != cluster.node(i).lastIndex() || applied >= 0 && applied != here) return false;
            applied = here;
        }
        return true;
    }
}
