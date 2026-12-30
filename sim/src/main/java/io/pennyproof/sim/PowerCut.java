package io.pennyproof.sim;

/** Thrown in the middle of whatever a simulated server was doing when its power goes. */
final class PowerCut extends RuntimeException {
    PowerCut() {
        super("power cut", null, false, false);
    }
}
