package io.pennyproof.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ChaosTest {
    @Test
    void keepsEveryPromiseThroughThousandsOfDisasters() {
        List<ChaosRun.Report> broken = LongStream.rangeClosed(1, 5_000).parallel()
                .mapToObj(seed -> ChaosRun.run(seed, null, null)).filter(r -> r.violation() != null).toList();
        assertEquals(List.of(), broken);
    }

    @Test
    void theSameSeedGivesTheSameRun() {
        for (long seed = 1; seed <= 50; seed++) {
            assertEquals(ChaosRun.run(seed, null, null), ChaosRun.run(seed, null, null));
        }
    }

    /** If the checks can't see a classic mistake, a clean result means nothing. */
    @ParameterizedTest
    @EnumSource(PlantedBug.class)
    void noticesPlantedBugs(PlantedBug bug) {
        // The rarest one needs about 8,000 runs to show up, so go straight to a run known to show it.
        LongStream seeds = bug == PlantedBug.OLD_TERM_COMMIT ? LongStream.of(19) : LongStream.rangeClosed(1, 2_000);
        ChaosRun.Report caught = seeds.parallel().mapToObj(seed -> ChaosRun.run(seed, bug, null))
                .filter(r -> r.violation() != null).findAny().orElse(null);
        assertNotNull(caught, bug + " went unnoticed");
        ChaosRun.Report again = ChaosRun.run(caught.seed(), bug, null);
        assertEquals(caught, again);
        assertTrue(again.violatedAt() >= 0);
    }
}
