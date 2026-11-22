/**
 * 地图视野的「记忆」。
 *
 * 为什么要单独存：地图是三个模块之一，用户拖到某个城市、缩到某个层级之后，
 * 点开一条记录看一眼、或者切到时间轴再切回来，都不该被拽回初始的全国视野。
 *
 * 两个位置都记：模块变量管「同一个页面里来回切」，
 * sessionStorage 管「刷新页面之后」。用 session 不用 local，
 * 是为了下次打开浏览器时回到默认视野，而不是停在上次临时逛到的地方。
 */

export interface MapViewState {
  lat: number
  lng: number
  zoom: number
}

const STORAGE_KEY = 'liuguang.mapView'

let cached: MapViewState | null = null
let loaded = false

function isValid(value: unknown): value is MapViewState {
  if (!value || typeof value !== 'object') return false
  const v = value as Record<string, unknown>
  return (
    Number.isFinite(v.lat) &&
    Number.isFinite(v.lng) &&
    Number.isFinite(v.zoom) &&
    Math.abs(v.lat as number) <= 90 &&
    Math.abs(v.lng as number) <= 180
  )
}

export function readMapView(): MapViewState | null {
  if (loaded) return cached
  loaded = true
  try {
    const raw = sessionStorage.getItem(STORAGE_KEY)
    if (raw) {
      const parsed: unknown = JSON.parse(raw)
      if (isValid(parsed)) cached = parsed
    }
  } catch {
    cached = null
  }
  return cached
}

export function writeMapView(state: MapViewState): void {
  if (!isValid(state)) return
  cached = {
    lat: Number(state.lat.toFixed(6)),
    lng: Number(state.lng.toFixed(6)),
    zoom: Number(state.zoom.toFixed(2))
  }
  loaded = true
  try {
    sessionStorage.setItem(STORAGE_KEY, JSON.stringify(cached))
  } catch {
    /* 隐私模式下写不进去，内存里那份也够用 */
  }
}
