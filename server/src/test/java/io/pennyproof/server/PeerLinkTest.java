package io.pennyproof.server;

import static org.junit.jupiter.api.Assertions.assertTrue;

import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.pennyproof.server.proto.Nothing;
import io.pennyproof.server.proto.PeerMessage;
import io.pennyproof.server.proto.PeersGrpc;
import java.net.ServerSocket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.RepeatedTest;

class PeerLinkTest {
    /** Found by the benchmark: a connection that failed while it was being opened was kept, dead, for ever. */
    @RepeatedTest(5)
    void getsThroughOnceTheOtherServerIsBack() throws Exception {
        int port;
        try (ServerSocket free = new ServerSocket(0)) {
            port = free.getLocalPort();
        }
        PeerLink link = new PeerLink("127.0.0.1:" + port, 0);
        long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(800);
        while (System.nanoTime() < until) link.send(PeerMessage.getDefaultInstance());

        CountDownLatch heard = new CountDownLatch(1);
        Server server = NettyServerBuilder.forPort(port).addService(new PeersGrpc.PeersImplBase() {
            @Override
            public StreamObserver<PeerMessage> talk(StreamObserver<Nothing> reply) {
                return new StreamObserver<>() {
                    @Override
                    public void onNext(PeerMessage message) {
                        heard.countDown();
                    }

                    @Override
                    public void onError(Throwable problem) {}

                    @Override
                    public void onCompleted() {}
                };
            }
        }).build().start();
        try {
            for (int i = 0; i < 300 && heard.getCount() > 0; i++) {
                link.send(PeerMessage.getDefaultInstance());
                Thread.sleep(10);
            }
            assertTrue(heard.getCount() == 0, "nothing arrived in three seconds");
        } finally {
            link.close();
            server.shutdownNow();
        }
    }
}
