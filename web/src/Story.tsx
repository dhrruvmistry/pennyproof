import { type FormEvent, useState } from 'react'
import { api } from './live'
import chaos from './results/chaos.json'
import forgetVote from './results/FORGET_VOTE.json'
import noDuplicateCheck from './results/NO_DUPLICATE_CHECK.json'
import oldTermCommit from './results/OLD_TERM_COMMIT.json'
import servers from './results/servers.json'
import skipFsync from './results/SKIP_FSYNC.json'
import staleRead from './results/STALE_READ.json'
import twoOfFive from './results/TWO_OF_FIVE.json'

const n = (value: number) => value.toLocaleString('en-IE')

const rules = [
  ['Three of five must save it', 'The leader sends every payment to the others. It counts as confirmed once three servers have it on disk, so any two can die without taking a payment with them.'],
  ['One leader at a time', 'Servers that stop hearing the leader hold a vote. Winning takes three votes, and each server has one per round, so two leaders can’t be elected in the same round. This is the Raft algorithm, written here from scratch.'],
  ['Save first, then speak', 'A server writes to its own log and waits for the disk before it votes or says “saved”. After a crash it reads the log back. A half-finished last write is dropped, and damaged older data makes it refuse to start.'],
  ['Every payment has a key', 'The key is stored with the result. Send the same payment again and you get the first answer back, with no second charge.'],
  ['Money only moves', 'Each payment takes from one account and gives to another, in whole cents. No customer’s balance can go below zero, and all accounts together always add up to what was handed out.'],
  ['No majority, no answer', 'A leader that can’t reach two others stops confirming payments, and it won’t show a balance that might be out of date.'],
]

const bugs = [
  { id: 'SKIP_FSYNC', name: 'Says “saved” before the disk has it', found: skipFsync },
  { id: 'NO_DUPLICATE_CHECK', name: 'Charges again when a payment is resent', found: noDuplicateCheck },
  { id: 'TWO_OF_FIVE', name: 'Confirms with two servers instead of three', found: twoOfFive },
  { id: 'STALE_READ', name: 'Shows balances without checking it still leads', found: staleRead },
  { id: 'FORGET_VOTE', name: 'Forgets its vote after a restart', found: forgetVote },
  { id: 'OLD_TERM_COMMIT', name: 'Confirms an old leader’s payments too early', found: oldTermCommit },
]

interface Replay {
  report: { seed: number; violation: string | null; violatedAt: number; confirmed: number; fingerprint: number }
  story: string[]
}

function Lab() {
  const [replay, setReplay] = useState<Replay | 'busy' | 'failed' | null>(null)
  const [bug, setBug] = useState<string | null>(null)
  const [seed, setSeed] = useState('2026')

  const run = async (which: string | null, from: string) => {
    setBug(which)
    setSeed(from)
    setReplay('busy')
    try {
      const answer = await fetch(api(`/api/replay?seed=${encodeURIComponent(from)}&bug=${which ?? ''}`))
      setReplay(answer.ok ? await answer.json() : 'failed')
    } catch {
      setReplay('failed')
    }
  }
  const submit = (e: FormEvent) => {
    e.preventDefault()
    run(null, seed)
  }
  const result = replay && typeof replay === 'object' ? replay : null

  return (
    <div className="lab">
      <div>
        <h3>Would it notice a real bug?</h3>
        <p className="sub">A clean result only means something if the checks can fail. So we put in six classic mistakes, one at a time. Each was caught, and each can be replayed from its seed.</p>
        <table>
          <thead><tr><th>Mistake put in on purpose</th><th>Runs that caught it</th><th>Replay</th></tr></thead>
          <tbody>
            {bugs.map((b) => (
              <tr key={b.id}>
                <td>{b.name}</td>
                <td className="number">{n(b.found.broken)} of {n(b.found.runs)}</td>
                <td><button onClick={() => run(b.id, String(b.found.firstBrokenSeed))} aria-label={`Replay: ${b.name}`}>Seed {b.found.firstBrokenSeed}</button></td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <div className="log" aria-live="polite">
        <strong>{result ? `Run ${result.report.seed}${bug ? ', with the mistake in' : ', the real code'}` : 'Replay a run'}</strong>
        {result ? (
          <ol>
            {result.story.slice(-11).map((line, i, all) => {
              const at = line.indexOf(' ms  ')
              const last = i === all.length - 1
              const text = line.slice(at + 5).replace('BROKEN: ', 'Caught: ')
              return (
                <li key={i} className={last ? (result.report.violation ? 'end' : 'end good') : ''}>
                  <time>{(Number(line.slice(0, at)) / 1000).toFixed(2)} s</time>
                  <span>{text[0].toUpperCase() + text.slice(1)}</span>
                </li>
              )
            })}
          </ol>
        ) : (
          <p className="sub">
            {replay === 'busy' ? 'Running it again from the seed.' : replay === 'failed' ? 'That didn’t work. Use a whole number, or try again in a moment.'
              : 'Pick a mistake to see the moment it is caught, or type any number to run the real code through its own set of disasters.'}
          </p>
        )}
        <form onSubmit={submit}>
          <label>Seed for the real code
            <input inputMode="numeric" pattern="[0-9]{1,15}" required value={seed} onChange={(e) => setSeed(e.target.value)} />
          </label>
          <button disabled={replay === 'busy'}>Run it</button>
        </form>
      </div>
    </div>
  )
}

export function Story({ repo }: { repo: string }) {
  const fast = servers.speed.at(-1)!
  return (
    <>
      <section className="how" id="how">
        <h2>Why the money stays right</h2>
        <ul>{rules.map(([title, text]) => <li key={title}><h3>{title}</h3><p>{text}</p></li>)}</ul>
      </section>

      <section className="results" id="results">
        <div>
          <div>
            <h2>{chaos.broken === 0 ? 'We couldn’t make it lose a cent' : 'Some runs broke a promise'}</h2>
            <p className="lead">
              A simulator ran the same code through {n(chaos.runs)} random runs: {n(chaos.crashes)} crashes, {n(chaos.powerCuts)} power cuts
              in the middle of a step, {n(chaos.splits)} network splits, {n(chaos.damagedDisks)} damaged disks and {n(chaos.lostMessages)} lost
              messages. Customers made {n(chaos.confirmed)} confirmed requests, and every run’s books were
              checked against them. {chaos.broken === 0 ? 'Not one run broke a promise.' : `${n(chaos.broken)} runs broke a promise.`}
            </p>
          </div>
          <Lab />
          <div>
            <h3>Five real servers, killed for real</h3>
            <p className="sub">Separate programs on one laptop ({servers.machine.split(',')[1].trim()}), each saving to disk. They were stopped with kill -9 while payments were flowing.</p>
            <table className="speed">
              <thead><tr><th>What we did</th><th>What happened</th></tr></thead>
              <tbody>
                <tr><td>{n(fast.customers)} customers paying at once</td><td className="number">{n(fast.paymentsPerSecond)} payments a second</td></tr>
                <tr><td>Time for one of those payments, typical and slowest 1%</td><td className="number">{Math.round(fast.medianMs)} ms, {Math.round(fast.p99Ms)} ms</td></tr>
                <tr><td>Killed the leader {servers.leaderKilled.kills} times</td><td className="number">Paying again in {servers.leaderKilled.medianMs} ms, worst {servers.leaderKilled.worstMs} ms</td></tr>
                <tr><td>Killed all five</td><td className="number">Paying again in {(servers.recoveryAfterKillingAllFiveMs / 1000).toFixed(1)} s</td></tr>
                <tr><td>Left only two alive</td><td className="number">{servers.refusedWithTwoLeft ? 'Confirmed nothing, as it should' : 'Confirmed payments it should not have'}</td></tr>
                <tr><td>Sent all {n(servers.books.confirmedPayments)} confirmed payments again</td><td className="number">{n(servers.books.lostOrDoubled)} lost, {servers.books.moneyIsRight && servers.books.allFiveAgree ? 'all five books equal' : 'books differ'}</td></tr>
              </tbody>
            </table>
          </div>
          <div>
            <h3>The real bug it found</h3>
            <p className="sub">
              The kill test got stuck the first time it ran for longer. A restarted server was connected but never heard from the leader again.
              If a connection failed at the very moment it was being opened, the leader kept the dead one and never tried again. No money was
              at risk, but that server stayed useless until the leader changed. The simulator couldn’t see it, because it replaces the
              network code. Now a test reproduces it, and the fix is in.
            </p>
          </div>
        </div>
      </section>

      <section className="limits">
        <h2>What it doesn’t promise</h2>
        <ul>
          <li>The cluster at the top of this page is a simulation of your own, slowed down so you can follow it. It runs the same election, log and ledger code as the real servers.</li>
          <li>It survives losing two servers’ disks. Lose three and payments can be gone, as with any system that keeps five copies.</li>
          <li>Servers may crash, freeze or be cut off, but they are trusted not to lie.</li>
          <li>If a request gets no answer, it may or may not have gone through. Sending it again with the same key is how you find out.</li>
          <li>The money is fake. This is a study of how payment systems stay correct, not a bank.</li>
        </ul>
      </section>
      <footer>
        <span>Made by Dhruv Mistry with Java 21, gRPC, React and three.js</span>
        <a href={repo}>Read the code and run the five servers yourself</a>
      </footer>
    </>
  )
}
