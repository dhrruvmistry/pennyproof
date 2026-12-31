// Text Morph from Motion Primitives, by way of 21st.dev. See README.md in this folder.
import { AnimatePresence, motion, useReducedMotion } from 'motion/react'
import { useId } from 'react'
import { ease } from './ease'

/** Changes from one wording to another by moving the letters they share. */
export function TextMorph({ children }: { children: string }) {
  const id = useId()
  const reduce = useReducedMotion()
  if (reduce) return <span>{children}</span>
  const seen: Record<string, number> = {}
  const letters = [...children].map((letter) => {
    const low = letter.toLowerCase()
    seen[low] = (seen[low] ?? 0) + 1
    return { key: `${id}${low}${seen[low]}`, letter: letter === ' ' ? '\u00a0' : letter }
  })
  return (
    <span className="morph">
      <span className="unseen">{children}</span>
      <AnimatePresence mode="popLayout" initial={false}>
        {letters.map(({ key, letter }) => (
          <motion.span key={key} layoutId={key} aria-hidden="true" initial={{ opacity: 0 }} animate={{ opacity: 1 }} exit={{ opacity: 0 }}
            transition={{ duration: 0.28, ease }}>{letter}</motion.span>
        ))}
      </AnimatePresence>
    </span>
  )
}
