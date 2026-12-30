package io.pennyproof.core.log;

import java.io.IOException;

/** Data that had been saved is damaged. Starting anyway could forget a confirmed payment, so we don't. */
public final class CorruptLogException extends IOException {
    public CorruptLogException(String message) {
        super(message);
    }
}
