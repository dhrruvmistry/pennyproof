package io.pennyproof.core.log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32C;

/**
 * Everything a server must remember: its term, its vote, a snapshot and the entries after it.
 *
 * <p>Changes collect in memory and {@link #sync()} writes them as one checksummed frame followed by one fsync. So a
 * damaged frame at the very end is a write that never finished and is dropped, while a damaged frame with a good one
 * after it had been saved, and the server refuses to start.
 */
public final class DurableLog {
    private static final int MAGIC = 0x50454E4E;
    private static final int HEADER = 12;
    private static final byte META = 1, ENTRY = 2, TRUNCATE = 3, SNAPSHOT = 4;
    public static final int NOBODY = -1;

    private final Disk disk;
    private final List<Entry> entries = new ArrayList<>();
    private final ByteArrayOutputStream unsaved = new ByteArrayOutputStream();
    private long term;
    private int votedFor = NOBODY;
    private long snapshotIndex;
    private long snapshotTerm;
    private byte[] snapshot = new byte[0];

    public DurableLog(Disk disk) throws IOException {
        this.disk = disk;
        byte[] file = disk.read();
        if (file.length == 0) {
            rewrite();
            return;
        }
        int end = load(file);
        // Clear away a torn tail so that new frames never land behind garbage.
        if (end < file.length) rewrite();
    }

    private int load(byte[] file) throws IOException {
        int at = 0;
        while (at < file.length) {
            int length = goodFrame(file, at);
            if (length < 0) {
                // The first frame is only ever written by an atomic replace, so it can't be a torn write.
                if (at == 0) throw new CorruptLogException("the first saved frame is damaged");
                for (int later = at + 1; later <= file.length - HEADER; later++) {
                    if (goodFrame(file, later) >= 0) {
                        throw new CorruptLogException("saved data at byte " + at + " is damaged");
                    }
                }
                return at;
            }
            readRecords(ByteBuffer.wrap(file, at + HEADER, length));
            at += HEADER + length;
        }
        return at;
    }

    /** The payload length of the frame at this position, or -1 when it isn't a complete, undamaged frame. */
    private static int goodFrame(byte[] file, int at) {
        if (file.length - at < HEADER) return -1;
        ByteBuffer header = ByteBuffer.wrap(file, at, HEADER);
        if (header.getInt() != MAGIC) return -1;
        int length = header.getInt();
        int sum = header.getInt();
        if (length <= 0 || length > file.length - at - HEADER) return -1;
        return checksum(file, at + HEADER, length) == sum ? length : -1;
    }

    private static int checksum(byte[] bytes, int from, int length) {
        CRC32C crc = new CRC32C();
        crc.update(bytes, from, length);
        return (int) crc.getValue();
    }

    private void readRecords(ByteBuffer in) throws IOException {
        try {
            while (in.hasRemaining()) {
                switch (in.get()) {
                    case META -> {
                        term = in.getLong();
                        votedFor = in.getInt();
                    }
                    case ENTRY -> {
                        Entry entry = new Entry(in.getLong(), in.getLong(), readBytes(in));
                        if (entry.index() != lastIndex() + 1) {
                            throw new CorruptLogException("entry " + entry.index() + " follows " + lastIndex());
                        }
                        entries.add(entry);
                    }
                    case TRUNCATE -> dropFrom(in.getLong());
                    case SNAPSHOT -> {
                        snapshotIndex = in.getLong();
                        snapshotTerm = in.getLong();
                        snapshot = readBytes(in);
                    }
                    default -> throw new CorruptLogException("unknown record type");
                }
            }
        } catch (BufferUnderflowException e) {
            throw new CorruptLogException("a saved record is cut short");
        }
    }

    private static byte[] readBytes(ByteBuffer in) {
        byte[] bytes = new byte[in.getInt()];
        in.get(bytes);
        return bytes;
    }

    public long term() {
        return term;
    }

    public int votedFor() {
        return votedFor;
    }

    public long snapshotIndex() {
        return snapshotIndex;
    }

    public long snapshotTerm() {
        return snapshotTerm;
    }

    public byte[] snapshot() {
        return snapshot;
    }

    public long lastIndex() {
        return snapshotIndex + entries.size();
    }

    public long lastTerm() {
        return termAt(lastIndex());
    }

    /** The term of an entry we hold, or of the last one inside the snapshot. */
    public long termAt(long index) {
        return index == snapshotIndex ? snapshotTerm : get(index).term();
    }

    public Entry get(long index) {
        return entries.get(Math.toIntExact(index - snapshotIndex - 1));
    }

    /** A copy of up to {@code max} entries starting at {@code from}. */
    public List<Entry> from(long from, int max) {
        int start = Math.toIntExact(from - snapshotIndex - 1);
        return List.copyOf(entries.subList(start, Math.min(entries.size(), start + max)));
    }

    public void vote(long newTerm, int candidate) {
        term = newTerm;
        votedFor = candidate;
        writeMeta(unsaved);
    }

    public void append(Entry entry) {
        if (entry.index() != lastIndex() + 1) {
            throw new IllegalArgumentException("entry " + entry.index() + " can't follow " + lastIndex());
        }
        entries.add(entry);
        writeEntry(unsaved, entry);
    }

    /** Removes this entry and all after it. */
    public void truncateFrom(long index) {
        dropFrom(index);
        unsaved.writeBytes(ByteBuffer.allocate(9).put(TRUNCATE).putLong(index).array());
    }

    private void dropFrom(long index) {
        entries.subList(Math.toIntExact(index - snapshotIndex - 1), entries.size()).clear();
    }

    /** Replaces everything up to {@code index} with a snapshot, keeping later entries when they follow on from it. */
    public void compact(long index, long termAtIndex, byte[] state) throws IOException {
        boolean followsOn = index <= lastIndex() && index >= snapshotIndex && termAt(index) == termAtIndex;
        List<Entry> kept = followsOn ? from(index + 1, Integer.MAX_VALUE / 2) : List.of();
        entries.clear();
        entries.addAll(kept);
        snapshotIndex = index;
        snapshotTerm = termAtIndex;
        snapshot = state;
        rewrite();
    }

    public boolean hasUnsaved() {
        return unsaved.size() > 0;
    }

    /** Makes every change so far durable. If this throws, the server must stop and start again from disk. */
    public void sync() throws IOException {
        if (!hasUnsaved()) return;
        disk.append(frame(unsaved.toByteArray()));
        disk.sync();
        unsaved.reset();
    }

    private void rewrite() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ByteBuffer.allocate(21 + snapshot.length).put(SNAPSHOT)
                .putLong(snapshotIndex).putLong(snapshotTerm).putInt(snapshot.length).put(snapshot).array());
        writeMeta(out);
        for (Entry entry : entries) writeEntry(out, entry);
        disk.replace(frame(out.toByteArray()));
        unsaved.reset();
    }

    private void writeMeta(ByteArrayOutputStream out) {
        out.writeBytes(ByteBuffer.allocate(13).put(META).putLong(term).putInt(votedFor).array());
    }

    private static void writeEntry(ByteArrayOutputStream out, Entry entry) {
        out.writeBytes(ByteBuffer.allocate(21 + entry.data().length).put(ENTRY)
                .putLong(entry.index()).putLong(entry.term()).putInt(entry.data().length).put(entry.data()).array());
    }

    private static byte[] frame(byte[] payload) {
        return ByteBuffer.allocate(HEADER + payload.length)
                .putInt(MAGIC).putInt(payload.length).putInt(checksum(payload, 0, payload.length)).put(payload).array();
    }
}
