package io.pennyproof.server;

import io.grpc.StatusRuntimeException;
import io.pennyproof.server.proto.DepositRequest;
import io.pennyproof.server.proto.OpenRequest;
import io.pennyproof.server.proto.Receipt;
import io.pennyproof.server.proto.ServerStatus;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

/**
 * Starts five real server processes on this machine, measures them, and kills them with {@code kill -9} while payments
 * are flowing. Prints the results as JSON. {@code [SECONDS_PER_SPEED_TEST] [KILLS]}
 */
public final class Bench {
    private static final int SERVERS = 5, ACCOUNTS = 1_000, PORT = 7101;
    private static final long DEPOSIT = 1_000_000;

    private record Paid(String from, String to, long cents, long number) {}

    private final Path folder;
    private final List<String> addresses = IntStream.range(0, SERVERS).mapToObj(i -> "127.0.0.1:" + (PORT + i)).toList();
    private final Process[] processes = new Process[SERVERS];
    private final PennyClient client = new PennyClient(addresses);
    private final Map<String, Paid> confirmed = new ConcurrentHashMap<>();
    private final AtomicLong keys = new AtomicLong();
    private final AtomicLong gaveUp = new AtomicLong();

    private Bench(Path folder) {
        this.folder = folder;
    }

    public static void main(String[] args) throws Exception {
        int seconds = args.length > 0 ? Integer.parseInt(args[0]) : 10;
        int kills = args.length > 1 ? Integer.parseInt(args[1]) : 20;
        Path folder = Files.createTempDirectory("pennyproof-bench");
        Bench bench = new Bench(folder);
        // Never leave servers running behind us, whatever happens here.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (int i = 0; i < SERVERS; i++) bench.kill(i);
            try (var files = Files.walk(folder)) {
                files.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(File::delete);
            } catch (Exception ignored) {
                // Only temporary files.
            }
        }));
        bench.run(seconds, kills);
        System.exit(0);
    }

    private void run(int seconds, int kills) throws Exception {
        for (int i = 0; i < SERVERS; i++) start(i);
        prepare();
        say("warming up");
        load(256, seconds);
        List<String> speeds = new ArrayList<>();
        for (int customers : new int[] {1, 64, 512}) {
            speeds.add(load(customers, seconds));
            say(speeds.getLast());
        }
        String failover = killLeaders(kills);
        say(failover);
        double withoutTwo = loseTwo();
        boolean refused = loseThree();
        double all = killEverything();
        String books = checkBooks();
        System.out.printf("""
                {
                  "machine": "%s, %d cores, all five servers on one computer",
                  "speed": [%s],
                  "leaderKilled": %s,
                  "recoveryAfterLosingTwoMs": %.0f,
                  "refusedWithTwoLeft": %b,
                  "recoveryAfterKillingAllFiveMs": %.0f,
                  "books": %s
                }
                """, System.getProperty("os.name") + " " + System.getProperty("os.arch"),
                Runtime.getRuntime().availableProcessors(), String.join(", ", speeds), failover, withoutTwo, refused, all,
                books);
    }

    private static void say(String text) {
        System.err.println(text);
    }

    // Processes

    private void start(int id) throws Exception {
        Path log = folder.resolve("server-" + id + ".out");
        processes[id] = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx512m",
                "-cp", System.getProperty("java.class.path"), Main.class.getName(), Integer.toString(id),
                String.join(",", addresses), folder.resolve("data-" + id).toString(), Integer.toString(PORT + 100 + id))
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile())).start();
    }

    private void kill(int id) {
        Process process = processes[id];
        if (process == null) return;
        process.destroyForcibly();
        try {
            process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private ServerStatus status(int id) {
        try {
            return client.status(id);
        } catch (StatusRuntimeException e) {
            return null;
        }
    }

    private int leader() throws InterruptedException {
        while (true) {
            ServerStatus best = IntStream.range(0, SERVERS).mapToObj(this::status)
                    .filter(s -> s != null && s.getRole().equals("LEADER"))
                    .max(Comparator.comparingLong(ServerStatus::getTerm)).orElse(null);
            if (best != null) return best.getId();
            Thread.sleep(50);
        }
    }

    /** Waits until every server is up and has the leader's entries, give or take what is in flight. */
    private void settle() throws InterruptedException {
        client.wake();
        long deadline = System.nanoTime() + 60_000_000_000L;
        while (System.nanoTime() < deadline) {
            long[] at = IntStream.range(0, SERVERS).mapToObj(this::status)
                    .mapToLong(s -> s == null ? Long.MIN_VALUE / 4 : s.getConfirmedIndex()).sorted().toArray();
            if (at[0] >= 0 && at[SERVERS - 1] - at[0] < 2_000) return;
            Thread.sleep(100);
        }
        throw new IllegalStateException("the servers did not catch up");
    }

    // Payments

    private void prepare() throws Exception {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < ACCOUNTS; i++) {
                String account = "account-" + i;
                pool.submit(() -> {
                    client.ask(s -> s.open(OpenRequest.newBuilder().setKey("open-" + account).setAccount(account).build()),
                            60_000);
                    return client.ask(s -> s.deposit(DepositRequest.newBuilder().setKey("deposit-" + account)
                            .setAccount(account).setCents(DEPOSIT).build()), 60_000);
                });
            }
        }
        ServerStatus status = client.status(leader());
        if (status.getHeldCents() != ACCOUNTS * DEPOSIT) throw new IllegalStateException("deposits went wrong");
    }

    private void payOnce(long patience) throws Exception {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        int from = random.nextInt(ACCOUNTS);
        int to = (from + 1 + random.nextInt(ACCOUNTS - 1)) % ACCOUNTS;
        long cents = random.nextLong(1, 5_000);
        String key = "pay-" + keys.incrementAndGet();
        Receipt receipt = client.pay(key, "account-" + from, "account-" + to, cents, patience);
        if (receipt.getResult() == Receipt.Result.OK) {
            confirmed.put(key, new Paid("account-" + from, "account-" + to, cents, receipt.getNumber()));
        }
    }

    private String load(int customers, int seconds) throws Exception {
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        List<List<Long>> times = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < customers; i++) {
                List<Long> mine = new ArrayList<>();
                times.add(mine);
                pool.submit(() -> {
                    while (System.nanoTime() < end) {
                        long started = System.nanoTime();
                        payOnce(30_000);
                        mine.add(System.nanoTime() - started);
                    }
                    return null;
                });
            }
        }
        long[] sorted = times.stream().flatMap(List::stream).mapToLong(Long::longValue).sorted().toArray();
        return String.format("{\"customers\": %d, \"paymentsPerSecond\": %d, \"medianMs\": %.1f, \"p99Ms\": %.1f}",
                customers, sorted.length / seconds, at(sorted, .5) / 1e6, at(sorted, .99) / 1e6);
    }

    private static double at(long[] sorted, double share) {
        return sorted.length == 0 ? 0 : sorted[(int) Math.min(sorted.length - 1, share * sorted.length)];
    }

    // Damage

    /** Milliseconds until a payment first sent after this moment is confirmed. */
    private double untilPaid(long since) throws Exception {
        client.wake();
        payOnce(60_000);
        return (System.nanoTime() - since) / 1e6;
    }

    private String killLeaders(int kills) throws Exception {
        long[] nanos = new long[kills];
        boolean[] stop = new boolean[1];
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 64; i++) {
                pool.submit(() -> {
                    while (!stop[0]) {
                        try {
                            payOnce(30_000);
                        } catch (Exception e) {
                            gaveUp.incrementAndGet();
                        }
                        Thread.sleep(2);
                    }
                    return null;
                });
            }
            for (int i = 0; i < kills; i++) {
                int leader = leader();
                long started = System.nanoTime();
                kill(leader);
                nanos[i] = (long) (untilPaid(started) * 1e6);
                start(leader);
                settle();
            }
            stop[0] = true;
        }
        Arrays.sort(nanos);
        return String.format("{\"kills\": %d, \"medianMs\": %.0f, \"worstMs\": %.0f}", kills, at(nanos, .5) / 1e6,
                nanos[kills - 1] / 1e6);
    }

    private double loseTwo() throws Exception {
        int leader = leader();
        long started = System.nanoTime();
        kill(leader);
        kill((leader + 1) % SERVERS);
        double took = untilPaid(started);
        start(leader);
        start((leader + 1) % SERVERS);
        settle();
        return took;
    }

    /** With only two of five left, nothing may be confirmed. */
    private boolean loseThree() throws Exception {
        int leader = leader();
        for (int i = 0; i < 3; i++) kill((leader + i) % SERVERS);
        boolean refused;
        try {
            payOnce(5_000);
            refused = false;
        } catch (java.util.concurrent.TimeoutException e) {
            refused = true;
        }
        for (int i = 0; i < 3; i++) start((leader + i) % SERVERS);
        settle();
        return refused;
    }

    private double killEverything() throws Exception {
        for (int i = 0; i < SERVERS; i++) kill(i);
        long started = System.nanoTime();
        for (int i = 0; i < SERVERS; i++) start(i);
        double took = untilPaid(started);
        settle();
        return took;
    }

    /** Sends every confirmed payment once more. Each must be known already, under the same number. */
    private String checkBooks() throws Exception {
        say("sending all " + confirmed.size() + " confirmed payments again");
        AtomicLong lost = new AtomicLong();
        try (ExecutorService pool = Executors.newFixedThreadPool(400, Thread.ofVirtual().factory())) {
            confirmed.forEach((key, paid) -> pool.submit(() -> {
                try {
                    Receipt again = client.pay(key, paid.from(), paid.to(), paid.cents(), 30_000);
                    if (!again.getRepeat() || again.getNumber() != paid.number()) lost.incrementAndGet();
                } catch (Exception e) {
                    lost.incrementAndGet();
                }
            }));
        }
        Thread.sleep(1_000);
        List<ServerStatus> all = IntStream.range(0, SERVERS).mapToObj(client::status).toList();
        boolean same = all.stream().map(ServerStatus::getBooksChecksum).distinct().count() == 1;
        boolean right = all.stream().allMatch(s -> s.getHeldCents() == ACCOUNTS * DEPOSIT
                && s.getIssuedCents() == ACCOUNTS * DEPOSIT);
        return String.format("{\"confirmedPayments\": %d, \"lostOrDoubled\": %d, \"expectedCents\": %d, "
                + "\"moneyIsRight\": %b, \"allFiveAgree\": %b}", confirmed.size(), lost.get(), ACCOUNTS * DEPOSIT, right,
                same);
    }
}
