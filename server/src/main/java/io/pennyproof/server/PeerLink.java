package io.pennyproof.server;

import io.grpc.ManagedChannel;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.ClientCallStreamObserver;
import io.grpc.stub.ClientResponseObserver;
import io.pennyproof.server.proto.Nothing;
import io.pennyproof.server.proto.PeerMessage;
import io.pennyproof.server.proto.PeersGrpc;
import java.util.concurrent.TimeUnit;

/** A one-way stream to another server. When it breaks, messages are dropped until it is back: Raft expects that. */
final class PeerLink {
    static final int MAX_MESSAGE = 256 * 1024 * 1024;

    private final ManagedChannel channel;
    private final long retryNanos;
    private long openedAt;
    private Attempt attempt;

    PeerLink(String address) {
        this(address, 100);
    }

    PeerLink(String address, long retryMillis) {
        channel = NettyChannelBuilder.forTarget(address).usePlaintext().maxInboundMessageSize(MAX_MESSAGE).build();
        retryNanos = TimeUnit.MILLISECONDS.toNanos(retryMillis);
        openedAt = System.nanoTime() - retryNanos;
    }

    /** Only called from the server's own thread. */
    void send(PeerMessage message) {
        if (attempt == null || attempt.over) {
            if (System.nanoTime() - openedAt < retryNanos) return;
            openedAt = System.nanoTime();
            // Otherwise a server that was down is only tried again after a long and growing wait.
            channel.resetConnectBackoff();
            attempt = new Attempt();
            PeersGrpc.newStub(channel).talk(attempt);
        }
        // When the other side can't keep up, drop messages instead of piling them up in memory.
        if (!attempt.stream.isReady()) return;
        try {
            attempt.stream.onNext(message);
        } catch (IllegalStateException alreadyClosed) {
            attempt.over = true;
        }
    }

    /** One try at a connection. It can fail on another thread before it is even open, so it carries its own ending. */
    private static final class Attempt implements ClientResponseObserver<PeerMessage, Nothing> {
        ClientCallStreamObserver<PeerMessage> stream;
        volatile boolean over;

        @Override
        public void beforeStart(ClientCallStreamObserver<PeerMessage> requests) {
            stream = requests;
        }

        @Override
        public void onNext(Nothing nothing) {}

        @Override
        public void onError(Throwable problem) {
            over = true;
        }

        @Override
        public void onCompleted() {
            over = true;
        }
    }

    void close() {
        channel.shutdownNow();
    }
}
