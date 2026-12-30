package io.pennyproof.sim;

/** A promise was broken. */
public final class Violation extends RuntimeException {
    public Violation(String message) {
        super(message);
    }
}
