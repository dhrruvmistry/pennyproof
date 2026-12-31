# PennyProof

The payment system you're invited to break.

PennyProof is a payment ledger that runs on five servers. It doesn't lose or duplicate a confirmed payment when servers crash or the network splits. The election, the crash-safe log and the books are written from scratch in Java 21. The money is fake.

**[Try it live](https://pennyproof.vercel.app)**

On the website you get five servers of your own. Kill the leader, cut the network, send one payment a hundred times or crash everything, and watch the total stay right to the cent.

## What it does

- **Elects a leader.** The servers choose one with the Raft algorithm. If it dies, the others elect another.
- **Confirms by majority.** A payment is confirmed once three of five servers have saved it, so any two can be down.
- **Recovers from crashes.** Each server writes to its own checksummed log and waits for the disk before it votes or answers. A torn last write is dropped. Damaged older data makes the server refuse to start.
- **Charges once.** Every payment has a key, stored with its result. Sending it again returns the first answer.
- **Keeps double-entry books.** Every payment has a debit and a credit in whole cents. Customers' balances can't go below zero.
- **Waits instead of guessing.** Without a majority, a leader confirms nothing and shows no balances.

## How it's tested

The protocol, log and ledger never touch the clock, network, disk or random numbers directly. So the same code runs in the real servers and in a simulator that controls all four from one seed.

Each simulated run mixes crashes, power cuts in the middle of a write, network splits, lost, late and doubled messages, frozen servers, failing saves and damaged disks. The checks run all the way through:

1. No two leaders in one term.
2. Every server applies the same entry at the same position.
3. Every confirmed payment is in the final books, once.
4. Customers hold exactly the money that was handed out.
5. A confirmed read includes everything confirmed before it was asked for.
6. Once the trouble stops, the servers agree and take payments again.

To show the checks can fail, six classic mistakes can be switched on. The simulator catches each one, and the tests make sure it still does.

```sh
./gradlew -q :sim:installDist
sim/build/install/sim/bin/sim --runs 10000                      # look for trouble
sim/build/install/sim/bin/sim --seed 19 --bug OLD_TERM_COMMIT   # replay one run, step by step
```

The benchmark starts five real server processes and stops them with `kill -9` while payments flow. It found a bug the simulator couldn't: a connection that failed while being opened was kept, dead, for ever ([`PeerLinkTest`](server/src/test/java/io/pennyproof/server/PeerLinkTest.java)).

| Measured on an Apple M4 laptop, all five servers on it | |
| --- | --- |
| Random simulated runs | 100,000, with 1,556,792 crashes and 901,475 network splits |
| Runs that broke a promise | 0 |
| 512 customers paying at once | 9,335 payments a second, median 52 ms, 99th percentile 118 ms |
| Leader killed 30 times | paying again in 529 ms, worst 922 ms |
| All five killed | paying again in 1.4 s |
| All 229,442 confirmed payments sent again | 0 lost or charged twice |

`./measure.sh` measures all of this again.

## Run it

You need Java 21 and Node 22.

```sh
# The website, at http://localhost:7070
(cd web && npm ci && npm run build)
./gradlew -q :live:installDist && live/build/install/live/bin/live

# Five real servers, customers who keep paying, and Grafana at http://localhost:3000
docker compose up --build
docker compose stop server-3

# All tests
./tests.sh
```

## How it fits together

```mermaid
flowchart LR
  subgraph core
    R[Raft] --> L[Durable log]
    R --> B[Ledger]
  end
  S[Five servers<br>gRPC, files, Prometheus] --> core
  C[Chaos simulator<br>fake clock, network, disks] --> core
  V[Live service<br>one cluster per visitor] --> C
  W[Website<br>React, three.js] -->|WebSocket| V
```

| Folder | What's in it |
| --- | --- |
| [`core`](core/src/main/java/io/pennyproof/core) | Raft, the log and the ledger. No dependencies |
| [`sim`](sim/src/main/java/io/pennyproof/sim) | The simulated cluster, the chaos runs, the checks and the planted mistakes |
| [`server`](server/src/main/java/io/pennyproof/server) | The real servers, a client that retries safely, and the benchmark |
| [`live`](live/src/main/java/io/pennyproof/live) | Clusters for the website |
| [`web`](web/src) | The website |

## What it doesn't promise

- The website's clusters are simulated and slowed down. Five real servers for each visitor would be too heavy.
- It survives losing two servers' disks, not three.
- Servers may crash, freeze or be cut off, but are trusted not to lie.
- Damage to the very last saved write looks the same as a write that never finished, so it can't be told apart.
- A request without an answer may or may not have gone through. Send it again with the same key to find out.
- `kill -9` doesn't cut the power, so the benchmark can't prove data survives that. The simulator covers it.
