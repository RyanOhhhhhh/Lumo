const TOKEN_KEY = 'liuguang.token'

export interface AppliedLocation {
  lat: number
  lng: number
  place_name: string | null
}

export interface Media {
  id: number
  width: number
  height: number
  mime: string
  sort: number
  captured_at: string | null
  thumb_url: string
  display_url: string
  original_url: string
  /** 服务端用照片 EXIF 自动补上的地点（上传时才有） */
  applied_location?: AppliedLocation | null
}

export interface Entry {
  id: number
  content: string
  happened_at: string
  happened_tz_offset: number
  lat: number | null
  lng: number | null
  coord_system: string
  place_name: string | null
  mood: string | null
  created_at: string
  status: 'normal' | 'hidden' | 'deleted'
  media: Media[]
}

export interface EntryPage {
  items: Entry[]
  next_cursor: string | null
  total: number
}

/** 时间轴首屏的一个月份卡片：只有条数、最近时间和一张封面缩略图。 */
export interface MonthSummary {
  year: number
  month: number
  count: number
  latest_at: string
  latest_tz_offset: number
  cover_thumb_url: string | null
}

export interface MapPin {  id: number
  lat: number
  lng: number
  happened_at: string
  happened_tz_offset: number
  place_name: string | null
  content: string
  thumb_url: string | null
  display_url: string | null
  media_count: number
}

export interface ReverseGeo {
  lat: number
  lng: number
  place_name: string | null
}

export interface PhotoLocation {
  lat: number | null
  lng: number | null
  captured_at: string | null
}

export interface MapPoints {
  items: MapPin[]
  total: number
}

export interface User {
  id: number
  username: string | null
  email: string
  nickname: string
  role: string
  is_active: boolean
  created_at: string
  /** 现签的头像地址；没上传过就是默认头像 */
  avatar_url: string | null
}

/** 一段时间（日/周/月/年）的 AI 回顾。 */
export interface Report {
  id: number
  kind: 'daily' | 'weekly' | 'monthly' | 'yearly'
  period_start: string
  period_end: string
  content_md: string
  model: string
  tokens_in: number
  tokens_out: number
  status: 'pending' | 'done' | 'failed'
  error: string | null
  source_entry_count: number
  source_latest_at: string | null
  created_at: string
  updated_at: string | null
  /** 生成之后这段时间的记录变过没有；true 表示该重新生成 */
  stale: boolean
}

/**
 * 极简内存缓存：切页面（路由卸载组件）时不丢，只有写操作才失效。
 * 手机上每次回到时间轴都重拉接口 + 重下图片，是最费流量的行为。
 */
const cache = new Map<string, { at: number; data: unknown }>()
const CACHE_TTL_MS = 120_000

function invalidateCache(): void {
  cache.clear()
}

async function cached<T>(key: string, loader: () => Promise<T>): Promise<T> {
  const hit = cache.get(key)
  const now = Date.now()
  if (hit && now - hit.at < CACHE_TTL_MS) return hit.data as T
  const data = await loader()
  cache.set(key, { at: now, data })
  return data
}

export const token = {
  get: () => localStorage.getItem(TOKEN_KEY),
  set: (value: string) => localStorage.setItem(TOKEN_KEY, value),
  clear: () => localStorage.removeItem(TOKEN_KEY)
}

export class ApiError extends Error {
  status: number
  constructor(status: number, message: string) {
    super(message)
    this.status = status
  }
}

async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers)
  const current = token.get()
  if (current) headers.set('Authorization', `Bearer ${current}`)
  if (init.body && !(init.body instanceof FormData)) {
    headers.set('Content-Type', 'application/json')
  }

  const resp = await fetch(path, { ...init, headers })
  if (resp.status === 401) {
    token.clear()
  }
  if (!resp.ok) {
    let detail = `请求失败（${resp.status}）`
    try {
      const body = await resp.json()
      if (typeof body.detail === 'string') detail = body.detail
    } catch {
      /* 忽略非 JSON 错误体 */
    }
    throw new ApiError(resp.status, detail)
  }
  if (resp.status === 204) return undefined as T
  return (await resp.json()) as T
}

export const api = {
  async login(identifier: string, password: string) {
    return request<{ access_token: string; user: User }>('/api/auth/login', {
      method: 'POST',
      body: JSON.stringify({ identifier, password })
    })
  },
  register: (username: string, password: string) =>
    request<{ access_token: string; user: User }>('/api/auth/register', {
      method: 'POST',
      body: JSON.stringify({ username, password })
    }),
  me: () => request<User>('/api/auth/me'),
  /** 换头像：服务端会裁成 512 正方形 JPEG */
  uploadAvatar: (file: File) => {
    const form = new FormData()
    form.append('file', file)
    return request<User>('/api/auth/me/avatar', { method: 'POST', body: form })
  },
  /** 删掉自定义头像，回到默认头像 */
  resetAvatar: () => request<void>('/api/auth/me/avatar', { method: 'DELETE' }),
  timeline: (cursor?: string | null, limit = 20, start?: string, end?: string) => {
    const params = new URLSearchParams({ limit: String(limit) })
    if (cursor) params.set('cursor', cursor)
    if (start) params.set('start', start)
    if (end) params.set('end', end)
    const key = `timeline:${params.toString()}`
    return cached(key, () => request<EntryPage>(`/api/entries?${params.toString()}`))
  },
  summary: () => cached('summary', () => request<MonthSummary[]>('/api/entries/summary')),
  mapPoints: () => cached('map', () => request<MapPoints>('/api/entries/map')),
  entry: (id: number) => request<Entry>(`/api/entries/${id}`),
  createEntry: (payload: Record<string, unknown>) =>
    request<Entry>('/api/entries', { method: 'POST', body: JSON.stringify(payload) }).then((entry) => {
      invalidateCache()
      return entry
    }),
  updateEntry: (id: number, payload: Record<string, unknown>) =>
    request<Entry>(`/api/entries/${id}`, { method: 'PATCH', body: JSON.stringify(payload) }),
  hideEntry: (id: number) =>
    request<Entry>(`/api/entries/${id}/hide`, { method: 'POST' }).then((entry) => {
      invalidateCache()
      return entry
    }),
  restoreEntry: (id: number) =>
    request<Entry>(`/api/entries/${id}/restore`, { method: 'POST' }).then((entry) => {
      invalidateCache()
      return entry
    }),
  deleteEntryWithPassword: (id: number, password: string) =>
    request<Entry>(`/api/entries/${id}/delete`, {
      method: 'POST',
      body: JSON.stringify({ password })
    }).then((entry) => {
      invalidateCache()
      return entry
    }),
  /** 坐标 -> 「宜阳小区 袁州区 宜春市 江西省」。解析不出来时 place_name 为 null。 */
  reverseGeo: (lat: number, lng: number) =>
    request<ReverseGeo>(`/api/geo/reverse?lat=${lat}&lng=${lng}`),
  /** 读照片 EXIF 里的拍摄地点（HEIC 只能走服务端） */
  photoLocation: (file: File) => {
    const form = new FormData()
    form.append('file', file)
    return request<PhotoLocation>('/api/geo/photo', { method: 'POST', body: form })
  },
  uploadMedia: (entryId: number, file: File) => {
    const form = new FormData()
    form.append('file', file)
    return request<Media>(`/api/entries/${entryId}/media`, { method: 'POST', body: form }).then(
      (media) => {
        invalidateCache()
        return media
      }
    )
  },
  /** 报告列表，按周期倒序。 */
  reports: (kind?: string) =>
    request<Report[]>(`/api/reports${kind ? `?kind=${kind}` : ''}`),
  /** 生成一份报告。没配 Key 时后端返回 503，detail 就是要显示的那句话。 */
  generateReport: (kind: string, force = false, includePhotos: boolean | null = null) =>
    request<Report>('/api/reports/generate', {
      method: 'POST',
      body: JSON.stringify({ kind, force, include_photos: includePhotos })
    }),
  deleteReport: (id: number) => request<void>(`/api/reports/${id}`, { method: 'DELETE' })
}

/** 后端时间是无时区的 UTC，配合 offset 还原成当地钟面时间。 */
export function localTime(iso: string, offsetMinutes: number): string {
  const utc = new Date(iso.endsWith('Z') ? iso : `${iso}Z`)
  const shifted = new Date(utc.getTime() + offsetMinutes * 60_000)
  const pad = (n: number) => String(n).padStart(2, '0')
  const y = shifted.getUTCFullYear()
  const m = pad(shifted.getUTCMonth() + 1)
  const d = pad(shifted.getUTCDate())
  const hh = pad(shifted.getUTCHours())
  const mm = pad(shifted.getUTCMinutes())
  return `${y}-${m}-${d} ${hh}:${mm}`
}

/** 拆成当地钟面的年月日时分，时间轴按天分组要用。 */
export interface LocalParts {
  year: number
  month: number
  day: number
  hour: number
  minute: number
  weekday: number
}

export function localParts(iso: string, offsetMinutes: number): LocalParts {
  const utc = new Date(iso.endsWith('Z') ? iso : `${iso}Z`)
  const shifted = new Date(utc.getTime() + offsetMinutes * 60_000)
  return {
    year: shifted.getUTCFullYear(),
    month: shifted.getUTCMonth() + 1,
    day: shifted.getUTCDate(),
    hour: shifted.getUTCHours(),
    minute: shifted.getUTCMinutes(),
    weekday: shifted.getUTCDay(),
  }
}

export function currentTzOffset(): number {
  return -new Date().getTimezoneOffset()
}

/** datetime-local 的值（当地钟面时间）-> ISO 字符串（不带时区，后端按 offset 处理） */
export function toLocalIso(value: string): string {
  return value.length === 16 ? `${value}:00` : value
}
