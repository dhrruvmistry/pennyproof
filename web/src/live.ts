import { useEffect, useRef, useState } from 'react'

export type Role = 'LEADER' | 'FOLLOWER' | 'TRIAL' | 'CANDIDATE' | 'DOWN'
export interface Server {
  up: boolean; role: Role; term: number; votedFor: number; leader: number
  confirmed: number; saved: number; group: number; reach: number; cents: number
}
export interface Flight { from: number; to: number; kind: string; sentAt: number; arrivesAt: number; lost: boolean }
export interface Note { at: number; tone: 'good' | 'bad' | 'warn' | 'info'; text: string }
export interface Payment {
  id: number; at: number; from: string; to: string; cents: number
  state: 'waiting' | 'confirmed' | 'declined'; copies: number; number: number
}
export interface Money {
  expected: number; actual: number; payments: number; broken: string | null; balances: Record<string, number>
}
interface Frame {
  now: number; servers: Server[]; flights: Flight[]; notes: Note[]; payments: Payment[]; money: Money
  losingMessages: boolean
}

/** What React draws. Flights go straight to the stage, which has its own faster loop. */
export interface View {
  servers: Server[]; notes: (Note & { id: number })[]; payments: Payment[]; money: Money; losing: boolean
}

/** Fast-moving things the stage reads on every animation frame. */
export class Feed {
  flights: Flight[] = []
  servers: Server[] = []
  private latest = 0
  private heardAt = 0
  private shown = 0

  hear(frame: Frame) {
    this.latest = frame.now
    this.heardAt = performance.now()
    this.servers = frame.servers
    this.flights.push(...frame.flights)
  }

  /** The cluster's clock, a little behind so that messages always arrive before they need drawing. */
  now() {
    const target = this.latest + Math.min(performance.now() - this.heardAt, 200) - 120
    // Never step back, except after starting over.
    this.shown = target < this.shown - 1500 ? target : Math.max(this.shown, target)
    return this.shown
  }

  clear() {
    this.flights = []
    this.shown = 0
  }
}

export type Ask = { do: string; server?: number; side?: number[]; on?: boolean }
export type Link = 'connecting' | 'open' | 'full' | 'ended'

const base = import.meta.env.VITE_LIVE_URL ?? location.origin
export const api = (path: string) => base + path

export function useLive() {
  const [view, setView] = useState<View | null>(null)
  const [link, setLink] = useState<Link>('connecting')
  const feed = useRef(new Feed()).current
  const socket = useRef<WebSocket | null>(null)
  const forget = useRef<() => void>(() => {})

  useEffect(() => {
    let closed = false
    let timer = 0
    let tries = 0
    let notes: View['notes'] = []
    let payments: Payment[] = []
    let ids = 0
    let drawnAt = 0
    let waiting: Frame | null = null
    forget.current = () => {
      notes = []
      payments = []
      feed.clear()
    }

    const draw = (frame: Frame) => {
      drawnAt = performance.now()
      waiting = null
      setView({ servers: frame.servers, notes, payments, money: frame.money, losing: frame.losingMessages })
    }
    const connect = () => {
      const ws = new WebSocket(base.replace(/^http/, 'ws') + '/live')
      socket.current = ws
      ws.onopen = () => {
        forget.current()
        tries = 0
        setLink('open')
        ws.send(JSON.stringify({ do: 'pause', on: document.hidden }))
      }
      ws.onmessage = (event) => {
        const frame: Frame = JSON.parse(event.data)
        feed.hear(frame)
        if (frame.notes.length) notes = [...frame.notes.map((n) => ({ ...n, id: ++ids })).reverse(), ...notes].slice(0, 40)
        for (const p of frame.payments) {
          const at = payments.findIndex((q) => q.id === p.id)
          payments = at < 0 ? [p, ...payments].slice(0, 30) : payments.with(at, p)
        }
        // React doesn't need twenty updates a second when nothing worth reading has changed.
        waiting = frame
        if (frame.notes.length || frame.payments.length || performance.now() - drawnAt > 180) draw(frame)
      }
      ws.onclose = (event) => {
        if (closed) return
        if (event.code === 1000) return setLink('ended')
        setLink(event.code === 1013 ? 'full' : 'connecting')
        timer = window.setTimeout(connect, Math.min(8000, 600 * 2 ** tries++))
      }
    }
    const visibility = () => {
      if (waiting && !document.hidden) draw(waiting)
      if (socket.current?.readyState === 1) socket.current.send(JSON.stringify({ do: 'pause', on: document.hidden }))
    }
    connect()
    document.addEventListener('visibilitychange', visibility)
    return () => {
      closed = true
      clearTimeout(timer)
      socket.current?.close()
      document.removeEventListener('visibilitychange', visibility)
    }
  }, [feed])

  const ask = (what: Ask) => {
    if (what.do === 'reset') forget.current()
    if (socket.current?.readyState === 1) socket.current.send(JSON.stringify(what))
  }
  return { view, link, feed, ask }
}

export const euros = (cents: number) =>
  new Intl.NumberFormat('en-IE', { style: 'currency', currency: 'EUR' }).format(cents / 100)
