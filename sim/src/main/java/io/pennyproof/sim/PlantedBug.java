package io.pennyproof.sim;

/** Classic mistakes, put in on purpose to prove the checks would notice them. */
public enum PlantedBug {
    SKIP_FSYNC("Says a payment is saved before it has reached the disk"),
    FORGET_VOTE("Forgets who it voted for when it restarts"),
    TWO_OF_FIVE("Confirms with two servers instead of three"),
    OLD_TERM_COMMIT("Counts entries from an old leader as confirmed too early"),
    STALE_READ("Shows balances without checking it is still the leader"),
    NO_DUPLICATE_CHECK("Charges again when a payment is sent again");

    public final String description;

    PlantedBug(String description) {
        this.description = description;
    }
}
