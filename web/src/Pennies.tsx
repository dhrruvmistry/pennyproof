/**
 * The folder's empty slots, with a few pennies already in them. Places are counted in slots, across from the middle of the
 * page and down from the middle of the section.
 */
export function Pennies({ at }: { at: [number, number][] }) {
  return (
    <div className="slots" aria-hidden="true">
      {at.map(([x, y]) => (
        <img key={`${x} ${y}`} src="/penny.webp" alt="" width="560" height="560"
          style={{ left: `calc(50% + ${x} * var(--slot))`, top: `calc(50% + ${y} * var(--slot))` }} />
      ))}
    </div>
  )
}
