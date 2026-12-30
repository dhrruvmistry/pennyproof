package io.pennyproof.core.raft;

import io.pennyproof.core.log.DurableLog;
import io.pennyproof.core.log.Entry;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.random.RandomGenerator;

/**
 * One server's side of the Raft protocol. It is driven by a single thread and knows nothing about real time, sockets
 * or files.
 *
 * <p>Call {@link #tick}, {@link #receive}, {@link #propose} and {@link #read} as things happen, then {@link #flush}.
 * Messages and answers wait in memory until flush has made the changes behind them durable.
 */
public class RaftNode {
    /** The outside world. */
    public interface Host {
        void send(int to, Message message);

        default void roleChanged(Role role, long term) {}

        default void applied(Entry entry) {}
    }

    private record Outgoing(int to, Message message) {}

    private record Proposal(long term, Consumer<Outcome> reply) {}

    private record Read(long round, long index, Consumer<Outcome> reply) {}

    private static final class Peer {
        long next;
        long matched;
        long round;
        long heardAt;
        long snapshotAt = Long.MIN_VALUE / 2;
    }

    public static final int NOBODY = DurableLog.NOBODY;

    private final int id;
    private final int[] others;
    private final RaftConfig config;
    private final DurableLog log;
    private final StateMachine machine;
    private final Host host;
    private final RandomGenerator random;

    private final List<Outgoing> outbox = new ArrayList<>();
    private final List<Runnable> answers = new ArrayList<>();
    private final Map<Integer, Peer> peers = new HashMap<>();
    private final Map<Long, Proposal> proposals = new HashMap<>();
    private final List<Read> reads = new ArrayList<>();
    private final Map<Integer, Boolean> votes = new HashMap<>();

    private Role role = Role.FOLLOWER;
    private int leader = NOBODY;
    private long now;
    private long commitIndex;
    private long appliedIndex;
    private long electionAt;
    private long heartbeatAt;
    private long leaderHeardAt = Long.MIN_VALUE / 2;
    private long round;
    private boolean roundWanted;
    private long firstOfTerm;

    public RaftNode(int id, int[] members, RaftConfig config, DurableLog log, StateMachine machine, Host host,
            RandomGenerator random, long now) {
        this.id = id;
        this.others = Arrays.stream(members).filter(m -> m != id).toArray();
        this.config = config;
        this.log = log;
        this.machine = machine;
        this.host = host;
        this.random = random;
        this.now = now;
        machine.restore(log.snapshot());
        commitIndex = appliedIndex = log.snapshotIndex();
        resetElectionTimer();
    }

    /** More than half, so any two majorities share at least one server. */
    protected int majority() {
        return (others.length + 1) / 2 + 1;
    }

    // What happens to this server

    public void tick(long time) {
        now = Math.max(now, time);
        if (role == Role.LEADER) {
            if (now >= heartbeatAt) {
                if (!heardFromMajority()) follow(log.term(), NOBODY);
                else roundWanted = true;
            }
        } else if (now >= electionAt) {
            startVote(true);
        }
    }

    public void propose(byte[] command, Consumer<Outcome> reply) {
        if (role != Role.LEADER) {
            answer(reply, new Outcome.NotLeader(leader));
            return;
        }
        Entry entry = new Entry(log.lastIndex() + 1, log.term(), command);
        log.append(entry);
        proposals.put(entry.index(), new Proposal(entry.term(), reply));
    }

    /** Answers Done once this server has proved it still leads and has applied everything confirmed until now. */
    public void read(Consumer<Outcome> reply) {
        if (role != Role.LEADER) {
            answer(reply, new Outcome.NotLeader(leader));
            return;
        }
        // A new leader only knows what is confirmed once an entry of its own term is.
        reads.add(new Read(round + 1, Math.max(commitIndex, firstOfTerm), reply));
        roundWanted = true;
    }

    public void receive(int from, Message message, long time) throws IOException {
        now = Math.max(now, time);
        switch (message) {
            case Message.VoteRequest m -> onVoteRequest(from, m);
            case Message.VoteReply m -> onVoteReply(from, m);
            case Message.Append m -> onAppend(from, m);
            case Message.AppendReply m -> onAppendReply(from, m);
            case Message.Snapshot m -> onSnapshot(from, m);
        }
    }

    /** Saves, then confirms, then speaks. In that order. If saving fails, throw this node away and start again. */
    public void flush() throws IOException {
        log.sync();
        if (role == Role.LEADER) {
            advanceCommit();
            replicate();
        }
        applyConfirmed();
        answerReads();
        for (Outgoing out : outbox) host.send(out.to(), out.message());
        outbox.clear();
        List<Runnable> ready = List.copyOf(answers);
        answers.clear();
        ready.forEach(Runnable::run);
        // A snapshot holds all the books, so wait longer as they grow. That keeps the cost per payment level.
        if (appliedIndex - log.snapshotIndex() >= Math.max(config.snapshotEvery(), log.snapshotIndex() / 2)) {
            log.compact(appliedIndex, log.termAt(appliedIndex), machine.snapshot());
        }
    }

    // Elections

    private void startVote(boolean trial) {
        resetElectionTimer();
        leader = NOBODY;
        votes.clear();
        votes.put(id, true);
        if (!trial) log.vote(log.term() + 1, id);
        become(trial ? Role.TRIAL : Role.CANDIDATE);
        long term = trial ? log.term() + 1 : log.term();
        for (int other : others) {
            say(other, new Message.VoteRequest(term, trial, log.lastIndex(), log.lastTerm()));
        }
        countVotes();
    }

    private void onVoteRequest(int from, Message.VoteRequest m) {
        boolean upToDate = m.lastTerm() > log.lastTerm()
                || m.lastTerm() == log.lastTerm() && m.lastIndex() >= log.lastIndex();
        if (m.trial()) {
            // Someone back from a split shouldn't unseat a leader the rest of us can still hear.
            boolean leaderless = role != Role.LEADER && now - leaderHeardAt >= config.election();
            boolean granted = m.term() > log.term() && upToDate && leaderless;
            say(from, new Message.VoteReply(granted ? m.term() : log.term(), true, granted));
            return;
        }
        if (m.term() > log.term()) follow(m.term(), NOBODY);
        boolean free = log.votedFor() == NOBODY || log.votedFor() == from;
        boolean granted = m.term() == log.term() && role == Role.FOLLOWER && free && upToDate;
        if (granted) {
            if (log.votedFor() == NOBODY) log.vote(m.term(), from);
            resetElectionTimer();
        }
        say(from, new Message.VoteReply(log.term(), false, granted));
    }

    private void onVoteReply(int from, Message.VoteReply m) {
        if (!m.granted()) {
            if (m.term() > log.term()) follow(m.term(), NOBODY);
            return;
        }
        boolean current = m.trial() ? role == Role.TRIAL && m.term() == log.term() + 1
                : role == Role.CANDIDATE && m.term() == log.term();
        if (!current) return;
        votes.put(from, true);
        countVotes();
    }

    private void countVotes() {
        if (votes.size() < majority()) return;
        if (role == Role.TRIAL) startVote(false);
        else if (role == Role.CANDIDATE) lead();
    }

    private void lead() {
        become(Role.LEADER);
        leader = id;
        peers.clear();
        for (int other : others) {
            Peer peer = new Peer();
            peer.next = log.lastIndex() + 1;
            peer.heardAt = now;
            peers.put(other, peer);
        }
        // Entries from earlier terms only count as confirmed once one from this term is, so write one now.
        firstOfTerm = log.lastIndex() + 1;
        log.append(new Entry(firstOfTerm, log.term(), new byte[0]));
        roundWanted = true;
    }

    private void follow(long term, int newLeader) {
        if (term > log.term()) log.vote(term, NOBODY);
        boolean wasLeader = role == Role.LEADER;
        leader = newLeader;
        become(Role.FOLLOWER);
        if (!wasLeader) return;
        resetElectionTimer();
        proposals.values().forEach(p -> answer(p.reply(), new Outcome.Unknown()));
        proposals.clear();
        reads.forEach(r -> answer(r.reply(), new Outcome.NotLeader(newLeader)));
        reads.clear();
    }

    private void become(Role next) {
        role = next;
        host.roleChanged(next, log.term());
    }

    private boolean heardFromMajority() {
        long heard = 1 + peers.values().stream().filter(p -> now - p.heardAt <= 2 * config.election()).count();
        return heard >= majority();
    }

    private void resetElectionTimer() {
        electionAt = now + config.election() + random.nextLong(config.election());
    }

    // Copying the log

    private void replicate() {
        boolean newRound = roundWanted;
        if (newRound) {
            round++;
            roundWanted = false;
            heartbeatAt = now + config.heartbeat();
        }
        for (int other : others) {
            Peer peer = peers.get(other);
            if (peer.next <= log.snapshotIndex()) {
                // It can be big, so give it time to arrive before sending it again. Heartbeats go on meanwhile.
                if (now - peer.snapshotAt >= config.election()) {
                    peer.snapshotAt = now;
                    say(other, new Message.Snapshot(log.term(), log.snapshotIndex(), log.snapshotTerm(),
                            log.snapshot(), round));
                } else if (newRound) {
                    say(other, new Message.Append(log.term(), log.snapshotIndex(), log.snapshotTerm(), List.of(),
                            commitIndex, round));
                }
            } else if (newRound || peer.next <= log.lastIndex()) {
                List<Entry> entries = log.from(peer.next, config.maxBatch());
                say(other, new Message.Append(log.term(), peer.next - 1, log.termAt(peer.next - 1), entries,
                        commitIndex, round));
                // Assume it arrives. If it doesn't, the next heartbeat is refused and we go back.
                peer.next += entries.size();
            }
        }
    }

    private void onAppend(int from, Message.Append m) {
        if (m.term() < log.term()) {
            say(from, new Message.AppendReply(log.term(), false, 0, m.round()));
            return;
        }
        heardLeader(from, m.term());
        long prev = m.prevIndex();
        long retry = -1;
        if (prev > log.lastIndex()) {
            retry = log.lastIndex();
        } else if (prev >= log.snapshotIndex() && log.termAt(prev) != m.prevTerm()) {
            // Skip the whole conflicting term instead of stepping back one entry at a time.
            long wrong = log.termAt(prev);
            retry = prev - 1;
            while (retry > log.snapshotIndex() && log.termAt(retry) == wrong) retry--;
        }
        if (retry >= 0) {
            say(from, new Message.AppendReply(log.term(), false, retry, m.round()));
            return;
        }
        for (Entry entry : m.entries()) {
            if (entry.index() <= log.snapshotIndex()) continue;
            if (entry.index() <= log.lastIndex()) {
                if (log.termAt(entry.index()) == entry.term()) continue;
                if (entry.index() <= commitIndex) {
                    throw new IllegalStateException("asked to replace confirmed entry " + entry.index());
                }
                log.truncateFrom(entry.index());
            }
            log.append(entry);
        }
        long matched = prev + m.entries().size();
        commitIndex = Math.max(commitIndex, Math.min(m.commitIndex(), matched));
        say(from, new Message.AppendReply(log.term(), true, matched, m.round()));
    }

    private void onSnapshot(int from, Message.Snapshot m) throws IOException {
        if (m.term() < log.term()) {
            say(from, new Message.AppendReply(log.term(), false, 0, m.round()));
            return;
        }
        heardLeader(from, m.term());
        if (m.lastIndex() > commitIndex) {
            log.compact(m.lastIndex(), m.lastTerm(), m.state());
            machine.restore(m.state());
            commitIndex = appliedIndex = m.lastIndex();
        }
        say(from, new Message.AppendReply(log.term(), true, m.lastIndex(), m.round()));
    }

    private void heardLeader(int from, long term) {
        if (term > log.term() || role != Role.FOLLOWER || leader != from) follow(term, from);
        leaderHeardAt = now;
        resetElectionTimer();
    }

    private void onAppendReply(int from, Message.AppendReply m) {
        if (m.term() > log.term()) {
            follow(m.term(), NOBODY);
            return;
        }
        if (role != Role.LEADER || m.term() < log.term()) return;
        Peer peer = peers.get(from);
        peer.heardAt = now;
        peer.round = Math.max(peer.round, m.round());
        if (m.success()) {
            peer.matched = Math.max(peer.matched, m.index());
            peer.next = Math.max(peer.next, peer.matched + 1);
        } else {
            // An old refusal can arrive late, so never go back past what is known to match.
            peer.next = Math.max(peer.matched + 1, Math.min(peer.next, m.index() + 1));
        }
    }

    private void advanceCommit() {
        long[] saved = new long[others.length + 1];
        for (int i = 0; i < others.length; i++) saved[i] = peers.get(others[i]).matched;
        saved[others.length] = log.lastIndex();
        Arrays.sort(saved);
        long byMajority = saved[saved.length - majority()];
        if (byMajority > commitIndex && canConfirm(log.termAt(byMajority))) commitIndex = byMajority;
    }

    /** An entry from an earlier term can still be replaced even when a majority holds it, so it can't be counted. */
    protected boolean canConfirm(long entryTerm) {
        return entryTerm == log.term();
    }

    private void applyConfirmed() {
        while (appliedIndex < commitIndex) {
            Entry entry = log.get(appliedIndex + 1);
            byte[] result = entry.data().length == 0 ? entry.data() : machine.apply(entry.data());
            appliedIndex = entry.index();
            host.applied(entry);
            Proposal proposal = proposals.remove(entry.index());
            if (proposal != null) {
                answer(proposal.reply(), proposal.term() == entry.term() ? new Outcome.Done(result)
                        : new Outcome.Unknown());
            }
        }
    }

    private void answerReads() {
        if (role != Role.LEADER || reads.isEmpty()) return;
        long[] rounds = new long[others.length + 1];
        for (int i = 0; i < others.length; i++) rounds[i] = peers.get(others[i]).round;
        rounds[others.length] = round;
        Arrays.sort(rounds);
        long proved = rounds[rounds.length - majority()];
        reads.removeIf(read -> {
            if (read.round() > proved || read.index() > appliedIndex) return false;
            answer(read.reply(), new Outcome.Done(new byte[0]));
            return true;
        });
    }

    private void say(int to, Message message) {
        outbox.add(new Outgoing(to, message));
    }

    private void answer(Consumer<Outcome> reply, Outcome outcome) {
        answers.add(() -> reply.accept(outcome));
    }

    // For the outside to look at

    public int id() {
        return id;
    }

    public Role role() {
        return role;
    }

    public long term() {
        return log.term();
    }

    public int votedFor() {
        return log.votedFor();
    }

    /** Who this server believes leads, or -1. */
    public int leader() {
        return leader;
    }

    public long lastIndex() {
        return log.lastIndex();
    }

    public long commitIndex() {
        return commitIndex;
    }

    public long appliedIndex() {
        return appliedIndex;
    }
}
