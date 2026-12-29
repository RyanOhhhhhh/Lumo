const TOKEN_KEY = 'liuguang.token'

// 当前页面只使用自己的登录凭据。别的标签页切换账号时，旧页面不能借用新凭据发请求。
let sessionToken = localStorage.getItem(TOKEN_KEY)
let ownerId: number | null = null
let onSessionEnd: (() => void) | undefined

/** 只在 /me 确认身份后挂载私有页面。旧版无归属的草稿等数据不自动认领。 */
export function userKey(name: string): string {
  if (ownerId === null) throw new Error('账号尚未确认')
  return `liuguang.user.${ownerId}.${name}`
}

export function watchSession(end: () => void): void {
  onSessionEnd = end
  const check = () => {
    if (sessionToken !== localStorage.getItem(TOKEN_KEY)) endSession()
  }
  window.addEventListener('storage', check)
  window.addEventListener('pageshow', check)
}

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
  /** 手动编辑过几次；0 表示一次都没改过 */
  edit_count: number
  /** 最后一次编辑时间（UTC），没改过是 null */
  last_edited_at: string | null
  status: 'normal' | 'hidden' | 'deleted'
  media: Media[]
}

export interface EntryPage {
  items: Entry[]
  next_cursor: string | null
  total: number
}

/** 图库里的一张图：图片本身 + 它属于哪条记录（点「查看这一条」跳回去）。 */
export interface GalleryItem extends Media {
  entry_id: number
  entry_happened_at: string
  entry_tz_offset: number
  place_name: string | null
  entry_excerpt: string
}

export interface Organization { id: number; pinned: boolean; starred: boolean; tags: string[] }
export interface AlbumItem { key: string; name: string; cover: boolean }
export interface AlbumChange { action: 'add' | 'remove' | 'cover' | 'rename' | 'delete'; name: string; key?: string; target?: string }

export interface GalleryPage {
  items: GalleryItem[]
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
  next_cursor?: string | null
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

export interface UserPrefs {
  /** 发布成功后回时间轴，还是留在记录页继续写 */
  compose_after_save: 'timeline' | 'stay'
  /** 进记录页时自动要一次定位 */
  compose_auto_location: boolean
  /** 选图后自动填照片的拍摄时间/地点 */
  compose_use_photo_exif: boolean
  /** 进时间轴默认展开：最新一月 / 全折叠 / 全展开 */
  timeline_default_open: 'latest' | 'none'
  /** 地图视野记多久：永久 / 本次会话 / 不记 */
  map_remember_view: 'persistent' | 'session' | 'off'
  /** 时间怎么显示：24 小时制 / 12 小时制 */
  time_format: '24h' | '12h'
  /** 时间轴日期下面标不标周几 */
  show_weekday: boolean
  /** 登录后先进哪个模块 */
  home_view: 'timeline' | 'map' | 'compose'
  /** 记录页自动存草稿 */
  compose_draft: boolean
  /** 报告语气：像朋友聊天 / 平实记录 */
  report_tone: 'warm' | 'plain'
  /** 报告篇幅：简短 / 详细 */
  report_length: 'short' | 'long'
  /** 生成报告时带上照片一起给模型看 */
  report_include_photos: boolean
  /** 报告结尾给一句轻建议 */
  report_advice: boolean
  /** 到点自动生成报告 */
  report_auto: boolean
  /** 自动生成在几点（本地时间，0-23） */
  report_auto_hour: number
  /** 自动生成在几分（0-59） */
  report_auto_minute: number
  /** 主题（整套配色：纸色、卡片、字色、强调色一起换；键名沿用 theme_accent 以兼容旧偏好） */
  theme_accent: 'clay' | 'cream' | 'matcha' | 'mist' | 'sakura' | 'klein' | 'film' | 'midnight'
  /** 界面缩放：紧凑 / 标准 / 宽松 */
  ui_scale: 'compact' | 'normal' | 'roomy'
  /** 减少动效（关掉页面过渡与地图动画） */
  reduce_motion: boolean
  /** 记录页的常用短语，点一下插进正文 */
  compose_templates: string[]
}

export interface SettingsStats {
  entry_count: number
  hidden_count: number
  media_count: number
  storage_bytes: number
  first_entry_at: string | null
  latest_entry_at: string | null
  first_entry_tz_offset: number
  latest_entry_tz_offset: number
  account_created_at: string
  report_count: number
}

/** 某一类报告的历史统计（日/周/月/年）。 */
export interface ReportKindStat {
  kind: 'daily' | 'weekly' | 'monthly' | 'yearly'
  runs: number
  done: number
  failed: number
  tokens_in: number
  tokens_out: number
  last_at: string | null
}

/** 报告生成流水统计：次数、被替换次数、token 用量。 */
export interface ReportStats {
  total_runs: number
  replaced_runs: number
  tokens_in: number
  tokens_out: number
  first_at: string | null
  last_at: string | null
  by_kind: ReportKindStat[]
}

/** 后端健康检查：顺带拿到线上跑的版本，用来跟前端对一下是不是同一版。 */
export interface HealthInfo {
  status: string
  app?: string
  version?: string
}

/** 一段时间的 AI 回顾。 */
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
  visible_entry_count?: number | null
}

/**
 * 同一次登录中跨页面复用，写入记录或登录状态变化时失效。
 * 手机上每次回到时间轴都重拉接口 + 重下图片，是最费流量的行为。
 */
const cache = new Map<string, { at: number; data: unknown }>()
const CACHE_TTL_MS = 120_000
let revision = 0
const cacheListeners = new Set<() => void>()

export function onCacheInvalidated(listener: () => void) {
  cacheListeners.add(listener)
  return () => cacheListeners.delete(listener)
}

function invalidateCache(): void {
  revision++
  cache.clear()
  for (const listener of cacheListeners) listener()
}

async function readEntries<T>(pending: Promise<T>): Promise<T> {
  const started = revision
  const data = await pending
  if (started !== revision) throw new ApiError(0, '记录有变化，请刷新后重试')
  return data
}

async function cached<T>(key: string, loader: () => Promise<T>, force = false): Promise<T> {
  const current = sessionToken
  assertCurrent(current)
  const hit = cache.get(key)
  const now = Date.now()
  if (!force && hit && now - hit.at < CACHE_TTL_MS) return hit.data as T
  const started = revision
  const data = await loader()
  assertCurrent(current)
  if (started !== revision) throw new ApiError(0, '记录有变化，请刷新后重试')
  cache.set(key, { at: now, data })
  return data
}

function endSession() {
  invalidateCache()
  sessionToken = null
  const end = onSessionEnd
  onSessionEnd = undefined
  end?.()
  ownerId = null
}

function assertCurrent(current: string | null) {
  if (current !== sessionToken || current !== localStorage.getItem(TOKEN_KEY)) {
    throw new ApiError(401, '账号已切换，请重新打开页面')
  }
}

export const token = {
  get: () => sessionToken,
  set(value: string) {
    assertCurrent(sessionToken)
    localStorage.setItem(TOKEN_KEY, value)
    invalidateCache()
    ownerId = null
    sessionToken = value
  },
  clear() {
    if (sessionToken === localStorage.getItem(TOKEN_KEY)) localStorage.removeItem(TOKEN_KEY)
    endSession()
  }
}

export class ApiError extends Error {
  status: number
  constructor(status: number, message: string) {
    super(message)
    this.status = status
  }
}

/**
 * 卡住的请求必须有个头：没有超时的 fetch 在手机上会一直转圈，
 * 用户只看到「请稍候…」永远不结束，也不知道是网断了还是密码错了。
 */
const REQUEST_TIMEOUT_MS = 15_000
const UPLOAD_TIMEOUT_MS = 120_000

async function request<T>(path: string, init: RequestInit = {}, timeoutMs?: number): Promise<T> {
  const headers = new Headers(init.headers)
  const current = token.get()
  assertCurrent(current)
  if (current) headers.set('Authorization', `Bearer ${current}`)
  if (init.body && !(init.body instanceof FormData)) {
    headers.set('Content-Type', 'application/json')
  }

  const limit = timeoutMs ?? (init.body instanceof FormData ? UPLOAD_TIMEOUT_MS : REQUEST_TIMEOUT_MS)
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), limit)
  let resp: Response
  try {
    resp = await fetch(path, { ...init, headers, signal: controller.signal })
  } catch (err) {
    if (controller.signal.aborted) {
      throw new ApiError(0, `网络没有回应（等了 ${Math.round(limit / 1000)} 秒）。检查一下网络，再试一次。`)
    }
    throw err
  } finally {
    clearTimeout(timer)
  }
  assertCurrent(current)
  if (resp.status === 401 && current) {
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
  const result = await resp.json()
  assertCurrent(current)
  return result as T
}

export const api = {
  registration: () => request<{ enabled: boolean }>('/api/auth/registration', { cache: 'no-store' }),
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
  async me() {
    const user = await request<User>('/api/auth/me')
    ownerId = user.id
    return user
  },
  /** 换头像：服务端会裁成 512 正方形 JPEG */
  uploadAvatar: (file: File) => {
    const form = new FormData()
    form.append('file', file)
    return request<User>('/api/auth/me/avatar', { method: 'POST', body: form })
  },
  /** 删掉自定义头像，回到默认头像 */
  resetAvatar: () => request<void>('/api/auth/me/avatar', { method: 'DELETE' }),
  journalHead: async () => {
    const result = await request<{ cursor: string }>('/api/entries/delta', {
      method: 'POST', body: '{}'
    })
    return result.cursor
  },
  refreshJournal: invalidateCache,
  timeline: (cursor?: string | null, limit = 20, start?: string, end?: string, month?: string) => {
    const params = new URLSearchParams({ limit: String(limit) })
    if (cursor) params.set('cursor', cursor)
    if (month) params.set('local_month', month)
    if (start) params.set('start', start)
    if (end) params.set('end', end)
    const key = `timeline:${params.toString()}`
    return cached(key, () => request<EntryPage>(`/api/entries?${params.toString()}`))
  },
  summary: () => cached('summary', () => request<MonthSummary[]>('/api/entries/summary')),
  /** 图库：按图片 id 倒序分页，一页一页往后翻 */
  organize: (changes: (Partial<Organization> & { id: number })[] = []) =>
    request<{ items: Organization[] }>('/api/entries/organize', { method: 'POST', body: JSON.stringify({ changes }) }),
  albums: (changes: AlbumChange[] = []) =>
    request<{ items: AlbumItem[] }>('/api/media/albums', { method: 'POST', body: JSON.stringify({ changes }) }),
  favorites: (changes: { entry: number; photo: number; saved: boolean }[] = []) =>
    request<{ favorites: string[] }>('/api/media/favorites', { method: 'POST', body: JSON.stringify({ changes }) }),
  gallery: (cursor?: string | null, limit = 90) => {
    const params = new URLSearchParams({ limit: String(limit) })
    if (cursor) params.set('cursor', cursor)
    return request<GalleryPage>(`/api/media?${params.toString()}`)
  },
  mapPoints: (force = false) => cached('map', async () => {
    const page = await request<MapPoints>('/api/entries/map')
    const seen = new Set<string>()
    while (page.next_cursor) {
      if (seen.has(page.next_cursor)) throw new Error('地图分页异常，请重新刷新')
      seen.add(page.next_cursor)
      const next = await request<MapPoints>('/api/entries/map?cursor=' + encodeURIComponent(page.next_cursor))
      page.items.push(...next.items)
      page.total = page.items.length
      page.next_cursor = next.next_cursor
    }
    return page
  }, force),
  entry: (id: number) => readEntries(request<Entry>(`/api/entries/${id}`)),
  createEntry: (payload: Record<string, unknown>, key?: string) =>
    request<Entry>('/api/entries', {
      method: 'POST', body: JSON.stringify(payload),
      headers: key ? { 'Idempotency-Key': key } : undefined
    }).then((entry) => {
      invalidateCache()
      return entry
    }),
  hidden: (cursor?: string | null) => request<EntryPage>('/api/entries/hidden' + (cursor ? '?cursor=' + encodeURIComponent(cursor) : '')),
  updateEntry: (id: number, payload: Record<string, unknown>) =>
    request<Entry>(`/api/entries/${id}`, { method: 'PATCH', body: JSON.stringify(payload) }).then((entry) => {
      invalidateCache()
      return entry
    }),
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
  uploadMedia: (entryId: number, file: File, key?: string, photoLocation = true) => {
    const form = new FormData()
    form.append('file', file)
    return request<Media>(`/api/entries/${entryId}/media`, {
      method: 'POST', body: form,
      headers: { 'Use-Photo-Location': String(photoLocation), ...(key ? { 'Idempotency-Key': key } : {}) }
    }).then(
      (media) => {
        invalidateCache()
        return media
      }
    )
  },
  /** 从记录里删掉一张图：服务器上的三份文件一起删，NAS 下次同步时会跟着删 */
  deleteMedia: (entryId: number, mediaId: number) =>
    request<void>(`/api/entries/${entryId}/media/${mediaId}`, { method: 'DELETE' }).then(
      () => {
        invalidateCache()
      }
    ),
  /** 报告列表，按周期倒序。 */
  reports: (kind: Report['kind'], beforeId?: number, scope: 'current' | 'archive' = 'current') => {
    const query = new URLSearchParams({ kind, limit: beforeId == null ? '1' : '9', scope })
    if (beforeId != null) query.set('before_id', String(beforeId))
    return request<Report[]>('/api/reports?' + query)
  },
  /** 生成一份报告。没配 Key 时后端返回 503，detail 就是要显示的那句话。
   *  anchor 传 YYYY-MM-DD 表示生成那一天的所在周期；不传就是现在所在的周期。 */
  generateReport: (
    kind: string,
    force = false,
    includePhotos: boolean | null = null,
    anchor?: string
  ) =>
    request<Report>('/api/reports/generate', {
      method: 'POST',
      body: JSON.stringify({
        kind,
        force,
        include_photos: includePhotos,
        anchor: anchor ?? null
      })
    }, 135_000), // 后端默认等待模型 120 秒，留出传输时间。
  deleteReport: (id: number) => request<void>(`/api/reports/${id}`, { method: 'DELETE' }),

  /** 设置：读全部偏好 */
  prefs: () => request<UserPrefs>('/api/settings'),
  /** 设置：只改传进来的项，返回改完后的全量 */
  updatePrefs: (patch: Partial<UserPrefs>) =>
    request<UserPrefs>('/api/settings', { method: 'PATCH', body: JSON.stringify(patch) }),
  /** 设置页的「我的数据」 */
  settingsStats: () => request<SettingsStats>('/api/settings/stats'),
  /** 设置页的报告统计：次数、被替换次数、token 用量（含已被覆盖的旧报告） */
  reportStats: () => request<ReportStats>('/api/settings/report-stats'),
  /** 后端健康检查，顺带拿到线上版本号（设置 → 系统 里显示） */
  health: () => request<HealthInfo>('/api/health'),
  /** 导出全部记录（json = 给程序用，md = 给自己看） */
  exportAll: async (format: 'json' | 'md', signal: AbortSignal, progress: (size: number) => void, writer?: FileSystemWritableFileStream) => {
    const headers = new Headers()
    const current = token.get()
    assertCurrent(current)
    if (current) headers.set('Authorization', `Bearer ${current}`)
    const resp = await fetch(`/api/settings/export?format=${format}`, { headers, signal })
    assertCurrent(current)
    if (resp.status === 401 && current) token.clear()
    if (!resp.ok) throw new ApiError(resp.status, '导出失败，稍后再试')
    const reader = resp.body?.getReader()
    if (!reader) throw new Error('浏览器无法读取导出内容')
    const chunks: BlobPart[] = []
    let size = 0
    try {
      for (;;) {
        const { done, value } = await reader.read()
        assertCurrent(current)
        if (done) break
        if (writer) await writer.write(value)
        else chunks.push(value)
        size += value.byteLength
        progress(size)
      }
      assertCurrent(current)
      return writer ? null : new Blob(chunks, { type: resp.headers.get('Content-Type') || 'application/octet-stream' })
    } finally {
      reader.releaseLock()
    }
  },
  /** 改昵称（账号名不可改） */
  updateMe: (nickname: string) =>
    request<User>('/api/auth/me', { method: 'PATCH', body: JSON.stringify({ nickname }) }),
  /** 改密码：旧密码校验不过会 400 */
  changePassword: (oldPassword: string, newPassword: string) =>
    request<void>('/api/auth/me/password', {
      method: 'POST',
      body: JSON.stringify({ old_password: oldPassword, new_password: newPassword })
    })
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
