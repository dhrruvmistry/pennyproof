package io.pennyproof.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class PlaygroundTest {
    private final Playground play = new Playground(7);
    private final List<String> notes = new ArrayList<>();
    private Frame frame;

    private void run(int seconds) {
        for (int i = 0; i < seconds * 20; i++) {
            frame = play.advance(50);
            frame.notes().forEach(n -> notes.add(n.text()));
        }
        assertNull(frame.money().broken());
    }

    private int leader() {
        for (int i = 0; i < 5; i++) if (frame.servers().get(i).role().equals("LEADER")) return i;
        return -1;
    }

    private boolean told(String text) {
        return notes.stream().anyMatch(n -> n.contains(text));
    }

    @Test
    void replacesAKilledLeader() {
        run(1);
        int first = leader();
        play.kill(first);
        run(12);
        int paid = frame.money().payments();
        assertTrue(leader() >= 0 && leader() != first);
        run(5);
        assertTrue(frame.money().payments() > paid);
    }

    @Test
    void waitsWithoutAMajorityAndRecovers() {
        run(2);
        play.kill(0);
        play.kill(1);
        play.kill(2);
        run(6);
        int paid = frame.money().payments();
        run(15);
        assertEquals(paid, frame.money().payments());
        assertTrue(told("Waiting beats guessing"));
        play.start(0);
        run(15);
        assertTrue(frame.money().payments() > paid);
        assertEquals(1_000_000, frame.money().actual());
    }

    @Test
    void theSmallSideOfASplitStopsTakingPayments() {
        run(1);
        int first = leader();
        play.split(List.of(first, (first + 1) % 5));
        run(15);
        assertTrue(told("can't reach a majority"));
        assertTrue(told("won the votes of a majority"));
        play.heal();
        run(10);
        assertEquals(1, frame.servers().stream().map(Frame.ServerView::leader).distinct().count());
    }

    @Test
    void chargesOnceForAHundredCopies() {
        run(1);
        play.autopay(false);
        play.repeat();
        run(6);
        assertTrue(told("was charged once"));
    }

    @Test
    void comesBackFromACrashOfEverything() {
        run(5);
        int paid = frame.money().payments();
        play.crashEverything();
        run(1);
        assertEquals(-1, frame.money().actual());
        run(16);
        assertTrue(frame.money().payments() > paid);
        assertEquals(1_000_000, frame.money().actual());
    }

    @Test
    void survivesAVisitorPressingEverything() {
        for (int seed = 0; seed < 100; seed++) {
            Random random = new Random(seed);
            Playground wild = new Playground(seed);
            for (int i = 0; i < 60; i++) {
                switch (random.nextInt(9)) {
                    case 0, 1 -> wild.kill(random.nextInt(5));
                    case 2, 3 -> wild.start(random.nextInt(5));
                    case 4 -> wild.split(List.of(random.nextInt(5), random.nextInt(5)));
                    case 5 -> wild.heal();
                    case 6 -> wild.loseMessages(random.nextBoolean());
                    case 7 -> wild.repeat();
                    default -> wild.crashEverything();
                }
                Frame last = wild.advance(random.nextInt(3_000));
                assertNull(last.money().broken(), "seed " + seed);
            }
        }
    }
}
