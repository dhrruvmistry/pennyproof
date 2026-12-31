# PennyProof design

A payment ledger that runs on five servers and does not lose or duplicate a confirmed payment when servers crash or the network splits. Fake money, no AI API. Visitors attack a private simulated cluster on a website; engineers can run five real servers.

## Decisions

| Decision | Why |
|---|---|
| The core never touches the clock, network, disk or randomness directly | The same Raft, log and ledger code runs in the real servers, the chaos simulator and the website |
| One thread owns each node | No locks in the protocol, and a run can be replayed exactly |
| Everything a handler changes is made durable before any message it caused is sent | A vote or acknowledgement can never be forgotten in a crash |
| One checksummed frame per fsync | A torn last write is safe to drop. A bad frame with a good one after it means saved data was damaged, so the server refuses to start |
| Pre-vote and check-quorum | A server coming back from a split does not disrupt a healthy leader, and a cut-off leader stops accepting payments |
| Reads confirm leadership with a majority first | A cut-off leader cannot show an old balance |
| Every payment carries a key, stored with its result | Retrying is always safe |
| Website clusters are simulated in memory | Five real servers per visitor would be too heavy. The site says so |
| The website and its Java server are hosted together on Vercel's free plan | No cost and no card. A connection there ends after five minutes, so a visit closes itself politely just before that |

Considered and dropped: compiling the core to run in the visitor's browser (free hosting, but no Java back end or WebSocket), and real containers per visitor (slow to start, expensive).

## Modules

- `core`: Raft, durable log, ledger. No dependencies.
- `sim`: simulated clock, network and disks, the chaos runner and its checks.
- `server`: five real servers over gRPC with files and Prometheus metrics, plus a load and recovery benchmark.
- `live`: one private cluster per visitor over WebSocket.
- `web`: React site.

## What is always checked

1. At most one leader per term.
2. Every server applies the same entry at the same position.
3. A confirmed payment is in the final books exactly once.
4. Debits equal credits, no customer balance is below zero, and customer money equals money issued.
5. A confirmed read reflects every payment confirmed before it was asked for.
6. Once faults stop, the servers agree and accept payments again.

## Limits, stated openly

- Safe while a majority of the servers keep their saved data. Losing three disks loses data.
- Servers may crash, stall or be cut off, but are assumed not to lie.
- Damage to the very last saved frame looks the same as a torn write, so it cannot be told apart.
- A request that times out has an unknown result. Sending it again with the same key is the way to find out.

## Order

1. Core with tests. 2. Simulator, with planted bugs it must catch. 3. Real servers and benchmark. 4. Live service. 5. Website. 6. Docker, Grafana, GitHub Actions, results page, README.
