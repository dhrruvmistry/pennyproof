package io.pennyproof.server;

import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.pennyproof.server.proto.Nothing;
import io.pennyproof.server.proto.PayRequest;
import io.pennyproof.server.proto.PaymentsGrpc;
import io.pennyproof.server.proto.Receipt;
import io.pennyproof.server.proto.ServerStatus;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/** Finds the leader and keeps sending a request, always with the same key, until it gets a real answer. */
public final class PennyClient implements AutoCloseable {
    private static final long ONE_TRY_MILLIS = 1_000;

    private final List<ManagedChannel> channels;
    private volatile int leader;

    public PennyClient(List<String> addresses) {
        channels = addresses.stream().map(a -> (ManagedChannel) NettyChannelBuilder.forTarget(a).usePlaintext().build())
                .toList();
    }

    public Receipt pay(String key, String from, String to, long cents, long patienceMillis) throws Exception {
        PayRequest request = PayRequest.newBuilder().setKey(key).setFrom(from).setTo(to).setCents(cents).build();
        return ask(stub -> stub.pay(request), patienceMillis);
    }

    public <T> T ask(Function<PaymentsGrpc.PaymentsBlockingStub, T> request, long patienceMillis) throws Exception {
        long deadline = System.nanoTime() + patienceMillis * 1_000_000;
        while (true) {
            int target = leader;
            try {
                return request.apply(PaymentsGrpc.newBlockingStub(channels.get(target))
                        .withDeadlineAfter(ONE_TRY_MILLIS, TimeUnit.MILLISECONDS));
            } catch (StatusRuntimeException e) {
                if (System.nanoTime() > deadline) throw new TimeoutException("no answer: " + e.getStatus());
                String hint = e.getTrailers() == null ? null : e.getTrailers().get(PennyServer.LEADER);
                int known = hint == null ? -1 : Integer.parseInt(hint);
                // Only move on if nobody else has already found the new leader.
                if (leader == target) leader = known >= 0 && known != target ? known : (target + 1) % channels.size();
                if (known < 0) Thread.sleep(ThreadLocalRandom.current().nextInt(5, 20));
            }
        }
    }

    public ServerStatus status(int server) {
        channels.get(server).resetConnectBackoff();
        return PaymentsGrpc.newBlockingStub(channels.get(server)).withDeadlineAfter(2, TimeUnit.SECONDS)
                .status(Nothing.getDefaultInstance());
    }

    /** Servers that come back are otherwise only tried again after a growing wait. */
    public void wake() {
        channels.forEach(ManagedChannel::resetConnectBackoff);
    }

    @Override
    public void close() {
        channels.forEach(ManagedChannel::shutdownNow);
    }
}
