package io.pennyproof.core.log;

/** One position in the replicated log. Empty data is the marker a new leader writes. */
public record Entry(long index, long term, byte[] data) {}
