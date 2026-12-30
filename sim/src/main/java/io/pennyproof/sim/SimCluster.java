package io.pennyproof.sim;

import io.pennyproof.core.ledger.Command;
import io.pennyproof.core.ledger.Ledger;
import io.pennyproof.core.log.CorruptLogException;
import io.pennyproof.core.log.DurableLog;
import io.pennyproof.core.log.Entry;
import io.pennyproof.core.raft.Message;
import io.pennyproof.core.raft.Outcome;
import io.pennyproof.core.raft.RaftConfig;
import io.pennyproof.core.raft.RaftNode;
import io.pennyproof.core.raft.Role;
import io.pennyproof.core.raft.StateMachine;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.random.RandomGenerator;
import java.util.stream.IntStream;

/**
 * Servers, network, disks and clock in one thread. All chance comes from one seed and all time from one queue, so the
 * same seed gives exactly the same run.
 */
public final class SimCluster {
    /** How the network behaves. Times are in milliseconds, the rest are chances from 0 to 1. */
    public record Network(long minDelay, long maxDelay, double lost, double doubled) {}

    private record Event(long at, long order, Runnable action) implements Comparable<Event> {
        @Override
        public int compareTo(Event o) {
            return at != o.at ? Long.compare(at, o.at) : Long.compare(order, o.order);
        }
    }

    private interface Step {
        void run() throws IOException;
    }

    private static final class Server {
        final int id;
        final SimDisk disk;
        RaftNode node;
        Ledger ledger;
        /** Goes up at every stop and start, so that leftovers from an earlier life are ignored. */
        int life;
        boolean refused;
        int group;
        long pausedUntil;

        Server(int id, SimDisk disk) {
            this.id = id;
            this.disk = disk;
        }
    }

    private final RaftConfig config;
    private final long tickEvery;
    private final Observer observer;
    private final PlantedBug bug;
    private final RandomGenerator random;
    private final PriorityQueue<Event> queue = new PriorityQueue<>();
    private final List<Server> servers = new ArrayList<>();
    private Network network;
    private double powerCuts;
    private long now;
    private long order;

    public SimCluster(int size, long seed, RaftConfig config, Network network, Observer observer, PlantedBug bug) {
        this.config = config;
        this.tickEvery = Math.max(1, config.heartbeat() / 5);
        this.network = network;
        this.observer = observer;
        this.bug = bug;
        this.random = new Random(seed);
        for (int i = 0; i < size; i++) {
            servers.add(new Server(i, new SimDisk(new Random(random.nextLong()), bug == PlantedBug.SKIP_FSYNC)));
        }
        for (int i = 0; i < size; i++) start(i);
    }

    // Time

    public long now() {
        return now;
    }

    public void after(long delay, Runnable action) {
        queue.add(new Event(now + delay, order++, action));
    }

    public void runUntil(long time) {
        while (!queue.isEmpty() && queue.peek().at() <= time) {
            Event event = queue.poll();
            now = event.at();
            event.action().run();
        }
        now = Math.max(now, time);
    }

    // Servers

    public int size() {
        return servers.size();
    }

    public boolean isUp(int id) {
        return servers.get(id).node != null;
    }

    /** True once a server has found its saved data damaged and refused to start. */
    public boolean refused(int id) {
        return servers.get(id).refused;
    }

    /** The running server, or null when it is down. For looking only. */
    public RaftNode node(int id) {
        return servers.get(id).node;
    }

    public Ledger ledger(int id) {
        return servers.get(id).ledger;
    }

    public SimDisk disk(int id) {
        return servers.get(id).disk;
    }

    public void start(int id) {
        Server server = servers.get(id);
        if (server.node != null || server.refused) return;
        int life = ++server.life;
        server.pausedUntil = 0;
        // Starting up isn't interrupted: a server that never got going is the same as one still down.
        server.disk.powerCuts = 0;
        try {
            DurableLog log = new DurableLog(server.disk);
            if (server.disk.damaged()) throw new Violation("server " + (id + 1) + " did not notice its damaged disk");
            if (bug == PlantedBug.FORGET_VOTE) log.vote(log.term(), DurableLog.NOBODY);
            server.ledger = new Ledger();
            server.node = build(server, life, log);
        } catch (CorruptLogException e) {
            server.refused = true;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.disk.powerCuts = powerCuts;
        observer.started(id, server.refused);
        if (server.node != null) tick(server, life);
    }

    private RaftNode build(Server server, int life, DurableLog log) {
        RaftNode.Host host = new RaftNode.Host() {
            @Override
            public void send(int to, Message message) {
                if (powerCuts > 0 && random.nextDouble() < powerCuts) throw new PowerCut();
                carry(server, servers.get(to), message);
            }

            @Override
            public void roleChanged(Role role, long term) {
                observer.roleChanged(server.id, role, term);
            }

            @Override
            public void applied(Entry entry) {
                observer.applied(server.id, entry, server.ledger);
            }
        };
        StateMachine machine = bug == PlantedBug.NO_DUPLICATE_CHECK ? new ForgetfulLedger(server.ledger) : server.ledger;
        int[] members = IntStream.range(0, servers.size()).toArray();
        return new RaftNode(server.id, members, config, log, machine, host, new Random(random.nextLong()), now) {
            @Override
            protected int majority() {
                return bug == PlantedBug.TWO_OF_FIVE ? 2 : super.majority();
            }

            @Override
            protected boolean canConfirm(long entryTerm) {
                return bug == PlantedBug.OLD_TERM_COMMIT || super.canConfirm(entryTerm);
            }

            @Override
            public void read(Consumer<Outcome> reply) {
                if (bug == PlantedBug.STALE_READ && role() == Role.LEADER) reply.accept(new Outcome.Done(new byte[0]));
                else super.read(reply);
            }
        };
    }

    public void stop(int id, String why) {
        Server server = servers.get(id);
        if (server.node == null) return;
        server.life++;
        server.node = null;
        server.ledger = null;
        server.disk.losePower();
        observer.stopped(id, why);
    }

    /** Freezes a server, as a long garbage collection or an overloaded machine would. It doesn't know it was gone. */
    public void pause(int id, long duration) {
        servers.get(id).pausedUntil = now + duration;
    }

    /** Chance of losing power at each single step of saving or sending. */
    public void powerCuts(double chance) {
        powerCuts = chance;
        servers.forEach(s -> s.disk.powerCuts = chance);
    }

    public void failedSaves(double chance) {
        servers.forEach(s -> s.disk.failedSaves = chance);
    }

    private void tick(Server server, int life) {
        act(server, life, () -> server.node.tick(now));
        after(tickEvery, () -> {
            if (server.life == life) tick(server, life);
        });
    }

    private void act(Server server, int life, Step step) {
        if (server.life != life || server.node == null) return;
        if (server.pausedUntil > now) {
            after(server.pausedUntil - now, () -> act(server, life, step));
            return;
        }
        try {
            step.run();
            server.node.flush();
        } catch (PowerCut e) {
            stop(server.id, "lost power while working");
        } catch (IOException e) {
            stop(server.id, "stopped because its disk failed to save");
        }
    }

    // Network

    public void network(Network next) {
        network = next;
    }

    public Network network() {
        return network;
    }

    /** Puts each server in a group. Only servers in the same group can reach each other. */
    public void split(int... groups) {
        for (int i = 0; i < groups.length; i++) servers.get(i).group = groups[i];
    }

    public int group(int id) {
        return servers.get(id).group;
    }

    private long delay() {
        return network.minDelay() + random.nextLong(network.maxDelay() - network.minDelay() + 1);
    }

    private boolean loses() {
        return network.lost() > 0 && random.nextDouble() < network.lost();
    }

    private void carry(Server from, Server to, Message message) {
        int copies = network.doubled() > 0 && random.nextDouble() < network.doubled() ? 2 : 1;
        for (int i = 0; i < copies; i++) {
            long delay = delay();
            boolean arrives = from.group == to.group && !loses();
            observer.sent(from.id, to.id, message, arrives ? now + delay : -1);
            if (!arrives) continue;
            after(delay, () -> {
                // A split also stops what was already on its way.
                if (from.group == to.group) act(to, to.life, () -> to.node.receive(from.id, message, now));
            });
        }
    }

    // Customers. Their requests and answers can be delayed and lost too, so they need their own timeouts.

    public void send(int id, Command command, Consumer<Outcome> reply) {
        Server server = servers.get(id);
        if (loses()) return;
        after(delay(), () -> act(server, server.life, () -> server.node.propose(command.encode(), outcome -> {
            if (!loses()) after(delay(), () -> reply.accept(outcome));
        })));
    }

    /** Asks for a confirmed read. The answer is null when this server can't give one. */
    public <T> void read(int id, Function<Ledger, T> question, Consumer<T> reply) {
        Server server = servers.get(id);
        if (loses()) return;
        after(delay(), () -> act(server, server.life, () -> server.node.read(outcome -> {
            T answer = outcome instanceof Outcome.Done ? question.apply(server.ledger) : null;
            if (!loses()) after(delay(), () -> reply.accept(answer));
        })));
    }
}
