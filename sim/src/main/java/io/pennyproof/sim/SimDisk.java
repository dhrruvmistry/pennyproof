package io.pennyproof.sim;

import io.pennyproof.core.log.Disk;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.random.RandomGenerator;

/** A disk in memory that loses, tears and damages data the way real ones do. */
public final class SimDisk implements Disk {
    private final RandomGenerator random;
    private final boolean lies;
    private byte[] saved = new byte[0];
    private final ByteArrayOutputStream waiting = new ByteArrayOutputStream();
    private int lastWriteAt;
    private boolean damaged;

    /** Chance that the power goes at any one step, and that a save fails. */
    double powerCuts;
    double failedSaves;

    SimDisk(RandomGenerator random, boolean lies) {
        this.random = random;
        this.lies = lies;
    }

    private void maybeCut() {
        if (powerCuts > 0 && random.nextDouble() < powerCuts) throw new PowerCut();
    }

    @Override
    public byte[] read() {
        return saved.clone();
    }

    @Override
    public void append(byte[] bytes) {
        maybeCut();
        waiting.writeBytes(bytes);
        maybeCut();
    }

    @Override
    public void sync() throws IOException {
        if (failedSaves > 0 && random.nextDouble() < failedSaves) throw new IOException("the disk failed to save");
        if (lies) return;
        if (waiting.size() > 0) lastWriteAt = saved.length;
        saved = join(saved, waiting.toByteArray());
        waiting.reset();
        maybeCut();
    }

    @Override
    public void replace(byte[] bytes) {
        maybeCut();
        saved = bytes.clone();
        waiting.reset();
        lastWriteAt = 0;
        damaged = false;
        maybeCut();
    }

    /** The power goes. Of what was never saved, any part may have made it, and any of that may be garbage. */
    void losePower() {
        byte[] lost = waiting.toByteArray();
        waiting.reset();
        if (lost.length == 0 || random.nextInt(3) == 0) return;
        byte[] survived = Arrays.copyOf(lost, random.nextInt(lost.length + 1));
        if (survived.length > 0 && random.nextBoolean()) survived[random.nextInt(survived.length)] ^= 0x5A;
        if (survived.length > 0) lastWriteAt = saved.length;
        saved = join(saved, survived);
    }

    /** Damages one byte of older saved data. Returns false when there isn't any yet. */
    boolean rot() {
        if (lastWriteAt == 0) return false;
        saved[random.nextInt(lastWriteAt)] ^= (byte) (1 << random.nextInt(8));
        damaged = true;
        return true;
    }

    boolean damaged() {
        return damaged;
    }

    private static byte[] join(byte[] a, byte[] b) {
        byte[] both = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, both, a.length, b.length);
        return both;
    }
}
