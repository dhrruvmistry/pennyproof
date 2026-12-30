import { useEffect, useRef, useState } from 'react'
import { euros, type Ask, type Payment, useLive, type View } from './live'
import { Story } from './Story'
import { Table } from './Table'
import { killLeader, splitLeader, startAll, steps } from './tour'

const repo = 'https://github.com/dhrruvmistry/pennyproof'

/** Runs the tour one step at a time. Returns the current step, or -1. */
function useTour(view: View | null, ask: (what: Ask) => void) {
  const [step, setStep] = useState(-1)
  const since = useRef(0)
  const now = useRef(view)
  now.current = view

  const enter = (next: number) => {
    since.current = performance.now()
    setStep(next < steps.length ? next : -1)
    if (now.current && next >= 0) steps[next]?.act?.(now.current, ask)
  }
  useEffect(() => {
    if (step < 0) return
    const timer = setInterval(() => {
      const { least, most, done } = steps[step]
      const spent = (performance.now() - since.current) / 1000
      if (spent >= most || (spent >= least && now.current && done?.(now.current))) enter(step + 1)
    }, 200)
    return () => clearInterval(timer)
  })
  return { step, start: () => enter(0), stop: () => setStep(-1) }
}

function Money({ view }: { view: View }) {
  const { expected, actual, broken, payments } = view.money
  const down = actual < 0
  const right = !broken && !down && actual === expected
  return (
    <div className={`money ${broken ? 'wrong' : ''}`}>
      <dl>
        <div><dt>Should be</dt><dd>{euros(expected)}</dd></div>
        <div><dt>Is</dt><dd>{!down ? euros(actual) : view.servers.some((s) => s.up) ? 'Reading the logs' : 'All servers down'}</dd></div>
      </dl>
      <p role="status">
        {broken ? `Broken: ${broken}` : down ? 'The money is safe on five disks.'
          : right ? `Right to the cent after ${payments.toLocaleString('en-IE')} payments.` : 'The numbers differ.'}
      </p>
    </div>
  )
}

function Payments({ payments }: { payments: Payment[] }) {
  return (
    <ul className="payments">
      {payments.slice(0, 6).map((p) => (
        <li key={p.id} className={p.state}>
          <span>{p.from} pays {p.to}{p.copies > 1 && ` (${p.copies} copies)`}</span>
          <span className="sum">{euros(p.cents)}</span>
          <span className="state">{p.state === 'waiting' ? 'Waiting' : p.state === 'confirmed' ? 'Confirmed' : 'Not enough money'}</span>
        </li>
      ))}
    </ul>
  )
}

export function App() {
  const { view, link, feed, ask } = useLive()
  const tour = useTour(view, ask)
  const [paying, setPaying] = useState(true)
  const split = view?.servers.some((s) => s.group !== view.servers[0].group) ?? false
  const down = view?.servers.filter((s) => !s.up).length ?? 0

  // Anything a visitor does by hand ends the tour, so the two never fight over the servers.
  const by = (act: () => void) => () => {
    tour.stop()
    act()
  }
  const press = (i: number) => by(() => ask({ do: view!.servers[i].up ? 'kill' : 'start', server: i }))()

  return (
    <>
      <header>
        <a className="name" href="#top">PennyProof</a>
        <nav>
          <a href="#how">How it works</a>
          <a href="#results">Results</a>
          <a href={repo}>Code</a>
        </nav>
      </header>
      <main id="top">
        <section className="play" aria-label="Your cluster">
          <div className="pitch">
            <h1>The payment system you’re invited to break</h1>
            <p>Five servers share one set of books. Crash them, cut them off, send a payment a hundred times. The money has to stay right to the cent.</p>
            {view && <Money view={view} />}
          </div>

          {view ? <Table feed={feed} servers={view.servers} onPress={press} />
            : <div className="table empty"><p>{link === 'full' ? 'Every cluster is taken right now. Trying again shortly.'
              : 'Starting five servers for you'}</p></div>}

          <aside>
            <h2>What just happened</h2>
            <ol className="notes" aria-live="polite">
              {view?.notes.slice(0, 7).map((n) => <li key={n.id} className={n.tone}>{n.text}</li>)}
            </ol>
            <div className="title">
              <h2>Payments</h2>
              <button className="quiet" disabled={!view} onClick={() => { ask({ do: 'autopay', on: !paying }); setPaying(!paying) }}>
                {paying ? 'Hold' : 'Resume'}
              </button>
            </div>
            {view && <Payments payments={view.payments} />}
          </aside>

          <div className="tools">
            {tour.step >= 0 ? (
              <div className="caption">
                <p aria-live="polite" key={tour.step}>{steps[tour.step].text}</p>
                <button onClick={tour.stop}>Stop the tour</button>
              </div>
            ) : link === 'ended' ? (
              <div className="caption">
                <p>Your half hour with this cluster is up.</p>
                <button onClick={() => location.reload()}>Get a new one</button>
              </div>
            ) : (
              <>
                <button className="main" disabled={!view} onClick={tour.start}>Take the 60-second tour</button>
                <button disabled={!view} onClick={by(() => killLeader(view!, ask))}>Kill the leader</button>
                <button disabled={!view} aria-pressed={split}
                  onClick={by(() => (split ? ask({ do: 'heal' }) : splitLeader(view!, ask)))}>
                  {split ? 'Rejoin the network' : 'Cut the network'}
                </button>
                <button disabled={!view} aria-pressed={view?.losing ?? false}
                  onClick={by(() => ask({ do: 'lose', on: !view!.losing }))}>
                  {view?.losing ? 'Stop losing messages' : 'Lose messages'}
                </button>
                <button disabled={!view} onClick={by(() => ask({ do: 'repeat' }))}>Pay 100 times</button>
                <button disabled={!view} onClick={by(() => ask({ do: 'crash' }))}>Crash everything</button>
                {down > 0 && <button onClick={by(() => startAll(view!, ask))}>Restart {down === 1 ? 'it' : 'them'}</button>}
                <button className="quiet" disabled={!view} onClick={by(() => { ask({ do: 'reset' }); setPaying(true) })}>Start over</button>
              </>
            )}
          </div>
        </section>
        <Story repo={repo} />
      </main>
    </>
  )
}
