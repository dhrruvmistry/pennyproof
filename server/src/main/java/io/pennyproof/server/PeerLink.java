package io.pennyproof.server;

import io.grpc.ManagedChannel;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.ClientCallStreamObserver;
import io.grpc.stub.StreamObserver;
import io.pennyproof.server.proto.Nothing;
import io.pennyproof.server.proto.PeerMessage;
import io.pennyproof.server.proto.PeersGrpc;
import java.util.concurrent.TimeUnit;

/** A one-way stream to another server. When it breaks, messages are dropped until it is back: Raft expects that. */
final class PeerLink {
    static final int MAX_MESSAGE = 256 * 1024 * 1024;
    private static final long RETRY_NANOS = TimeUnit.MILLISECONDS.toNanos(100);

    private final ManagedChannel channel;
    private volatile ClientCallStreamObserver<PeerMessage> stream;
    private long openedAt = System.nanoTime() - RETRY_NANOS;

    PeerLink(String address) {
        channel = NettyChannelBuilder.forTarget(address).usePlaintext().maxInboundMessageSize(MAX_MESSAGE).build();
    }

    /** Only called from the server's own thread. */
    void send(PeerMessage message) {
        ClientCallStreamObserver<PeerMessage> open = stream;
        if (open == null) {
            if (System.nanoTime() - openedAt < RETRY_NANOS) return;
            openedAt = System.nanoTime();
            // Otherwise a server that was down is only tried again after a long and growing wait.
            channel.resetConnectBackoff();
            open = (ClientCallStreamObserver<PeerMessage>) PeersGrpc.newStub(channel).talk(new Broken());
            stream = open;
        }
        try {
            open.onNext(message);
        } catch (IllegalStateException alreadyClosed) {
            stream = null;
        }
    }

    private final class Broken implements StreamObserver<Nothing> {
        @Override
        public void onNext(Nothing nothing) {}

        @Override
        public void onError(Throwable problem) {
            stream = null;
        }

        @Override
        public void onCompleted() {
            stream = null;
        }
    }

    void close() {
        channel.shutdownNow();
    }
}
