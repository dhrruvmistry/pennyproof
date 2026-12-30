package io.pennyproof.core.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.pennyproof.core.ledger.Receipt.Status;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LedgerTest {
    private final Ledger ledger = new Ledger();

    @BeforeEach
    void setUp() {
        ledger.apply(new Command.Open("o1", "ana"));
        ledger.apply(new Command.Open("o2", "ben"));
        ledger.apply(new Command.Deposit("d1", "ana", 1_000));
    }

    private Status pay(String key, String from, String to, long cents) {
        return ledger.apply(new Command.Pay(key, from, to, cents)).status();
    }

    @Test
    void movesMoney() {
        assertEquals(Status.OK, pay("p1", "ana", "ben", 250));
        assertEquals(Map.of("ana", 750L, "ben", 250L), ledger.accounts());
        assertEquals(1_000, ledger.issued());
        assertNull(ledger.audit());
    }

    @Test
    void chargesOnceHoweverOftenItIsAsked() {
        Command pay = new Command.Pay("p1", "ana", "ben", 10);
        Receipt first = ledger.apply(pay);
        assertFalse(first.repeat());
        for (int i = 0; i < 100; i++) {
            Receipt again = ledger.apply(pay);
            assertTrue(again.repeat());
            assertEquals(first.number(), again.number());
        }
        assertEquals(990, ledger.accounts().get("ana"));
    }

    @Test
    void aKeyBelongsToOneRequest() {
        pay("p1", "ana", "ben", 10);
        assertEquals(Status.KEY_REUSED, pay("p1", "ana", "ben", 11));
        assertEquals(990, ledger.accounts().get("ana"));
    }

    @Test
    void aRefusedPaymentStaysRefused() {
        assertEquals(Status.NOT_ENOUGH_MONEY, pay("p1", "ben", "ana", 1));
        ledger.apply(new Command.Deposit("d2", "ben", 100));
        assertEquals(Status.NOT_ENOUGH_MONEY, pay("p1", "ben", "ana", 1));
        assertEquals(Status.OK, pay("p2", "ben", "ana", 1));
    }

    @Test
    void refusesNonsense() {
        assertEquals(Status.INVALID, pay("a", "ana", "ben", 0));
        assertEquals(Status.INVALID, pay("b", "ana", "ben", -5));
        assertEquals(Status.INVALID, pay("c", "ana", "ana", 5));
        assertEquals(Status.INVALID, pay("d", Ledger.CASH, "ana", 5));
        assertEquals(Status.INVALID, pay("e", "ana", Ledger.CASH, 5));
        assertEquals(Status.INVALID, pay("f", "ana", "ben", Long.MAX_VALUE));
        assertEquals(Status.INVALID, pay(" ", "ana", "ben", 5));
        assertEquals(Status.NO_SUCH_ACCOUNT, pay("g", "ana", "nobody", 5));
        assertEquals(Status.ACCOUNT_EXISTS, ledger.apply(new Command.Open("h", "ana")).status());
        assertEquals(1_000, ledger.held());
    }

    @Test
    void comesBackTheSameFromASnapshot() {
        pay("p1", "ana", "ben", 250);
        pay("p2", "ben", "ana", 9_999);
        Ledger copy = new Ledger();
        copy.restore(ledger.snapshot());
        assertEquals(ledger.lines(), copy.lines());
        assertEquals(ledger.accounts(), copy.accounts());
        assertTrue(copy.apply(new Command.Pay("p1", "ana", "ben", 250)).repeat());
    }
}
