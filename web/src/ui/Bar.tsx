import { type ComponentProps, type MouseEvent, type ReactNode, useState } from 'react'
import { useGlass } from './glass'
import { useRestingDrop } from './liquid'

/** One row of buttons can be dragged across. On a phone they stack, and a drag has to scroll the page. */
const row = matchMedia('(min-width: 1000px)')

/** A glass toolbar. The drop rests on the button you pressed last. */
export function Bar({ label, first, children }: { label: string; first: string; children: ReactNode }) {
  const [rest, setRest] = useState(first)
  const { track, drop, follow } = useRestingDrop<HTMLDivElement>(rest, row.matches)
  const press = (e: MouseEvent) => {
    const button = (e.target as Element).closest<HTMLElement>('[data-drop]')
    if (button) setRest(button.dataset.drop!)
  }
  return (
    <div className="bar glass" role="toolbar" aria-label={label} ref={useGlass(track)} onClick={press} {...follow}>
      {children}
      <span className="drop" ref={drop} aria-hidden="true" />
    </div>
  )
}

export function BarButton({ name, ...rest }: ComponentProps<'button'> & { name: string }) {
  return <button type="button" data-drop={name} {...rest} />
}
