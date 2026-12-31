import { type FocusEvent, type PointerEvent as Point, useLayoutEffect, useRef, useState } from 'react'
import { bender } from './glass'

const calm = matchMedia('(prefers-reduced-motion: reduce)')
const clamp = (n: number, low: number, high: number) => Math.max(low, Math.min(high, n))

/**
 * One drop of glass that marks the chosen item in a row or a column. At rest it is a faint tint. When the choice changes it
 * lifts, glides over and bends the labels it passes, then settles flat again. Mark items with data-drop, put a
 * <span className="drop"> last in the track, and give both refs. With `drag`, the drop can be pulled along by hand.
 */
export function useDrop<T extends HTMLElement>(chosen: string | null, drag = false) {
  const track = useRef<T>(null)
  const drop = useRef<HTMLSpanElement>(null)
  const want = useRef(chosen)
  const wake = useRef(() => {})

  useLayoutEffect(() => {
    want.current = chosen
    wake.current()
  }, [chosen])

  useLayoutEffect(() => {
    const row = track.current!, mark = drop.current!
    const glass = bender(0)
    const at = { x: 0, y: 0, w: 0, h: 0 }, speed = { x: 0, y: 0, w: 0, h: 0 }
    let shown = false, lift = 0, frame = 0, before = 0, shaped = '', pulled: number | null = null
    /** Measured from the track, because a table cell would otherwise measure from itself. */
    const place = (item: HTMLElement) => {
      const a = item.getBoundingClientRect(), b = row.getBoundingClientRect()
      return { x: a.left - b.left - row.clientLeft, y: a.top - b.top - row.clientTop, w: a.width, h: a.height }
    }
    const items = () => [...row.querySelectorAll<HTMLElement>('[data-drop]')]

    const draw = (now: number) => {
      const dt = Math.min(0.032, (now - before) / 1000 || 0.016)
      before = now
      const item = items().find((e) => e.dataset.drop === want.current)
      if (!item) {
        shown = false
        frame = 0
        mark.style.opacity = '0'
        return
      }
      const goal = place(item)
      if (pulled !== null) goal.x = clamp(pulled - at.w / 2, 0, row.clientWidth - at.w)
      if (!shown || calm.matches) {
        Object.assign(at, goal)
        Object.assign(speed, { x: 0, y: 0, w: 0, h: 0 })
      }
      shown = true
      const stiff = pulled !== null ? 900 : 230, damp = pulled !== null ? 58 : 25
      let moving = pulled !== null
      for (const key of ['x', 'y', 'w', 'h'] as const) {
        speed[key] += ((goal[key] - at[key]) * stiff - speed[key] * damp) * dt
        at[key] += speed[key] * dt
        if (Math.abs(goal[key] - at[key]) > 0.2 || Math.abs(speed[key]) > 4) moving = true
      }
      const fast = Math.hypot(speed.x, speed.y)
      const far = Math.hypot(goal.x - at.x, goal.y - at.y)
      const high = pulled !== null ? 1 : calm.matches ? 0 : clamp(Math.max(fast / 260, far / 40), 0, 1)
      lift += (high - lift) * (1 - Math.exp(-dt * (high > lift ? 22 : 9)))
      if (lift < 0.01 && !moving) lift = 0
      const along = Math.abs(speed.x) >= Math.abs(speed.y), stretch = Math.min(0.14, fast / 7000)
      const grow = 1 + lift * 0.05 + stretch, swell = 1 + lift * 0.14 - stretch * 0.5
      mark.style.opacity = '1'
      mark.style.width = `${at.w}px`
      mark.style.height = `${at.h}px`
      mark.style.transform = `translate(${at.x}px, ${at.y}px) scale(${along ? grow : 1 + lift * 0.02}, ${along ? swell : 1 + lift * 0.08 + stretch})`
      mark.style.setProperty('--lift', lift.toFixed(3))
      if (glass) {
        const shape = `${Math.round(goal.w)} ${Math.round(goal.h)}`
        if (lift && pulled === null && shape !== shaped) {
          glass.shape(goal.w, goal.h, goal.h / 2, goal.h * 0.36)
          shaped = shape
        }
        glass.fit(at.w, at.h)
        glass.strength(lift * at.h * 0.32)
        mark.style.backdropFilter = lift ? glass.css : 'none'
      }
      frame = moving || lift ? requestAnimationFrame(draw) : 0
    }
    wake.current = () => {
      if (!frame) {
        before = performance.now()
        frame = requestAnimationFrame(draw)
      }
    }
    // Things move when the text wraps, a font arrives or a section unfolds.
    const watcher = new ResizeObserver(() => wake.current())
    watcher.observe(row)
    items().forEach((item) => watcher.observe(item))

    let from: number | null = null
    const inside = (e: PointerEvent) => e.clientX - row.getBoundingClientRect().left - row.clientLeft
    const press = (e: PointerEvent) => { if (e.button === 0) from = e.clientX }
    const move = (e: PointerEvent) => {
      if (from === null || (pulled === null && Math.abs(e.clientX - from) < 5)) return
      if (pulled === null) row.setPointerCapture(e.pointerId)
      pulled = inside(e)
      wake.current()
    }
    const release = (e: PointerEvent) => {
      from = null
      if (pulled === null) return
      const x = clamp(inside(e), 0, row.clientWidth)
      pulled = null
      const middle = (item: HTMLElement) => Math.abs(place(item).x + place(item).w / 2 - x)
      items().reduce((a, b) => (middle(b) < middle(a) ? b : a)).click()
      wake.current()
    }
    const lose = () => {
      from = pulled = null
      wake.current()
    }
    if (drag) {
      row.addEventListener('pointerdown', press)
      row.addEventListener('pointermove', move)
      row.addEventListener('pointerup', release)
      row.addEventListener('pointercancel', lose)
    }
    wake.current()
    return () => {
      cancelAnimationFrame(frame)
      watcher.disconnect()
      glass?.remove()
      row.removeEventListener('pointerdown', press)
      row.removeEventListener('pointermove', move)
      row.removeEventListener('pointerup', release)
      row.removeEventListener('pointercancel', lose)
    }
  }, [drag])
  return { track, drop }
}

/** The same drop for a group of buttons. It rests on one of them, follows the mouse or keyboard to another, and goes back. */
export function useRestingDrop<T extends HTMLElement>(rest: string | null, drag = false) {
  const [over, setOver] = useState<string | null>(null)
  const find = (target: EventTarget) => {
    const button = (target as Element).closest<HTMLButtonElement>('[data-drop]')
    if (button) setOver(button.disabled ? null : button.dataset.drop!)
  }
  return {
    ...useDrop<T>(over ?? rest, drag),
    follow: {
      onPointerOver: (e: Point) => { if (e.pointerType === 'mouse') find(e.target) },
      onPointerLeave: () => setOver(null),
      onFocus: (e: FocusEvent) => { if (e.target.matches(':focus-visible')) find(e.target) },
      onBlur: () => setOver(null),
    },
  }
}
