package io.pennyproof.core.ledger;

import java.nio.ByteBuffer;

/**
 * The answer to a command.
 *
 * @param number this request's place in the books, counting from 1. Zero when it never entered them
 * @param repeat true when the key had been used for this same request before, so nothing happened this time
 */
public record Receipt(Status status, long number, boolean repeat) {
    public enum Status { OK, NOT_ENOUGH_MONEY, NO_SUCH_ACCOUNT, ACCOUNT_EXISTS, KEY_REUSED, INVALID }

    public byte[] encode() {
        return ByteBuffer.allocate(10).put((byte) status.ordinal()).putLong(number).put((byte) (repeat ? 1 : 0)).array();
    }

    public static Receipt decode(byte[] bytes) {
        ByteBuffer in = ByteBuffer.wrap(bytes);
        return new Receipt(Status.values()[in.get()], in.getLong(), in.get() == 1);
    }
}
