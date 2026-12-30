import type { Ask, Server, View } from './live'

export interface Step {
  text: string
  /** What the tour does as this step begins. */
  act?: (view: View, ask: (what: Ask) => void) => void
  /** Seconds it stays at least, and at most. It moves on in between once `done`. */
  least: number
  most: number
  done?: (view: View) => boolean
}

const leader = (servers: Server[]) => servers.findIndex((s) => s.role === 'LEADER' && s.reach >= 3)
const settled = (v: View) => leader(v.servers) >= 0 && v.payments[0]?.state !== 'waiting'

export const killLeader = (view: View, ask: (what: Ask) => void) => {
  const best = view.servers.reduce((a, s, i) => (s.role === 'LEADER' && s.term > (view.servers[a]?.term ?? -1) ? i : a), -1)
  if (best >= 0) ask({ do: 'kill', server: best })
}

/** Puts the leader and one neighbour on the losing side, where it's most interesting. */
export const splitLeader = (view: View, ask: (what: Ask) => void) => {
  const at = Math.max(0, view.servers.findIndex((s) => s.role === 'LEADER'))
  ask({ do: 'split', side: [at, (at + 1) % 5] })
}

export const startAll = (view: View, ask: (what: Ask) => void) =>
  view.servers.forEach((s, i) => { if (!s.up) ask({ do: 'start', server: i }) })

export const steps: Step[] = [
  { text: 'Five servers keep the same books. The raised one leads, and a payment counts once three have saved it.',
    act: (_, ask) => { ask({ do: 'reset' }); ask({ do: 'autopay', on: true }) }, least: 6.5, most: 6.5 },
  { text: 'Now the leader dies. The others notice the silence and vote for a new one.', act: killLeader, least: 6, most: 11,
    done: settled },
  { text: 'It comes back, reads its own log and catches up on what it missed.', act: startAll, least: 4.5, most: 4.5 },
  { text: 'Next, a cut in the network. The side with two servers stops taking payments, and the side with three carries on.',
    act: splitLeader, least: 8, most: 11, done: settled },
  { text: 'Joined up again, all five agree.', act: (_, ask) => ask({ do: 'heal' }), least: 4, most: 4 },
  { text: 'The same payment, sent a hundred times. It is charged once.', act: (_, ask) => ask({ do: 'repeat' }), least: 6,
    most: 6 },
  { text: 'Last one: every server crashes at the same moment.', act: (_, ask) => ask({ do: 'crash' }), least: 8, most: 12,
    done: (v) => v.servers.every((s) => s.up) && settled(v) },
  { text: 'Every cent is still there. Your turn to break it.', least: 5, most: 5 },
]
