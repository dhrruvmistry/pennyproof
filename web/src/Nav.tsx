import { ChartNoAxesColumn, CodeXml, Coins, ShieldCheck } from 'lucide-react'
import { useCallback, useEffect, useRef, useState } from 'react'
import { useGlass } from './ui/glass'
import { useDrop } from './ui/liquid'

const places = [
  { id: 'top', text: 'Play', Icon: Coins },
  { id: 'how', text: 'How it works', Icon: ShieldCheck },
  { id: 'results', text: 'Results', Icon: ChartNoAxesColumn },
]
const icon = { size: 20, strokeWidth: 1.75, 'aria-hidden': true } as const

/** A small floating tab bar that follows you down the page. */
export function Nav({ repo }: { repo: string }) {
  const [here, setHere] = useState('top')
  const { track, drop } = useDrop<HTMLElement>(here, true)
  const glass = useGlass<HTMLElement>()
  const both = useCallback((element: HTMLElement | null) => {
    track.current = element
    return glass(element)
  }, [glass, track])
  // After a press the page scrolls past other sections. The drop goes straight to where you are headed.
  const headed = useRef(0)

  useEffect(() => {
    const look = () => {
      if (performance.now() < headed.current) return
      const passed = places.filter(({ id }) => document.getElementById(id)!.getBoundingClientRect().top < innerHeight * 0.4)
      setHere(passed.at(-1)?.id ?? 'top')
    }
    const arrived = () => {
      headed.current = 0
      look()
    }
    addEventListener('scroll', look, { passive: true })
    addEventListener('scrollend', arrived)
    look()
    return () => {
      removeEventListener('scroll', look)
      removeEventListener('scrollend', arrived)
    }
  }, [])

  return (
    <nav className="glass" aria-label="Page" ref={both}>
      {places.map(({ id, text, Icon }) => (
        <a key={id} href={`#${id}`} data-drop={id} draggable={false} aria-current={here === id ? 'true' : undefined}
          onClick={() => { headed.current = performance.now() + 1500; setHere(id) }}><Icon {...icon} />{text}</a>
      ))}
      <a href={repo} draggable={false}><CodeXml {...icon} />Code</a>
      <span className="drop" ref={drop} aria-hidden="true" />
    </nav>
  )
}
