/**
 * 管理后台的独立客户端。
 *
 * 跟用户侧的 `api.ts` 分开两个原因：
 * 1. token 存另一个 key（`liuguang.admin.token`），后台登录不会挤掉用户会话；
 * 2. 后台接口全在 `/api/admin/*` 下面，且每个都要求 `role=admin`。
 */

const TOKEN_KEY = 'liuguang.admin.token'

export const adminToken = {
  get: () => localStorage.getItem(TOKEN_KEY),
  set: (value: string) => localStorage.setItem(TOKEN_KEY, value),
  clear: () => localStorage.removeItem(TOKEN_KEY)
}

export class AdminError extends Error {
  status: number
  constructor(status: number, message: string) {
    super(message)
    this.status = status
  }
}

async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers)
  const current = adminToken.get()
  if (current) headers.set('Authorization', `Bearer ${current}`)
  if (init.body && !(init.body instanceof FormData)) {
    headers.set('Content-Type', 'application/json')
  }

  const resp = await fetch(path, { ...init, headers })
  if (resp.status === 401) adminToken.clear()
  if (!resp.ok) {
    let detail = `请求失败（${resp.status}）`
    try {
      const body = await resp.json()
      if (typeof body.detail === 'string') detail = body.detail
    } catch {
      /* 忽略非 JSON 错误体 */
    }
    throw new AdminError(resp.status, detail)
  }
  if (resp.status === 204) return undefined as T
  return (await resp.json()) as T
}

export interface AdminMe {
  id: number
  username: string | null
  email: string
  nickname: string
  role: string
  is_active: boolean
  created_at: string
  avatar_url: string | null
}

export interface AdminUserRow extends AdminMe {
  entry_count: number
  hidden_count: number
  media_count: number
  bytes: number
  last_entry_at: string | null
}

export interface AdminUserPage {
  items: AdminUserRow[]
  total: number
}

export type EntryState = 'normal' | 'hidden' | 'deleted'

export interface AdminEntryRow {
  id: number
  user_id: number
  username: string | null
  nickname: string
  happened_at: string
  happened_tz_offset: number
  place_name: string | null
  content: string
  status: EntryState
  media_count: number
  thumb_url: string | null
  created_at: string
}

export interface AdminEntryPage {
  items: AdminEntryRow[]
  total: number
  page: number
  size: number
}

export interface AdminMediaRow {
  id: number
  user_id: number
  username: string | null
  entry_id: number
  mime: string
  byte_size: number
  width: number
  height: number
  created_at: string
  thumb_url: string
  display_url: string
  entry_happened_at: string | null
  entry_tz_offset: number
  place_name: string | null
  entry_status: EntryState
}

export interface AdminMediaPage {
  items: AdminMediaRow[]
  total: number
  bytes_total: number
  page: number
  size: number
}

export interface AdminReportRow {
  id: number
  user_id: number
  username: string | null
  kind: 'daily' | 'weekly' | 'monthly' | 'yearly'
  period_start: string
  period_end: string
  status: string
  model: string
  tokens_in: number
  tokens_out: number
  updated_at: string
  excerpt: string
}

export interface AdminReportPage {
  items: AdminReportRow[]
  total: number
  page: number
  size: number
}

export interface AdminDayCount {
  day: string
  entries: number
  media: number
}

export interface AdminOverview {
  users_total: number
  users_active: number
  entries_total: number
  entries_hidden: number
  entries_deleted: number
  media_total: number
  media_bytes: number
  reports_total: number
  runs_total: number
  tokens_in: number
  tokens_out: number
  recent: AdminDayCount[]
}

export interface AdminTableRow {
  name: string
  rows: number
}

export interface AdminChecks {
  runtime?: { started: number; requests: number; failures: number; slow_requests: number;
    queries: number; slow_queries: number; db_errors: number } | null
  registration_open: boolean
  registration_locked: boolean
  disk_free: number
  disk_total: number
  warnings: string[]
  host: {
    checked_at: number
    last_outage: number | null
    unhealthy_ports: number[]
    cert_end: number | null
    last_sync: number | null
    recycle_installed: boolean | null
    timer_active: boolean | null
    sync_failed: boolean
    prune_warning: boolean
  } | null
}

export interface AdminSystem {
  app_version: string
  python: string
  platform: string
  db_path: string
  db_bytes: number
  media_dir: string
  media_files: number
  media_bytes: number
  tables: AdminTableRow[]
  started_at: string | null
  uptime_seconds: number
  report_enabled: boolean
  scheduler_enabled: boolean
}

export interface RestoreSnapshot {
  local_snapshot?: boolean
  /** 快照库的绝对路径 */
  path: string
  /** 文件名，给按钮显示用 */
  name: string
  /** 文件大小（字节） */
  bytes: number
  /** 修改时间（unix 秒） */
  modified_at: number
  /** 同目录下猜到的照片目录，没猜到是空串 */
  media_dir: string
}

export interface RestoreSources {
  /** 服务端配置的备份根目录（`RESTORE_DIRS`），可能为空 */
  roots: string[]
  /** 扫到的快照库文件 */
  files: RestoreSnapshot[]
  current_db: string
  current_media: string
}

export interface RestoreUserRow {
  id: number
  username: string | null
  nickname: string
  entry_count: number
  first_at: string | null
  last_at: string | null
}

export interface RestorePreviewEntry {
  id: number
  username: string | null
  happened_at: string
  content: string
  place_name: string | null
  mood: string | null
  deleted: boolean
  media: { id: number; sort: number; exists: boolean }[]
}

export interface RestoreSummary {
  session_id: string
  db_path: string
  media_dir: string
  counts: { users: number; entries: number; media: number; reports: number }
  media_files: { found: number; missing: number }
  users: RestoreUserRow[]
  preview: RestorePreviewEntry[]
  elapsed_ms: number
}

export interface RestoreImportResult {
  mode: string
  created_users: number
  merged_users: number
  imported_entries: number
  skipped_entries: number
  copied_media: number
  missing_media: number
  failed_media: string[]
  imported_reports: number
  elapsed_ms: number
}

export const adminApi = {  /** 用普通登录接口拿 token，然后必须过 /api/auth/me 的 role 检查 */
  async login(identifier: string, password: string) {
    const resp = await request<{ access_token: string; user: AdminMe }>('/api/auth/login', {
      method: 'POST',
      body: JSON.stringify({ identifier, password })
    })
    if (resp.user.role !== 'admin') {
      throw new AdminError(403, '这个账号不是管理员，不能进管理后台')
    }
    adminToken.set(resp.access_token)
    return resp.user
  },
  me: () => request<AdminMe>('/api/auth/me'),
  logout: () => adminToken.clear(),

  overview: () => request<AdminOverview>('/api/admin/overview'),

  users: (params: { q?: string; page?: number; size?: number } = {}) => {
    const search = new URLSearchParams()
    if (params.q) search.set('q', params.q)
    search.set('page', String(params.page ?? 1))
    search.set('size', String(params.size ?? 20))
    return request<AdminUserPage>(`/api/admin/users/page?${search.toString()}`)
  },
  createUser: (payload: {
    username: string
    email: string
    password: string
    nickname?: string
    role?: string
  }) =>
    request<AdminMe>('/api/admin/users', { method: 'POST', body: JSON.stringify(payload) }),
  patchUser: (id: number, payload: { nickname?: string; role?: string; is_active?: boolean }) =>
    request<AdminMe>(`/api/admin/users/${id}`, {
      method: 'PATCH',
      body: JSON.stringify(payload)
    }),
  resetPassword: (id: number, newPassword: string) =>
    request<void>(`/api/admin/users/${id}/password`, {
      method: 'POST',
      body: JSON.stringify({ new_password: newPassword })
    }),

  entries: (params: {
    user_id?: number | null
    q?: string
    state?: 'normal' | 'hidden' | 'deleted' | 'all'
    start?: string
    end?: string
    page?: number
    size?: number
  } = {}) => {
    const search = new URLSearchParams()
    if (params.user_id) search.set('user_id', String(params.user_id))
    if (params.q) search.set('q', params.q)
    search.set('state', params.state ?? 'all')
    if (params.start) search.set('start', params.start)
    if (params.end) search.set('end', params.end)
    search.set('page', String(params.page ?? 1))
    search.set('size', String(params.size ?? 30))
    return request<AdminEntryPage>(`/api/admin/entries?${search.toString()}`)
  },
  patchEntry: (id: number, payload: { hidden?: boolean; deleted?: boolean }) =>
    request<AdminEntryRow>(`/api/admin/entries/${id}`, {
      method: 'PATCH',
      body: JSON.stringify(payload)
    }),
  deleteEntry: (id: number) =>
    request<void>(`/api/admin/entries/${id}`, { method: 'DELETE' }),

  media: (params: {
    user_id?: number | null
    start?: string
    end?: string
    page?: number
    size?: number
  } = {}) => {
    const search = new URLSearchParams()
    if (params.user_id) search.set('user_id', String(params.user_id))
    if (params.start) search.set('start', params.start)
    if (params.end) search.set('end', params.end)
    search.set('page', String(params.page ?? 1))
    search.set('size', String(params.size ?? 40))
    return request<AdminMediaPage>(`/api/admin/media?${search.toString()}`)
  },
  deleteMedia: (id: number) => request<void>(`/api/admin/media/${id}`, { method: 'DELETE' }),

  reports: (params: {
    user_id?: number | null
    kind?: string
    start?: string
    end?: string
    page?: number
    size?: number
  } = {}) => {
    const search = new URLSearchParams()
    if (params.user_id) search.set('user_id', String(params.user_id))
    if (params.kind) search.set('kind', params.kind)
    if (params.start) search.set('start', params.start)
    if (params.end) search.set('end', params.end)
    search.set('page', String(params.page ?? 1))
    search.set('size', String(params.size ?? 30))
    return request<AdminReportPage>(`/api/admin/reports?${search.toString()}`)
  },
  deleteReport: (id: number) => request<void>(`/api/admin/reports/${id}`, { method: 'DELETE' }),

  system: () => request<AdminSystem>('/api/admin/system'),
  checks: () => request<AdminChecks>('/api/admin/checks', { cache: 'no-store' }),
  setRegistration: (enabled: boolean) =>
    request<{ enabled: boolean }>('/api/admin/registration', {
      method: 'PATCH', body: JSON.stringify({ enabled })
    }),

  /** 备份恢复：可选的备份路径（服务端 RESTORE_DIRS 扫出来的） */
  restoreSources: () => request<RestoreSources>('/api/admin/restore/sources'),
  /** 只读打开备份库，数一遍、列预览，不改当前库 */
  restoreScan: (dbPath: string, mediaDir: string) =>
    request<RestoreSummary>('/api/admin/restore/scan', {
      method: 'POST',
      body: JSON.stringify({ db_path: dbPath, media_dir: mediaDir })
    }),
  restoreImport: (payload: {
    session_id: string
    db_path: string
    media_dir: string
    mode: 'merge' | 'replace'
    force?: boolean
    confirm?: string
  }) =>
    request<RestoreImportResult>('/api/admin/restore/import', {
      method: 'POST',
      body: JSON.stringify(payload)
    })
}

/**
 * 预览图要带 Authorization，`<img src>` 带不了请求头。
 * 取回来转成 blob URL，调用方负责在卸载时 revoke。
 */
export async function adminPreviewBlob(sessionId: string, mediaId: number): Promise<string> {
  const headers = new Headers()
  const current = adminToken.get()
  if (current) headers.set('Authorization', `Bearer ${current}`)
  const resp = await fetch(`/api/admin/restore/preview/${sessionId}/${mediaId}`, { headers })
  if (!resp.ok) throw new AdminError(resp.status, `预览失败（${resp.status}）`)
  return URL.createObjectURL(await resp.blob())
}

/** 字节数 -> 「29.6 MB」 */
export function formatBytes(bytes: number): string {
  if (!bytes) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB']
  let value = bytes
  let unit = 0
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024
    unit += 1
  }
  return `${value.toFixed(unit === 0 ? 0 : 1)} ${units[unit]}`
}

/** 秒 -> 「3 天 4 小时」 */
export function formatUptime(seconds: number): string {
  if (seconds < 60) return `${seconds} 秒`
  const minutes = Math.floor(seconds / 60)
  if (minutes < 60) return `${minutes} 分钟`
  const hours = Math.floor(minutes / 60)
  if (hours < 24) return `${hours} 小时 ${minutes % 60} 分`
  return `${Math.floor(hours / 24)} 天 ${hours % 24} 小时`
}
