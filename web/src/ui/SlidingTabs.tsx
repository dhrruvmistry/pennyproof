import type { KeyboardEvent } from 'react'
import { useDrop } from './liquid'

/** Two or more tabs with a drop of glass that glides to the one you pick. Drag it, press a tab, or use the arrow keys. */
export function SlidingTabs<T extends string>({ label, tabs, value, onChange, panel }: {
  label: string; tabs: Record<T, string>; value: T; onChange: (tab: T) => void; panel: string
}) {
  const { track, drop } = useDrop<HTMLDivElement>(value, true)
  const names = Object.keys(tabs) as T[]
  const key = (e: KeyboardEvent) => {
    const by = { ArrowRight: 1, ArrowLeft: -1 }[e.key]
    if (!by) return
    const next = (names.indexOf(value) + by + names.length) % names.length
    onChange(names[next])
    ;(e.currentTarget.children[next] as HTMLElement).focus()
  }
  return (
    <div className="tabs" role="tablist" aria-label={label} onKeyDown={key} ref={track}>
      {names.map((name) => (
        <button key={name} type="button" role="tab" data-drop={name} aria-selected={value === name} aria-controls={panel}
          tabIndex={value === name ? 0 : -1} onClick={() => onChange(name)}>{tabs[name]}</button>
      ))}
      <span className="drop" ref={drop} aria-hidden="true" />
    </div>
  )
}
