// Animated List from HonestUI, by way of 21st.dev. See README.md in this folder.
import { AnimatePresence, motion, useReducedMotion } from 'motion/react'
import { Children, isValidElement, type ReactElement, type ReactNode } from 'react'
import { ease } from './ease'

/** A feed with the newest item on top. Older ones slide down to make room. Give every child a stable key. */
export function AnimatedList({ children, live = false, className }: { children: ReactNode; live?: boolean; className?: string }) {
  const reduce = useReducedMotion() ?? false
  const items = Children.toArray(children).filter(isValidElement) as ReactElement[]
  return (
    <div role={live ? 'log' : undefined} aria-live={live ? 'polite' : undefined} className={className}>
      <AnimatePresence initial={false} mode="popLayout">
        {items.map((item) => (
          <motion.div key={item.key} layout={reduce ? false : 'position'} initial={reduce ? { opacity: 0 } : { opacity: 0, y: -12 }}
            animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0, transition: { duration: 0.12 } }}
            transition={{ duration: reduce ? 0.15 : 0.35, ease }}>
            {item}
          </motion.div>
        ))}
      </AnimatePresence>
    </div>
  )
}
