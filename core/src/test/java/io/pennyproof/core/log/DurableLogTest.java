package io.pennyproof.core.log;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DurableLogTest {
    @TempDir
    Path folder;
    Path file;

    @BeforeEach
    void setUp() {
        file = folder.resolve("log");
    }

    private interface Use {
        void with(DurableLog log) throws IOException;
    }

    private void open(Use use) throws IOException {
        try (FileDisk disk = new FileDisk(file)) {
            use.with(new DurableLog(disk));
        }
    }

    private static Entry entry(long index, long term) {
        return new Entry(index, term, ("entry " + index).getBytes());
    }

    private void saveThree() throws IOException {
        open(log -> {
            for (int i = 1; i <= 3; i++) {
                log.vote(i, i);
                log.append(entry(i, i));
                log.sync();
            }
        });
    }

    @Test
    void remembersEverythingAfterARestart() throws IOException {
        saveThree();
        open(log -> {
            assertEquals(3, log.term());
            assertEquals(3, log.votedFor());
            assertEquals(3, log.lastIndex());
            assertArrayEquals("entry 2".getBytes(), log.get(2).data());
        });
    }

    @Test
    void forgetsWhatWasNeverSynced() throws IOException {
        saveThree();
        open(log -> log.append(entry(4, 3)));
        open(log -> assertEquals(3, log.lastIndex()));
    }

    @Test
    void dropsATornLastWriteWhereverItWasCut() throws IOException {
        saveThree();
        long before = Files.size(file);
        open(log -> {
            log.append(entry(4, 3));
            log.sync();
        });
        byte[] whole = Files.readAllBytes(file);
        for (int length = (int) before; length < whole.length; length++) {
            Files.write(file, Arrays.copyOf(whole, length));
            open(log -> {
                assertEquals(3, log.lastIndex());
                log.append(entry(4, 9));
                log.sync();
            });
            open(log -> assertEquals(9, log.termAt(4)));
        }
    }

    @Test
    void refusesToStartWhenAnyOlderByteIsDamaged() throws IOException {
        saveThree();
        byte[] good = Files.readAllBytes(file);
        // Each of the last three frames is one vote (13), one entry (21 + 7) and a header (12).
        int lastFrame = good.length - 53;
        for (int at = 0; at < lastFrame; at++) {
            byte[] bad = good.clone();
            bad[at] ^= 1;
            Files.write(file, bad);
            assertThrows(CorruptLogException.class, () -> open(log -> {}), "byte " + at);
        }
    }

    @Test
    void truncatesAndSnapshots() throws IOException {
        saveThree();
        open(log -> {
            log.truncateFrom(3);
            log.append(entry(3, 7));
            log.append(entry(4, 7));
            log.sync();
            log.compact(3, 7, "state".getBytes());
        });
        open(log -> {
            assertEquals(3, log.snapshotIndex());
            assertEquals(7, log.termAt(3));
            assertEquals(4, log.lastIndex());
            assertArrayEquals("state".getBytes(), log.snapshot());
            log.compact(10, 8, "newer".getBytes());
            assertEquals(10, log.lastIndex());
        });
        open(log -> assertEquals(8, log.lastTerm()));
    }

    @Test
    void twoServersCannotShareOneFile() throws IOException {
        try (FileDisk first = new FileDisk(file)) {
            first.append(new byte[1]);
            assertThrows(Exception.class, () -> new FileDisk(file));
        }
    }
}
