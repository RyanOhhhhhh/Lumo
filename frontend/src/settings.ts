/**
 * 个人偏好的前端缓存。
 *
 * 偏好的真实来源是服务端的 `users.prefs_json`（换成手机、换台电脑都一样），
 * 这里存一份内存副本：各页面同步读 `prefsSync()`，不用为了一个开关等接口。
 * 首次进入时 `loadPrefs()` 拉一次；改设置走 `savePrefs()` 并顺手更新缓存。
 */

import { api, localParts, type UserPrefs } from './api'

/** 与后端 schemas.UserPrefs 的默认值保持一致：接口失败时退回这套 */
export const DEFAULT_PREFS: UserPrefs = {
  compose_after_save: 'timeline',
  compose_auto_location: false,
  compose_use_photo_exif: true,
  compose_draft: true,
  timeline_default_open: 'latest',
  time_format: '24h',
  show_weekday: true,
  map_remember_view: 'session',
  home_view: 'timeline',
  report_tone: 'warm',
  report_length: 'short',
  report_include_photos: false,
  report_advice: true,
  report_auto: true,
  report_auto_hour: 0,
  report_auto_minute: 1,
  theme_accent: 'clay',
  ui_scale: 'normal',
  reduce_motion: false,
  compose_templates: ['今天吃了什么', '随手一拍', '在路上']
}

let cached: UserPrefs | null = null
let inflight: Promise<UserPrefs> | null = null

/**
 * 把「外观」类的偏好落到 DOM 上。
 *
 * 颜色/缩放/动效都靠 body 上的 data 属性 + 全局 CSS（`style.css`）实现，
 * 组件里不用各自判断，换主题时也不必把每个组件都改一遍。
 */
export function applyAppearance(prefs: UserPrefs = prefsSync()): void {
  if (typeof document === 'undefined') return
  const body = document.body
  body.dataset.accent = prefs.theme_accent
  body.dataset.scale = prefs.ui_scale
  body.classList.toggle('reduce-motion', prefs.reduce_motion)
}

/** 同步读：拿不到就用默认值，组件里可以直接用，不必 await */
export function prefsSync(): UserPrefs {
  return cached ?? DEFAULT_PREFS
}

export async function loadPrefs(force = false): Promise<UserPrefs> {
  if (!force && cached) return cached
  if (!force && inflight) return inflight
  inflight = api
    .prefs()
    .then((prefs) => {
      cached = { ...DEFAULT_PREFS, ...prefs }
      applyAppearance(cached)
      return cached
    })
    .catch(() => {
      // 设置接口挂了不该让整个页面打不开，先按默认值跑
      cached = cached ?? { ...DEFAULT_PREFS }
      applyAppearance(cached)
      return cached
    })
    .finally(() => {
      inflight = null
    })
  return inflight
}

export async function savePrefs(patch: Partial<UserPrefs>): Promise<UserPrefs> {
  const next = await api.updatePrefs(patch)
  cached = { ...DEFAULT_PREFS, ...next }
  applyAppearance(cached)
  return cached
}

/** 退出登录时清掉，免得换账号后还沿用上一个人的偏好 */
export function resetPrefsCache(): void {
  cached = null
  inflight = null
  applyAppearance(DEFAULT_PREFS)
}

/**
 * 按设置里的「时间格式」渲染时刻。
 * 24 小时制：22:40；12 小时制：下午 10:40（写成「下午 10:40」而不是 PM 10:40，中文里更顺）。
 */
export function clockText(iso: string, offsetMinutes: number): string {
  const at = localParts(iso, offsetMinutes)
  const mm = String(at.minute).padStart(2, '0')
  if (prefsSync().time_format === '12h') {
    const half = at.hour < 12 ? '上午' : '下午'
    const hour12 = at.hour % 12 === 0 ? 12 : at.hour % 12
    return `${half} ${hour12}:${mm}`
  }
  return `${String(at.hour).padStart(2, '0')}:${mm}`
}

/** 日期 + 时刻（详情页、地图气泡用），时刻部分跟随时间格式设置 */
export function dateTimeText(iso: string, offsetMinutes: number): string {
  const at = localParts(iso, offsetMinutes)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${at.year}-${pad(at.month)}-${pad(at.day)} ${clockText(iso, offsetMinutes)}`
}
