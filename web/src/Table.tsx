import { useEffect, useRef, useState } from 'react'
import { euros, type Feed, type Role, type Server } from './live'
import type { Anchor, Stage } from './stage'

const saying: Record<Role, string> = {
  LEADER: 'Leader', FOLLOWER: 'Copying', TRIAL: 'No leader heard', CANDIDATE: 'Asking for votes', DOWN: 'Down',
}

/** Where the panels sit beside the coins. Same as in the stylesheet. */
const wide = '(min-width: 1000px)'

function state(server: Server) {
  if (server.role === 'FOLLOWER' && server.leader < 0) return 'Waiting for a leader'
  if (server.up && server.reach < 3) return server.role === 'LEADER' ? 'Thinks it leads' : 'Cut off, waiting'
  return saying[server.role]
}

/** The five coins, each with a label you can press. */
export function Table({ feed, servers, onPress }: { feed: Feed; servers: Server[]; onPress: (i: number) => void }) {
  const box = useRef<HTMLDivElement>(null)
  const labels = useRef<(HTMLButtonElement | null)[]>([])
  const [flat, setFlat] = useState(false)

  useEffect(() => {
    let stage: Stage | null = null
    let gone = false
    const place = (at: Anchor[]) => at.forEach((p, i) => {
      const label = labels.current[i]
      if (label) label.style.transform = `translate(${p.x.toFixed(1)}px, ${p.y.toFixed(1)}px) translateX(-50%)`
    })
    // The faces are drawn with the page's own typeface, so it has to be there first.
    Promise.all([import('./stage'), document.fonts.load("800 100px 'Archivo Variable'")]).then(([{ Stage }]) => {
      if (!gone) {
        stage = new Stage(box.current!, feed, place, (w) => (matchMedia(wide).matches ? w - 2 * Math.min(392, w * 0.27) - 24 : w))
      }
    }).catch(() => setFlat(true))
    return () => {
      gone = true
      stage?.close()
    }
  }, [feed])

  return (
    <div className={flat ? 'table flat' : 'table'} ref={box}>
      {servers.map((s, i) => (
        <button key={i} ref={(e) => { labels.current[i] = e }} className={`server ${s.role.toLowerCase()}`}
          onClick={() => onPress(i)} aria-label={`Server ${i + 1}, ${state(s)}. ${s.up ? 'Kill it' : 'Start it again'}`}>
          {flat && <span className="disc">{i + 1}</span>}
          <strong>{state(s)}</strong>
          <span className="holds">{!s.up ? 'Press to restart' : s.cents > 0 ? euros(s.cents) : 'Catching up'}</span>
        </button>
      ))}
    </div>
  )
}
