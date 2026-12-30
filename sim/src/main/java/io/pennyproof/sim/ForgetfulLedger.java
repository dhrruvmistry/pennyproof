package io.pennyproof.sim;

import io.pennyproof.core.ledger.Command;
import io.pennyproof.core.ledger.Ledger;
import io.pennyproof.core.raft.StateMachine;

/** A planted bug: a payment sent twice is treated as two payments. */
record ForgetfulLedger(Ledger ledger) implements StateMachine {
    @Override
    public byte[] apply(byte[] bytes) {
        Command command = Command.decode(bytes);
        if (command instanceof Command.Pay pay && ledger.find(pay.key()) != null) {
            String key = pay.key() + "/" + ledger.lines().size();
            return ledger.apply(new Command.Pay(key, pay.from(), pay.to(), pay.cents())).encode();
        }
        return ledger.apply(bytes);
    }

    @Override
    public byte[] snapshot() {
        return ledger.snapshot();
    }

    @Override
    public void restore(byte[] snapshot) {
        ledger.restore(snapshot);
    }
}
