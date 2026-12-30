package io.pennyproof.server;

import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.pennyproof.core.ledger.Command;
import io.pennyproof.core.ledger.Ledger;
import io.pennyproof.core.log.DurableLog;
import io.pennyproof.core.log.FileDisk;
import io.pennyproof.core.raft.Message;
import io.pennyproof.core.raft.Outcome;
import io.pennyproof.core.raft.RaftConfig;
import io.pennyproof.core.raft.RaftNode;
import io.pennyproof.core.raft.Role;
import io.pennyproof.server.proto.BalanceReply;
import io.pennyproof.server.proto.BalanceRequest;
import io.pennyproof.server.proto.DepositRequest;
import io.pennyproof.server.proto.Nothing;
import io.pennyproof.server.proto.OpenRequest;
import io.pennyproof.server.proto.PayRequest;
import io.pennyproof.server.proto.PaymentsGrpc;
import io.pennyproof.server.proto.PeerMessage;
import io.pennyproof.server.proto.PeersGrpc;
import io.pennyproof.server.proto.Receipt;
import io.pennyproof.server.proto.ServerStatus;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.IntStream;

/**
 * One real server. gRPC threads only put work in a queue. A single thread takes everything that is waiting, hands it
 * to the protocol and then saves it all with one fsync, which is what makes many payments at once fast.
 */
public final class PennyServer {
    static final Metadata.Key<String> LEADER = Metadata.Key.of("leader", Metadata.ASCII_STRING_MARSHALLER);
    private static final int BATCH = 2_000, QUEUE = 20_000;
    private static final long TICK_MILLIS = 10;

    private interface Work {
        void run() throws IOException;
    }

    private final int id;
    private final Ledger ledger = new Ledger();
    private final RaftNode node;
    private final PeerLink[] links;
    private final BlockingQueue<Work> queue = new ArrayBlockingQueue<>(QUEUE);
    private final Server grpc;

    /** @param addresses every server as host:port, in the same order everywhere */
    public PennyServer(int id, List<String> addresses, Path data) throws IOException {
        this.id = id;
        links = new PeerLink[addresses.size()];
        for (int i = 0; i < links.length; i++) if (i != id) links[i] = new PeerLink(addresses.get(i));
        DurableLog log = new DurableLog(new FileDisk(data.resolve("pennyproof.log")));
        RaftNode.Host host = new RaftNode.Host() {
            @Override
            public void send(int to, Message message) {
                links[to].send(Wire.write(id, message));
            }

            @Override
            public void roleChanged(Role role, long term) {
                if (role == Role.LEADER) Metrics.ELECTIONS.inc();
                System.out.printf("term %d: %s%n", term, role.name().toLowerCase());
            }
        };
        node = new RaftNode(id, IntStream.range(0, links.length).toArray(), RaftConfig.DEFAULT, log, ledger, host,
                new SplittableRandom(), clock());
        String own = addresses.get(id);
        grpc = NettyServerBuilder.forPort(Integer.parseInt(own.substring(own.lastIndexOf(':') + 1)))
                .maxInboundMessageSize(PeerLink.MAX_MESSAGE).addService(new Peers()).addService(new Payments())
                .build().start();
    }

    private static long clock() {
        return System.nanoTime() / 1_000_000;
    }

    /** Runs until something goes wrong. The process must then end, so that it starts again from what is on disk. */
    public void run() throws IOException, InterruptedException {
        List<Work> batch = new ArrayList<>(BATCH);
        long nextLook = 0;
        while (true) {
            Work first = queue.poll(TICK_MILLIS, TimeUnit.MILLISECONDS);
            if (first != null) {
                batch.add(first);
                queue.drainTo(batch, BATCH - 1);
            }
            // Hear the waiting messages before looking at the clock, or a slow disk would look like a dead leader.
            for (Work work : batch) work.run();
            long now = clock();
            node.tick(now);
            long started = System.nanoTime();
            node.flush();
            if (!batch.isEmpty()) Metrics.SAVE.observe((System.nanoTime() - started) / 1e9);
            batch.clear();
            if (now >= nextLook) {
                Metrics.look(node, ledger, queue.size());
                nextLook = now + 1_000;
            }
        }
    }

    private final class Peers extends PeersGrpc.PeersImplBase {
        @Override
        public StreamObserver<PeerMessage> talk(StreamObserver<Nothing> reply) {
            return new StreamObserver<>() {
                @Override
                public void onNext(PeerMessage message) {
                    // When we can't keep up, dropping is safe and the other side will send it again.
                    queue.offer(() -> node.receive(message.getFrom(), Wire.read(message), clock()));
                }

                @Override
                public void onError(Throwable problem) {}

                @Override
                public void onCompleted() {
                    reply.onCompleted();
                }
            };
        }
    }

    private final class Payments extends PaymentsGrpc.PaymentsImplBase {
        @Override
        public void open(OpenRequest r, StreamObserver<Receipt> reply) {
            submit(new Command.Open(r.getKey(), r.getAccount()), reply);
        }

        @Override
        public void deposit(DepositRequest r, StreamObserver<Receipt> reply) {
            submit(new Command.Deposit(r.getKey(), r.getAccount(), r.getCents()), reply);
        }

        @Override
        public void pay(PayRequest r, StreamObserver<Receipt> reply) {
            submit(new Command.Pay(r.getKey(), r.getFrom(), r.getTo(), r.getCents()), reply);
        }

        private void submit(Command command, StreamObserver<Receipt> reply) {
            long asked = System.nanoTime();
            byte[] bytes = command.encode();
            enqueue(reply, () -> node.propose(bytes, outcome -> answer(outcome, reply, result -> {
                var receipt = io.pennyproof.core.ledger.Receipt.decode(result);
                Metrics.REQUESTS.labelValues(receipt.status().name().toLowerCase()).inc();
                Metrics.CONFIRM.observe((System.nanoTime() - asked) / 1e9);
                reply.onNext(Receipt.newBuilder().setResultValue(receipt.status().ordinal())
                        .setNumber(receipt.number()).setRepeat(receipt.repeat()).build());
            })));
        }

        @Override
        public void balance(BalanceRequest r, StreamObserver<BalanceReply> reply) {
            enqueue(reply, () -> node.read(outcome -> answer(outcome, reply, nothing -> {
                Long cents = ledger.balance(r.getAccount());
                reply.onNext(BalanceReply.newBuilder().setFound(cents != null).setCents(cents == null ? 0 : cents)
                        .build());
            })));
        }

        @Override
        public void status(Nothing r, StreamObserver<ServerStatus> reply) {
            enqueue(reply, () -> {
                reply.onNext(ServerStatus.newBuilder().setId(id).setRole(node.role().name()).setTerm(node.term())
                        .setLeader(node.leader()).setConfirmedIndex(node.commitIndex()).setIssuedCents(ledger.issued())
                        .setHeldCents(ledger.held()).setLines(ledger.lines().size()).setBooksChecksum(checksum())
                        .build());
                reply.onCompleted();
            });
        }

        private String checksum() {
            java.util.zip.CRC32C crc = new java.util.zip.CRC32C();
            crc.update(ledger.snapshot());
            return HexFormat.of().toHexDigits((int) crc.getValue());
        }

        private void enqueue(StreamObserver<?> reply, Work work) {
            if (!queue.offer(work)) reply.onError(Status.RESOURCE_EXHAUSTED.withDescription("too busy").asException());
        }

        private void answer(Outcome outcome, StreamObserver<?> reply, Consumer<byte[]> done) {
            switch (outcome) {
                case Outcome.Done d -> {
                    done.accept(d.result());
                    reply.onCompleted();
                }
                case Outcome.NotLeader n -> {
                    Metadata extra = new Metadata();
                    extra.put(LEADER, Integer.toString(n.leader()));
                    reply.onError(new StatusRuntimeException(
                            Status.FAILED_PRECONDITION.withDescription("not the leader"), extra));
                }
                case Outcome.Unknown u -> reply.onError(Status.UNAVAILABLE
                        .withDescription("may or may not have gone through, send it again with the same key")
                        .asException());
            }
        }
    }

    void close() {
        grpc.shutdownNow();
        Arrays.stream(links).filter(l -> l != null).forEach(PeerLink::close);
    }
}
