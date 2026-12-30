package io.pennyproof.sim;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;

/** {@code --runs 10000 [--from 1] [--bug NAME]} to look for trouble, {@code --seed 42 [--bug NAME]} to replay one run. */
public final class Main {
    public static void main(String[] args) {
        Map<String, String> options = new HashMap<>();
        for (int i = 0; i + 1 < args.length; i += 2) options.put(args[i], args[i + 1]);
        PlantedBug bug = options.containsKey("--bug") ? PlantedBug.valueOf(options.get("--bug")) : null;
        if (options.containsKey("--seed")) {
            System.out.println(ChaosRun.run(Long.parseLong(options.get("--seed")), bug, System.out::println));
            return;
        }
        long from = Long.parseLong(options.getOrDefault("--from", "1"));
        long runs = Long.parseLong(options.getOrDefault("--runs", "1000"));
        long started = System.nanoTime();
        List<ChaosRun.Report> reports = LongStream.range(from, from + runs).parallel()
                .mapToObj(seed -> ChaosRun.run(seed, bug, null)).toList();
        double seconds = (System.nanoTime() - started) / 1e9;
        List<ChaosRun.Report> broken = reports.stream().filter(r -> r.violation() != null).toList();
        System.out.printf("%,d runs in %.1f s, %,.1f simulated hours%n", runs, seconds,
                reports.stream().mapToLong(ChaosRun.Report::simulatedMillis).sum() / 3_600_000.0);
        System.out.printf("%,d confirmed requests, %,d crashes, %,d power cuts mid-write, %,d failed saves, "
                        + "%,d splits, %,d damaged disks, %,d messages (%,d lost), %,d elections%n",
                sum(reports, ChaosRun.Report::confirmed), sum(reports, ChaosRun.Report::crashes),
                sum(reports, ChaosRun.Report::powerCuts), sum(reports, ChaosRun.Report::failedSaves),
                sum(reports, ChaosRun.Report::splits), sum(reports, ChaosRun.Report::damagedDisks),
                reports.stream().mapToLong(ChaosRun.Report::messages).sum(),
                reports.stream().mapToLong(ChaosRun.Report::lostMessages).sum(),
                sum(reports, ChaosRun.Report::elections));
        System.out.printf("%,d runs broke a promise%n", broken.size());
        broken.stream().limit(10).forEach(r -> System.out.println("  seed " + r.seed() + ": " + r.violation()));
        if (!broken.isEmpty() && bug == null) System.exit(1);
    }

    private static long sum(List<ChaosRun.Report> reports, java.util.function.ToIntFunction<ChaosRun.Report> field) {
        return reports.stream().mapToLong(field::applyAsInt).sum();
    }
}
