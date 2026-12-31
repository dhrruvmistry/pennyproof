import { type ComponentProps, type PointerEvent, type ReactNode, useCallback, useState } from 'react'
import { useGlass } from './glass'
import { useDrop } from './liquid'

/** A glass toolbar. The drop follows the pointer from button to button and goes away when it leaves. */
export function Bar({ label, children }: { label: string; children: ReactNode }) {
  const [over, setOver] = useState<string | null>(null)
  const { track, drop } = useDrop<HTMLDivElement>(over)
  const glass = useGlass<HTMLDivElement>()
  const both = useCallback((element: HTMLDivElement | null) => {
    track.current = element
    return glass(element)
  }, [glass, track])
  const follow = (e: PointerEvent) => {
    const button = (e.target as Element).closest<HTMLButtonElement>('[data-drop]')
    if (e.pointerType === 'mouse' && button) setOver(button.disabled ? null : button.dataset.drop!)
  }
  return (
    <div className="bar glass" role="toolbar" aria-label={label} ref={both} onPointerOver={follow} onPointerLeave={() => setOver(null)}>
      {children}
      <span className="drop" ref={drop} aria-hidden="true" />
    </div>
  )
}

export function BarButton({ name, ...rest }: ComponentProps<'button'> & { name: string }) {
  return <button type="button" data-drop={name} {...rest} />
}
