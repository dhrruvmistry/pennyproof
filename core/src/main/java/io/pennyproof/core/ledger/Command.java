package io.pennyproof.core.ledger;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** A request to change the books, as it is written in the log. */
public sealed interface Command {
    /** The name that makes a request safe to repeat. */
    String key();

    record Open(String key, String account) implements Command {}

    /** Puts new fake money into an account, taken from the system's cash account. */
    record Deposit(String key, String account, long cents) implements Command {}

    record Pay(String key, String from, String to, long cents) implements Command {}

    default byte[] encode() {
        return switch (this) {
            case Open c -> write(1, 0, c.key(), c.account());
            case Deposit c -> write(2, c.cents(), c.key(), c.account());
            case Pay c -> write(3, c.cents(), c.key(), c.from(), c.to());
        };
    }

    static Command decode(byte[] bytes) {
        ByteBuffer in = ByteBuffer.wrap(bytes);
        byte type = in.get();
        long cents = in.getLong();
        String key = readText(in);
        return switch (type) {
            case 1 -> new Open(key, readText(in));
            case 2 -> new Deposit(key, readText(in), cents);
            case 3 -> new Pay(key, readText(in), readText(in), cents);
            default -> throw new IllegalArgumentException("unknown command " + type);
        };
    }

    private static byte[] write(int type, long cents, String... texts) {
        byte[][] encoded = new byte[texts.length][];
        int size = 9;
        for (int i = 0; i < texts.length; i++) {
            encoded[i] = texts[i].getBytes(StandardCharsets.UTF_8);
            size += 4 + encoded[i].length;
        }
        ByteBuffer out = ByteBuffer.allocate(size).put((byte) type).putLong(cents);
        for (byte[] text : encoded) out.putInt(text.length).put(text);
        return out.array();
    }

    private static String readText(ByteBuffer in) {
        byte[] text = new byte[in.getInt()];
        in.get(text);
        return new String(text, StandardCharsets.UTF_8);
    }
}
