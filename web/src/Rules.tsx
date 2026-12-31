import { motion, useReducedMotion } from 'motion/react'
import { type ReactNode, useState } from 'react'
import { Pennies } from './Pennies'
import { ease } from './ui/ease'
import { useGlass } from './ui/glass'
import { useDrop } from './ui/liquid'

const rules = [
  ['Three of five must save it', 'The leader sends every payment to the others. It counts as confirmed once three servers have it on disk, so any two can die without taking a payment with them.'],
  ['One leader at a time', 'Servers that stop hearing the leader hold a vote. Winning takes three votes, and each server has one per round, so two leaders can’t be elected in the same round. This is the Raft algorithm, written here from scratch.'],
  ['Save first, then speak', 'A server writes to its own log and waits for the disk before it votes or says “saved”. After a crash it reads the log back. A half-finished last write is dropped, and damaged older data makes it refuse to start.'],
  ['Every payment has a key', 'The key is stored with the result. Send the same payment again and you get the first answer back, with no second charge.'],
  ['Money only moves', 'Each payment takes from one account and gives to another, in whole cents. No customer’s balance can go below zero, and all accounts together always add up to what was handed out.'],
  ['No majority, no answer', 'A leader that can’t reach two others stops confirming payments, and it won’t show a balance that might be out of date.'],
] as const

/** The same five places as on the board above, going round from the top. */
const places = [0, 1, 2, 3, 4].map((i) => {
  const a = (i / 5) * Math.PI * 2 - Math.PI / 2
  return { x: 300 + Math.cos(a) * 168, y: 238 + Math.sin(a) * 158 }
})

function Coin({ i, full = true, dx = 0, dy = 0 }: { i: number; full?: boolean; dx?: number; dy?: number }) {
  return (
    <motion.g initial={false} animate={{ x: places[i].x + dx, y: places[i].y + dy }}>
      <circle r="50" className="slot" />
      <motion.g initial={false} animate={{ opacity: full ? 1 : 0.16 }}>
        <circle r="44" className="coin" />
        <circle r="37" className="edge" />
        <text className="face" y="15">{i + 1}</text>
      </motion.g>
    </motion.g>
  )
}

/** Numbers 1 and 2 on one side, 3, 4 and 5 on the other. */
const side = (i: number) => (i < 2 ? 1 : -1)

/** From Server 1 to its two neighbours, which leaves the middle free for words. */
const links = [1, 4].map((to) => <path key={to} className="link" d={`M${places[0].x} ${places[0].y}L${places[to].x} ${places[to].y}`} />)

const drawings: ReactNode[] = [
  <>
    {links}
    {places.map((_, i) => <Coin key={i} i={i} full={i < 2 || i === 4} />)}
    <text x="300" y="258" className="big">3 of 5</text>
    <text x="300" y="286">saved, so it counts</text>
  </>,
  <>
    {links}
    <circle className="halo" cx={places[0].x} cy={places[0].y} r="60" />
    {places.map((_, i) => <Coin key={i} i={i} full />)}
    <text x="300" y="258" className="big">3 votes</text>
    <text x="300" y="286">Server 1 leads</text>
  </>,
  <>
    {[['Payment 41', 'saved', ''], ['Payment 42', 'saved', ''], ['Payment 43', 'half written, dropped', 'torn']].map(([name, state, kind], i) => (
      <g key={name} className={kind} transform={`translate(84 ${86 + i * 100})`}>
        <path className="entry" d={kind ? 'M0 0H190l-16 21 20 20-14 21 10 14H0z' : 'M0 0H432V76H0z'} />
        <text x="24" y="46" className="left strong">{name}</text>
        <text x={kind ? 216 : 408} y="46" className={kind ? 'left' : 'right'}>{state}</text>
      </g>
    ))}
  </>,
  <>
    <text x="150" y="222" className="huge">100</text>
    <text x="150" y="262">copies of one payment</text>
    <path className="link" d="M262 206H350" />
    <circle cx="450" cy="206" r="88" className="slot" />
    <circle cx="450" cy="206" r="80" className="coin" />
    <circle cx="450" cy="206" r="69" className="edge" />
    <text x="450" y="233" className="face large">1</text>
    <text x="450" y="330">charge</text>
  </>,
  <>
    {[['Ana', '−€12.50'], ['Ben', '+€12.50']].map(([who, sum], i) => (
      <g key={who} transform={`translate(84 ${150 + i * 76})`}>
        <text className="left large">{who}</text>
        <text x="432" className="right large">{sum}</text>
      </g>
    ))}
    <path className="rule" d="M84 262H516" />
    <text x="84" y="320" className="left large">Together</text>
    <text x="516" y="320" className="right large lit">€0.00</text>
  </>,
  <>
    <path className="crack" d="M64 0L142 55L175 86L243 119L277 157L346 193L371 233L439 273L467 316L536 355L600 418L600 418L532 361L457 328L425 291L353 255L326 219L259 179L229 137L165 98L138 61L64 0z" />
    {places.map((_, i) => <Coin key={i} i={i} full={i > 1} dx={side(i) * 30} dy={side(i) * -16} />)}
    <text x="510" y="56">no answers</text>
    <text x="258" y="300">still paying</text>
  </>,
]

/** Pick a rule and the board beside it shows what it means. */
export function Rules() {
  const [at, setAt] = useState(0)
  const reduce = useReducedMotion()
  const { track, drop } = useDrop<HTMLDivElement>(String(at))
  return (
    <section id="how">
      <Pennies at={[[0, 1], [3, -1]]} />
      <div className="how">
      <h2>Why the money stays right</h2>
      <div className="rules glass" ref={track}>
      <ol>
        {rules.map(([title, text], i) => (
          <li key={title} className={at === i ? 'open' : ''}>
            <h3><button type="button" aria-expanded={at === i} aria-controls={`rule-${i}`} data-drop={i} onClick={() => setAt(i)}>{title}</button></h3>
            <div id={`rule-${i}`} className="fold" inert={at !== i}><p>{text}</p></div>
          </li>
        ))}
      </ol>
      <span className="drop" ref={drop} aria-hidden="true" />
      </div>
      <figure className="glass" ref={useGlass()}>
        <motion.svg key={at} className="diagram" viewBox="0 0 600 460" role="img" aria-label={`Diagram: ${rules[at][0]}`}
          initial={{ opacity: reduce ? 1 : 0 }} animate={{ opacity: 1 }} transition={{ duration: 0.35, ease }}>
          {drawings[at]}
        </motion.svg>
      </figure>
      </div>
    </section>
  )
}
