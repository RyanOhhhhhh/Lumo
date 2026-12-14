/**
 * 地图视野的「记忆」。
 *
 * 为什么要单独存：地图是三个模块之一，用户拖到某个城市、缩到某个层级之后，
 * 点开一条记录看一眼、或者切到时间轴再切回来，都不该被拽回初始的全国视野。
 *
 * 记多久由设置项 `map_remember_view` 决定：
 *   persistent — 存 localStorage，关掉浏览器下次还在
 *   session    — 存 sessionStorage，刷新还在、重开浏览器回默认（默认值）
 *   off        — 只在内存里留一份，刷新即回默认
 * 无论哪种，模块变量都管「同一个页面里来回切」。
 */

import { prefsSync } from './settings'
import { userKey } from './api'

export interface MapViewState {
  lat: number
  lng: number
  zoom: number
}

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

function mode(): 'persistent' | 'session' | 'off' {
  return prefsSync().map_remember_view
}

function readStore(store: Storage): MapViewState | null {
  try {
    const raw = store.getItem(userKey('mapView'))
    if (!raw) return null
    const parsed: unknown = JSON.parse(raw)
    return isValid(parsed) ? parsed : null
  } catch {
    return null
  }
}

export function readMapView(): MapViewState | null {
  if (loaded) return cached
  loaded = true
  const current = mode()
  if (current === 'off') {
    cached = null
    return null
  }
  if (current === 'persistent') {
    cached = readStore(localStorage)
    // 刚在设置里从「本次会话」改成「永久」时，先把这次会话的位置接过来
    if (!cached) cached = readStore(sessionStorage)
  } else {
    cached = readStore(sessionStorage)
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
  const current = mode()
  if (current === 'off') return
  try {
    const store = current === 'persistent' ? localStorage : sessionStorage
    store.setItem(userKey('mapView'), JSON.stringify(cached))
  } catch {
    /* 隐私模式下写不进去，内存里那份也够用 */
  }
}

/** 改完「记多久」这个设置后调用：把两种存储都清掉，从下一个视野重新记 */
export function clearMapView(): void {
  cached = null
  loaded = false
  try {
    localStorage.removeItem(userKey('mapView'))
  } catch {
    /* 忽略 */
  }
  try {
    sessionStorage.removeItem(userKey('mapView'))
  } catch {
    /* 忽略 */
  }
}
