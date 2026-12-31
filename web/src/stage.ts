import * as THREE from 'three'
import { RoomEnvironment } from 'three/addons/environments/RoomEnvironment.js'
import type { Feed, Server } from './live'

const COPPER = new THREE.Color('#d9824f')
const TARNISH = new THREE.Color('#4d3a33')
/** The board's own blues, matching the stylesheet: shadows and the crack, then the inside of a slot. */
const NIGHT = '#0a1838'
const SLOT = ['#0f2454', '#17336f']
const RADIUS = 1
const MOST_FLIGHTS = 220

/** Where each server's coin sits, going round like a clock with Server 1 at the top. Phones have more height to use. */
let deep = 3.05
const spot = (i: number) => {
  const a = (i / 5) * Math.PI * 2 - Math.PI / 2
  return new THREE.Vector3(Math.cos(a) * 2.45, 0, Math.sin(a) * deep)
}

function relief(face: string) {
  const size = 1024
  const canvas = document.createElement('canvas')
  canvas.width = canvas.height = size
  const g = canvas.getContext('2d')!
  g.fillStyle = '#555'
  g.fillRect(0, 0, size, size)
  g.translate(size / 2, size / 2)
  g.fillStyle = '#fff'
  // Beading round the edge, like a real penny.
  for (let i = 0; i < 64; i++) {
    g.rotate((Math.PI * 2) / 64)
    g.beginPath()
    g.arc(0, -468, 13, 0, 7)
    g.fill()
  }
  g.textAlign = 'center'
  g.textBaseline = 'middle'
  g.font = "800 80px 'Archivo Variable'"
  const around = 'PENNYPROOF   PENNYPROOF   '
  for (const letter of around) {
    g.fillText(letter, 0, -388)
    g.rotate((Math.PI * 2) / around.length)
  }
  g.lineWidth = 6
  g.strokeStyle = '#ddd'
  g.beginPath()
  g.arc(0, 0, 318, 0, 7)
  g.stroke()
  g.font = "800 430px 'Archivo Variable'"
  // Centre what is actually drawn, not the line it sits on.
  const ink = g.measureText(face)
  g.fillText(face, 0, (ink.actualBoundingBoxAscent - ink.actualBoundingBoxDescent) / 2)
  // Soft edges make the relief catch light instead of looking cut out.
  const soft = document.createElement('canvas')
  soft.width = soft.height = size
  const s = soft.getContext('2d')!
  s.filter = 'blur(4px)'
  s.drawImage(canvas, 0, 0)
  const texture = new THREE.CanvasTexture(soft)
  texture.anisotropy = 8
  return texture
}

/** A round hole punched in the board: dark at the top, where the edge shades it, with light catching the lower lip. */
function slot() {
  const size = 512, mid = size / 2
  const canvas = document.createElement('canvas')
  canvas.width = canvas.height = size
  const g = canvas.getContext('2d')!
  const lip = g.createLinearGradient(0, 0, 0, size)
  lip.addColorStop(0, '#12295c')
  lip.addColorStop(1, '#6f93dd')
  g.fillStyle = lip
  g.beginPath()
  g.arc(mid, mid, mid - 2, 0, 7)
  g.fill()
  const well = g.createLinearGradient(0, 0, 0, size)
  well.addColorStop(0, SLOT[0])
  well.addColorStop(1, SLOT[1])
  g.fillStyle = well
  g.beginPath()
  g.arc(mid, mid, mid - 9, 0, 7)
  g.fill()
  const texture = new THREE.CanvasTexture(canvas)
  texture.colorSpace = THREE.SRGBColorSpace
  texture.anisotropy = 8
  return texture
}

interface Coin {
  hole: THREE.Mesh
  group: THREE.Group
  metal: THREE.MeshStandardMaterial[]
  life: number
  lift: number
  hop: number
  confirmed: number
  at: THREE.Vector3
}

export interface Anchor { x: number; y: number }

export class Stage {
  private renderer: THREE.WebGLRenderer
  private scene = new THREE.Scene()
  private camera = new THREE.PerspectiveCamera(30, 1, 0.1, 100)
  private coins: Coin[] = []
  private pennies: THREE.InstancedMesh
  private crack: THREE.Mesh
  private gap = 0
  private cut = new THREE.Vector3(1, 0, 0)
  private middle = new THREE.Vector3()
  private side = [0, 0, 0, 0, 0]
  private calm = matchMedia('(prefers-reduced-motion: reduce)').matches
  private frame = 0
  private before = performance.now()
  private size = { w: 1, h: 1 }
  private watcher: ResizeObserver
  private seen = true
  private looker: IntersectionObserver
  private pointer = new THREE.Vector2()
  private lean = new THREE.Vector2()

  constructor(private box: HTMLElement, private feed: Feed, private place: (at: Anchor[]) => void,
    private beside: (width: number) => number) {
    this.renderer = new THREE.WebGLRenderer({ antialias: true, alpha: true, powerPreference: 'high-performance' })
    this.renderer.setPixelRatio(Math.min(devicePixelRatio, 2))
    this.renderer.toneMapping = THREE.ACESFilmicToneMapping
    this.renderer.toneMappingExposure = 1.05
    this.renderer.shadowMap.enabled = true
    this.renderer.shadowMap.type = THREE.PCFShadowMap
    box.append(this.renderer.domElement)

    const light = new THREE.PMREMGenerator(this.renderer)
    this.scene.environment = light.fromScene(new RoomEnvironment(), 0.03).texture
    this.scene.environmentIntensity = 0.75
    light.dispose()
    const sun = new THREE.DirectionalLight('#fff4e2', 3.2)
    sun.position.set(-5, 9, 4)
    sun.castShadow = true
    sun.shadow.mapSize.set(2048, 2048)
    sun.shadow.radius = 7
    Object.assign(sun.shadow.camera, { left: -7, right: 7, top: 7, bottom: -7 })
    this.scene.add(sun)

    const ground = new THREE.Mesh(new THREE.PlaneGeometry(40, 40), new THREE.ShadowMaterial({ color: NIGHT, opacity: 0.42 }))
    ground.rotation.x = -Math.PI / 2
    ground.receiveShadow = true
    this.scene.add(ground)

    const hole = new THREE.MeshBasicMaterial({ map: slot(), transparent: true, toneMapped: false })
    for (let i = 0; i < 5; i++) this.coins.push(this.mint(i, hole))
    // Drawn over the holes, so a coin's shadow falls into its own slot.
    ground.renderOrder = 1
    this.pennies = new THREE.InstancedMesh(new THREE.CylinderGeometry(0.1, 0.1, 0.035, 24),
      new THREE.MeshStandardMaterial({ metalness: 0.55, roughness: 0.35 }), MOST_FLIGHTS)
    this.pennies.instanceMatrix.setUsage(THREE.DynamicDrawUsage)
    this.pennies.setColorAt(0, new THREE.Color())
    this.pennies.frustumCulled = false
    this.pennies.castShadow = true
    this.scene.add(this.pennies)

    this.crack = new THREE.Mesh(new THREE.BufferGeometry(), new THREE.MeshBasicMaterial({ color: NIGHT, side: THREE.DoubleSide }))
    this.crack.position.y = 0.002
    this.crack.visible = false
    this.crack.frustumCulled = false
    this.scene.add(this.crack)

    this.watcher = new ResizeObserver(() => this.fit())
    this.watcher.observe(box)
    this.looker = new IntersectionObserver(([e]) => { this.seen = e.isIntersecting })
    this.looker.observe(box)
    addEventListener('pointermove', this.point, { passive: true })
    this.fit()
    this.frame = requestAnimationFrame(this.draw)
  }

  private point = (e: PointerEvent) => {
    if (e.pointerType === 'mouse') this.pointer.set(e.clientX / innerWidth - 0.5, e.clientY / innerHeight - 0.5)
  }

  private mint(i: number, hollow: THREE.Material): Coin {
    const group = new THREE.Group()
    const metal = () => new THREE.MeshStandardMaterial({ color: COPPER, metalness: 1 })
    const edge = metal()
    const face = metal()
    face.bumpMap = face.roughnessMap = relief(String(i + 1))
    face.bumpScale = 9
    const back = metal()
    back.bumpMap = back.roughnessMap = relief('')
    back.bumpScale = 9
    const body = new THREE.Mesh(new THREE.CylinderGeometry(RADIUS, RADIUS, 0.13, 128), [edge, face, back])
    body.rotation.y = Math.PI / 2
    const rim = new THREE.Mesh(new THREE.TorusGeometry(RADIUS - 0.02, 0.05, 20, 128), edge)
    rim.rotation.x = Math.PI / 2
    rim.scale.z = 1.7
    group.add(body, rim)
    group.traverse((o) => { o.castShadow = o.receiveShadow = true })
    this.scene.add(group)
    const hole = new THREE.Mesh(new THREE.CircleGeometry(RADIUS * 1.17, 96), hollow)
    hole.rotation.x = -Math.PI / 2
    this.scene.add(hole)
    return { hole, group, metal: [edge, face, back], life: 1, lift: 0, hop: 0, confirmed: 0, at: spot(i) }
  }

  private fit() {
    const w = this.box.clientWidth, h = this.box.clientHeight
    if (!w || !h) return
    this.size = { w, h }
    this.renderer.setSize(w, h)
    this.camera.aspect = w / h
    // Back off until all five coins and their labels fit between whatever is beside, above and below them.
    const free = this.beside(w)
    deep = free < w ? 3.05 : 3.4
    const tall = 2 * Math.tan((this.camera.fov * Math.PI) / 360)
    const distance = Math.max((7.9 * h) / (free * tall), ((free < w ? 8.6 : 8.9) * h) / ((h - (free < w ? 190 : 20)) * tall))
    this.camera.userData.home = new THREE.Vector3(0, distance * 0.87, distance * 0.5)
    this.camera.updateProjectionMatrix()
  }

  /** Lays the crack between the two sides of a split and works out which way each side drifts. */
  private tear(servers: Server[]) {
    const groups = servers.map((s) => s.group)
    const split = groups.some((g) => g !== groups[0])
    if (split) {
      const centre = (g: boolean) => {
        const c = new THREE.Vector3()
        let n = 0
        groups.forEach((group, i) => {
          if ((group === groups[0]) === g) { c.add(spot(i)); n++ }
        })
        return c.divideScalar(n)
      }
      const a = centre(true), b = centre(false)
      this.cut.copy(b).sub(a).normalize()
      // Halfway between the coins that come closest to the line, so the crack never runs under one.
      const along = groups.map((_, i) => spot(i).dot(this.cut))
      const near = Math.max(...along.filter((_, i) => groups[i] === groups[0]))
      const far = Math.min(...along.filter((_, i) => groups[i] !== groups[0]))
      this.middle.copy(this.cut).multiplyScalar((near + far) / 2)
      this.side = groups.map((g) => (g === groups[0] ? -1 : 1))
    }
    return split
  }

  private drawCrack() {
    this.crack.visible = this.gap > 0.01
    if (!this.crack.visible) return
    const steps = 46, points: number[] = [], order: number[] = []
    const along = new THREE.Vector3(-this.cut.z, 0, this.cut.x)
    const p = new THREE.Vector3()
    for (let i = 0; i <= steps; i++) {
      const t = (i / steps - 0.5) * 2
      const jag = Math.sin(i * 12.9898) * 0.16 + Math.sin(i * 4.1) * 0.1
      // Opens from the middle outwards and thins to nothing at both ends.
      const width = Math.max(0, this.gap - Math.abs(t)) * 0.42 * (0.75 + 0.25 * Math.sin(i * 7.7))
      for (const s of [-1, 1]) {
        p.copy(this.middle).addScaledVector(along, t * 6.4).addScaledVector(this.cut, jag + s * width)
        points.push(p.x, 0, p.z)
      }
      if (i < steps) order.push(i * 2, i * 2 + 1, i * 2 + 2, i * 2 + 1, i * 2 + 3, i * 2 + 2)
    }
    this.crack.geometry.setAttribute('position', new THREE.Float32BufferAttribute(points, 3))
    this.crack.geometry.setIndex(order)
  }

  private draw = (time: number) => {
    this.frame = requestAnimationFrame(this.draw)
    const dt = Math.min(0.05, (time - this.before) / 1000)
    this.before = time
    const servers = this.feed.servers
    if (!this.seen || !servers.length) return
    const ease = (rate: number) => 1 - Math.exp(-dt * rate)
    const now = this.feed.now()

    const split = this.tear(servers)
    this.gap += ((split ? 1 : 0) - this.gap) * ease(split ? 7 : 5)
    this.drawCrack()

    this.coins.forEach((coin, i) => {
      const s = servers[i]
      const leads = s.role === 'LEADER'
      coin.life += ((s.up ? 1 : 0) - coin.life) * ease(5)
      coin.lift += ((leads ? 1 : 0) - coin.lift) * ease(5)
      if (s.confirmed > coin.confirmed && coin.confirmed && s.up) coin.hop = 1
      coin.confirmed = s.confirmed
      coin.hop = Math.max(0, coin.hop - dt * 2.6)
      const idle = this.calm ? 0 : Math.sin(time / 1400 + i * 1.7)
      const flying = Math.sin(coin.life * Math.PI)
      coin.at.copy(spot(i)).addScaledVector(this.cut, this.side[i] * this.gap * 0.42)
      coin.hole.position.set(coin.at.x, -0.004, coin.at.z)
      coin.group.position.copy(coin.at)
      coin.group.position.y = 0.09 + coin.life * (0.16 + 0.03 * idle) + coin.lift * 0.3 + flying * 1.1
        + Math.sin(coin.hop * Math.PI) * 0.12
      // Dead coins lie blank side up.
      coin.group.rotation.set((1 - coin.life) * Math.PI + coin.lift * 0.13 + coin.life * 0.015 * idle, 0,
        coin.life * 0.02 * idle + (coin.lift * (this.calm ? 0 : Math.sin(time / 900))) * 0.07)
      const wantsVote = s.role === 'CANDIDATE' || s.role === 'TRIAL'
      if (wantsVote && !this.calm) coin.group.rotation.z += Math.sin(time / 60) * 0.03
      coin.metal.forEach((m) => {
        m.color.copy(TARNISH).lerp(COPPER, coin.life)
        // Like a proof coin: frosted lettering on a mirror. The edge has no lettering.
        m.roughness = m.roughnessMap ? 1 - 0.3 * coin.life : 0.85 - 0.6 * coin.life
        m.metalness = 0.35 + 0.65 * coin.life
      })
    })

    this.fly(now)
    this.lean.lerp(this.pointer, ease(3))
    const home: THREE.Vector3 = this.camera.userData.home
    this.camera.position.copy(home)
    if (!this.calm) {
      this.camera.position.x += this.lean.x * 1.1
      this.camera.position.y -= this.lean.y * 0.6
    }
    this.camera.lookAt(0, 0, 0.3)
    this.renderer.render(this.scene, this.camera)
    this.place(this.coins.map((coin) => {
      const p = coin.at.clone().add(new THREE.Vector3(0, 0, RADIUS + 0.24)).project(this.camera)
      return { x: (p.x / 2 + 0.5) * this.size.w, y: (-p.y / 2 + 0.5) * this.size.h }
    }))
  }

  private fly(now: number) {
    this.feed.flights = this.feed.flights.filter((f) => f.arrivesAt > now).slice(-MOST_FLIGHTS)
    const m = new THREE.Matrix4(), q = new THREE.Quaternion(), p = new THREE.Vector3(), size = new THREE.Vector3()
    const tint = new THREE.Color(), turn = new THREE.Euler()
    let n = 0
    for (const f of this.feed.flights) {
      const t = (now - f.sentAt) / (f.arrivesAt - f.sentAt)
      if (t < 0) continue
      const from = this.coins[f.from].group.position, to = this.coins[f.to].group.position
      // A lost message makes it halfway and drops through the floor.
      const way = f.lost ? t * 0.55 : t
      p.lerpVectors(from, to, way)
      const heavy = f.kind === 'copy' || f.kind === 'vote'
      p.y += Math.sin(way * Math.PI) * (heavy ? 1.15 : 0.6)
      if (f.lost) p.y *= Math.max(0, 1 - t * t * 1.1)
      const scale = (heavy ? 2.1 : f.kind === 'beat' || f.kind === 'ok' ? 1 : 1.4) * Math.min(1, t * 9, (1 - t) * 9)
        * (f.lost ? 1 - t * 0.7 : 1)
      turn.set(t * 7, 0, t * 5)
      m.compose(p, q.setFromEuler(turn), size.setScalar(Math.max(0.001, scale)))
      this.pennies.setMatrixAt(n, m)
      tint.set(f.lost ? '#b3261e' : f.kind === 'copy' ? '#ff9a52' : f.kind === 'vote' ? '#ffffff'
        : f.kind === 'ask' || f.kind === 'trial' ? '#f4e6b8' : f.kind === 'beat' ? '#e6edff' : '#7d9fe8')
      this.pennies.setColorAt(n++, tint)
    }
    this.pennies.count = n
    this.pennies.instanceMatrix.needsUpdate = true
    if (this.pennies.instanceColor) this.pennies.instanceColor.needsUpdate = true
  }

  close() {
    cancelAnimationFrame(this.frame)
    this.watcher.disconnect()
    this.looker.disconnect()
    removeEventListener('pointermove', this.point)
    this.renderer.dispose()
    this.renderer.domElement.remove()
  }
}
