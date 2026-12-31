import { type RefCallback, type RefObject, useCallback } from 'react'

/** Only Chromium can bend what is behind an element. Everyone else gets the same glass, blurred but not bent. */
const bends = typeof navigator !== 'undefined' && 'userAgentData' in navigator
  && !matchMedia('(prefers-reduced-transparency: reduce)').matches
const svg = 'http://www.w3.org/2000/svg'
let ids = 0
let shelf: SVGElement | null = null

/**
 * A picture that says, for every point, how far to look sideways: nothing in the middle, and more and more towards the
 * rounded edge, the way a thick piece of glass bends light. Red is left and right, green is up and down.
 */
function lens(w: number, h: number, radius: number, band: number) {
  const canvas = document.createElement('canvas')
  canvas.width = w
  canvas.height = h
  const g = canvas.getContext('2d')!
  const image = g.createImageData(w, h)
  const r = Math.min(radius, w / 2, h / 2)
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      const px = x + 0.5 - w / 2, py = y + 0.5 - h / 2
      const qx = Math.abs(px) - (w / 2 - r), qy = Math.abs(py) - (h / 2 - r)
      let nx = 0, ny = 0, inside: number
      if (qx > 0 && qy > 0) {
        const long = Math.hypot(qx, qy)
        inside = r - long
        nx = qx / long
        ny = qy / long
      } else if (qx > qy) {
        inside = r - qx
        nx = 1
      } else {
        inside = r - qy
        ny = 1
      }
      const pull = Math.max(0, 1 - Math.max(0, inside) / band) ** 2
      const at = (y * w + x) * 4
      image.data[at] = 127.5 - 127.5 * nx * Math.sign(px) * pull
      image.data[at + 1] = 127.5 - 127.5 * ny * Math.sign(py) * pull
      image.data[at + 2] = 128
      image.data[at + 3] = 255
    }
  }
  g.putImageData(image, 0, 0)
  return canvas.toDataURL()
}

function make(name: string, of: Record<string, string>, inside: Element) {
  const element = document.createElementNS(svg, name)
  for (const [key, value] of Object.entries(of)) element.setAttribute(key, value)
  inside.append(element)
  return element
}

/** A filter that bends whatever is behind one element. Undefined where the browser can't. */
export function bender(blur: number) {
  if (!bends) return
  if (!shelf) {
    shelf = make('svg', { width: '0', height: '0', 'aria-hidden': 'true', style: 'position:absolute' }, document.body) as SVGElement
  }
  const id = `glass-${++ids}`
  const filter = make('filter', { id, x: '0', y: '0', width: '100%', height: '100%', 'color-interpolation-filters': 'sRGB' }, shelf)
  const map = make('feImage', { x: '0', y: '0', preserveAspectRatio: 'none', result: 'lens' }, filter)
  if (blur) make('feGaussianBlur', { in: 'SourceGraphic', stdDeviation: String(blur), result: 'soft' }, filter)
  const bend = make('feDisplacementMap', {
    in: blur ? 'soft' : 'SourceGraphic', in2: 'lens', scale: '0', xChannelSelector: 'R', yChannelSelector: 'G',
  }, filter)
  return {
    css: `url(#${id})`,
    /** Draws the lens at half size, which is plenty for something this smooth. */
    shape(w: number, h: number, radius: number, band: number) {
      map.setAttribute('href', lens(Math.ceil(w / 2), Math.ceil(h / 2), radius / 2, band / 2))
    },
    fit(w: number, h: number) {
      map.setAttribute('width', String(w))
      map.setAttribute('height', String(h))
    },
    strength: (pixels: number) => bend.setAttribute('scale', pixels.toFixed(1)),
    remove: () => filter.remove(),
  }
}

const band = 20

/** Put this on a .glass element's ref and its edges bend the page behind it. `also` is filled in with the same element. */
export function useGlass<T extends HTMLElement>(also?: RefObject<T | null>): RefCallback<T> {
  return useCallback((element: T | null) => {
    if (also) also.current = element
    const glass = element && bender(4)
    if (!glass) return
    glass.strength(band * 2)
    let timer = 0
    const fit = () => {
      const w = element.offsetWidth, h = element.offsetHeight
      if (!w || !h) return
      glass.shape(w, h, parseFloat(getComputedStyle(element).borderTopLeftRadius), band)
      glass.fit(w, h)
      element.style.backdropFilter = `${glass.css} saturate(1.4)`
    }
    const watcher = new ResizeObserver(() => {
      clearTimeout(timer)
      timer = window.setTimeout(fit, 90)
    })
    watcher.observe(element)
    fit()
    return () => {
      clearTimeout(timer)
      watcher.disconnect()
      glass.remove()
    }
  }, [also])
}
