import NumberFlow from '@number-flow/react'
import { CirclePlay, Copy, MailX, Pause, Play, Power, PowerOff, RotateCcw, Scissors, Zap } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import { euros, type Ask, type Payment, useLive, type View } from './live'
import { Nav } from './Nav'
import { Pennies } from './Pennies'
import { Story } from './Story'
import { Table } from './Table'
import { killLeader, splitLeader, startAll, steps } from './tour'
import { AnimatedList } from './ui/AnimatedList'
import { Bar, BarButton } from './ui/Bar'
import { useGlass } from './ui/glass'
import { SlidingTabs } from './ui/SlidingTabs'
import { TextMorph } from './ui/TextMorph'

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
    // Only a new step restarts the clock. The page redraws faster than it ticks.
  }, [step])
  return { step, start: () => enter(0), stop: () => setStep(-1) }
}

const cash = { style: 'currency', currency: 'EUR' } as const
const icon = { size: 18, strokeWidth: 1.75, 'aria-hidden': true } as const

/** What the books should add up to, over what they do. Same size, same columns, so a wrong digit would stand out. */
function Money({ view }: { view: View }) {
  const { expected, actual, broken, payments } = view.money
  const down = actual < 0
  return (
    <div className={broken ? 'money glass wrong' : 'money glass'} ref={useGlass()}>
      <dl>
        <div><dt>The books should hold</dt><dd>{euros(expected)}</dd></div>
        <div>
          <dt>They hold</dt>
          <dd className={down ? 'unknown' : ''}>
            {!down ? <NumberFlow value={actual / 100} locales="en-IE" format={cash} />
              : view.servers.some((s) => s.up) ? 'Reading the logs' : 'All servers down'}
          </dd>
        </div>
      </dl>
      <p>
        {broken ? `Broken: ${broken}` : down ? 'The money is safe on five disks.'
          : actual === expected ? <>Right to the cent after <NumberFlow value={payments} locales="en-IE" /> {payments === 1 ? 'payment' : 'payments'}</> : 'The numbers differ'}
      </p>
    </div>
  )
}

function Payments({ payments }: { payments: Payment[] }) {
  return (
    <AnimatedList className="payments">
      {payments.slice(0, 9).map((p) => (
        <div key={p.id} className={`payment ${p.state}`}>
          <span>{p.from} pays {p.to}</span>
          <span className="sum">{euros(p.cents)}</span>
          <span className="state">
            {p.state === 'waiting' ? 'Waiting for three' : p.state === 'confirmed' ? 'Confirmed' : 'Not enough money'}
            {p.copies > 1 && `, sent ${p.copies} times`}
          </span>
        </div>
      ))}
    </AnimatedList>
  )
}

function Caption({ text, act, onAct }: { text: string; act: string; onAct: () => void }) {
  return (
    <div className="caption glass" ref={useGlass()}>
      <p aria-live="polite" key={text}>{text}</p>
      <button type="button" className="glass-button" onClick={onAct}>{act}</button>
    </div>
  )
}

const tabs = { events: 'What happened', payments: 'Payments' }

export function App() {
  const { view, link, feed, ask } = useLive()
  const tour = useTour(view, ask)
  const [paying, setPaying] = useState(true)
  const [tab, setTab] = useState<keyof typeof tabs>('payments')
  const split = view?.servers.some((s) => s.group !== view.servers[0].group) ?? false
  const down = view?.servers.filter((s) => !s.up).length ?? 0

  // Anything a visitor does by hand ends the tour, so the two never fight over the servers.
  const by = (act: () => void) => () => {
    tour.stop()
    setTab('events')
    act()
  }
  const press = (i: number) => by(() => ask({ do: view!.servers[i].up ? 'kill' : 'start', server: i }))()

  return (
    <>
      <a className="name" href="#top">PennyProof</a>
      <Nav repo={repo} />
      <main id="top">
        <section className="play" aria-label="Your cluster">
          <Pennies at={[[3, 1]]} />
          <div className="pitch">
            <h1>The payment system you’re invited to break</h1>
            <p>Five servers share one set of books. Crash them, cut them off, or press any coin. The money has to stay right to the cent.</p>
            {view && <Money view={view} />}
          </div>

          {view ? <Table feed={feed} servers={view.servers} onPress={press} />
            : <div className="table empty"><p>{link === 'full' ? 'Every cluster is taken right now. Trying again shortly.'
              : 'Starting five servers for you'}</p></div>}

          <aside className="glass" ref={useGlass()}>
            <SlidingTabs label="Show" tabs={tabs} value={tab} onChange={setTab} panel="feed" />
            <div id="feed" role="tabpanel" aria-label={tabs[tab]}>
              {tab === 'events' ? (
                <AnimatedList live className="notes">
                  {(view?.notes ?? []).slice(0, 9).map((n) => <p key={n.id} className={n.tone}>{n.text}</p>)}
                </AnimatedList>
              ) : <Payments payments={view?.payments ?? []} />}
            </div>
            <button type="button" className="glass-button" disabled={!view} onClick={() => { ask({ do: 'autopay', on: !paying }); setPaying(!paying) }}>
              {paying ? <Pause {...icon} /> : <Play {...icon} />}
              <TextMorph>{paying ? 'Hold payments' : 'Resume payments'}</TextMorph>
            </button>
          </aside>

          <div className="tools">
            {tour.step >= 0 ? (
              <Caption text={steps[tour.step].text} act="Stop the tour" onAct={tour.stop} />
            ) : link === 'ended' ? (
              <Caption text="Your time with this cluster is up." act="Get a new one" onAct={() => location.reload()} />
            ) : (
              <Bar label="Break it" first="tour">
                <BarButton name="tour" className="main" disabled={!view} onClick={() => { setTab('events'); tour.start() }}><CirclePlay {...icon} />Take the 60-second tour</BarButton>
                <BarButton name="kill" disabled={!view} onClick={by(() => killLeader(view!, ask))}><PowerOff {...icon} />Kill the leader</BarButton>
                <BarButton name="cut" disabled={!view} aria-pressed={split}
                  onClick={by(() => (split ? ask({ do: 'heal' }) : splitLeader(view!, ask)))}>
                  <Scissors {...icon} /><TextMorph>{split ? 'Join the network' : 'Cut the network'}</TextMorph>
                </BarButton>
                <BarButton name="lose" disabled={!view} aria-pressed={view?.losing ?? false}
                  onClick={by(() => ask({ do: 'lose', on: !view!.losing }))}>
                  <MailX {...icon} /><TextMorph>{view?.losing ? 'Stop losing messages' : 'Lose messages'}</TextMorph>
                </BarButton>
                <BarButton name="repeat" disabled={!view} onClick={by(() => { ask({ do: 'repeat' }); setTab('payments') })}><Copy {...icon} />Pay 100 times</BarButton>
                <BarButton name="crash" disabled={!view} onClick={by(() => ask({ do: 'crash' }))}><Zap {...icon} />Crash everything</BarButton>
                <BarButton name="restart" disabled={!down} onClick={by(() => startAll(view!, ask))}><Power {...icon} />Restart</BarButton>
                <BarButton name="reset" disabled={!view} onClick={by(() => { ask({ do: 'reset' }); setPaying(true) })}><RotateCcw {...icon} />Start over</BarButton>
              </Bar>
            )}
          </div>
        </section>
        <Story repo={repo} />
      </main>
    </>
  )
}
