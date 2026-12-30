package io.pennyproof.live;

import java.util.List;
import java.util.Map;

/** What the website is sent, about twenty times a second. Only what changed is in the lists. */
public record Frame(long now, List<ServerView> servers, List<Flight> flights, List<Note> notes,
        List<PaymentView> payments, Money money, boolean losingMessages) {

    /** @param reach how many servers it can talk to, itself included */
    public record ServerView(boolean up, String role, long term, int votedFor, int leader, long confirmed, long saved,
            int group, int reach, long cents) {}

    /** A message on its way. {@code lost} ones vanish halfway. */
    public record Flight(int from, int to, String kind, long sentAt, long arrivesAt, boolean lost) {}

    /** One line of the story. */
    public record Note(long at, String tone, String text) {}

    public record PaymentView(int id, long at, String from, String to, long cents, String state, int copies,
            long number) {}

    /**
     * @param expected what customers must hold in total
     * @param actual   what they do hold, or -1 while every server is down
     * @param broken   the promise that was broken, or null
     */
    public record Money(long expected, long actual, int payments, String broken, Map<String, Long> balances) {}
}
