package io.pennyproof.server;

import io.pennyproof.server.proto.DepositRequest;
import io.pennyproof.server.proto.OpenRequest;
import io.pennyproof.server.proto.ServerStatus;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/** Keeps paying and prints one line a second, so you can stop servers and watch. {@code ADDRESSES [CUSTOMERS]} */
public final class Shoppers {
    private static final int ACCOUNTS = 20;
    private static final long DEPOSIT = 1_000_000;

    public static void main(String[] args) throws Exception {
        List<String> addresses = List.of(args[0].split(","));
        int customers = args.length > 1 ? Integer.parseInt(args[1]) : 10;
        String run = UUID.randomUUID().toString().substring(0, 8);
        AtomicLong confirmed = new AtomicLong();
        PennyClient client = new PennyClient(addresses);
        for (int i = 0; i < ACCOUNTS; i++) {
            String account = "shopper-" + i;
            client.ask(s -> s.open(OpenRequest.newBuilder().setKey("open-" + account).setAccount(account).build()),
                    120_000);
            client.ask(s -> s.deposit(DepositRequest.newBuilder().setKey("deposit-" + account).setAccount(account)
                    .setCents(DEPOSIT).build()), 120_000);
        }
        for (int c = 0; c < customers; c++) {
            int customer = c;
            Thread.startVirtualThread(() -> {
                for (long i = 0; ; i++) {
                    int from = ThreadLocalRandom.current().nextInt(ACCOUNTS);
                    int to = (from + 1 + ThreadLocalRandom.current().nextInt(ACCOUNTS - 1)) % ACCOUNTS;
                    try {
                        client.pay(run + "-" + customer + "-" + i, "shopper-" + from, "shopper-" + to,
                                ThreadLocalRandom.current().nextLong(1, 5_000), 600_000);
                        confirmed.incrementAndGet();
                        Thread.sleep(50);
                    } catch (TimeoutException e) {
                        System.out.println("gave up on a payment after ten minutes");
                    } catch (Exception e) {
                        System.out.println("payment failed: " + e.getMessage());
                    }
                }
            });
        }
        long before = 0;
        while (true) {
            Thread.sleep(1_000);
            client.wake();
            StringBuilder line = new StringBuilder();
            for (int i = 0; i < addresses.size(); i++) {
                try {
                    ServerStatus s = client.status(i);
                    line.append(String.format("  %d %-9s %s %s", i + 1, s.getRole().toLowerCase(),
                            s.getHeldCents() == s.getIssuedCents() ? "right" : "WRONG", s.getBooksChecksum()));
                } catch (Exception e) {
                    line.append(String.format("  %d down                    ", i + 1));
                }
            }
            long now = confirmed.get();
            System.out.printf("%6d confirmed (+%d)%s%n", now, now - before, line);
            before = now;
        }
    }
}
