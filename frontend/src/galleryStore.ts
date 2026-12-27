/**
 * 图库的数据仓库（模块级单例）。
 *
 * 两个目的：
 * 1. 时间轴 / 记录详情已经加载过的照片，进图库时直接复用，不再问服务器要一遍；
 * 2. 图库自己加载过一次之后，短时间内再进来不会重复请求（数据和图片都还在）。
 */
import { reactive } from 'vue'

import { api, onCacheInvalidated, type Entry, type GalleryItem } from './api'

/** 「加载过一次就别再加载」的时间窗：5 分钟内再进图库直接用内存里的 */
const FRESH_MS = 5 * 60 * 1000

const byId = new Map<number, GalleryItem>()
let generation = 0

export const gallery = reactive({
  status: 'idle' as 'idle' | 'loading' | 'ready',
  total: 0,
  nextCursor: null as string | null,
  loadingMore: false,
  error: '',
  /** 每次数据变化 +1，视图靠它触发重算 */
  version: 0,
  loadedAt: 0
})

/** 后端给的是不带时区的 UTC 时间串，补个 Z 再解析，排序才准。 */
function stamp(iso: string): number {
  if (!iso) return 0
  const zoned = /(Z|[+-]\d{2}:?\d{2})$/.test(iso)
  const value = Date.parse(zoned ? iso : `${iso}Z`)
  return Number.isNaN(value) ? 0 : value
}

/**
 * 排序口径：按**记录时间**倒序，同一秒再按记录 id 倒序，同一条记录内按 sort 正序。
 * 不能用 media id 倒序——补录、导入或造数据时 id 顺序和时间顺序不一致，
 * 那样图库的分月会乱（同一个月出现两次、月份忽前忽后）。
 */
export function sortKey(a: GalleryItem, b: GalleryItem): number {
  const delta = stamp(b.entry_happened_at) - stamp(a.entry_happened_at)
  if (delta !== 0) return delta
  if (a.entry_id !== b.entry_id) return b.entry_id - a.entry_id
  if (a.sort !== b.sort) return a.sort - b.sort
  return b.id - a.id
}

function absorb(page: { items: GalleryItem[]; total: number; next_cursor: string | null }) {
  for (const item of page.items) byId.set(item.id, item)
  gallery.total = page.total
  gallery.nextCursor = page.next_cursor
  gallery.version += 1
}

/** 时间轴/详情页加载完就顺手把图塞进仓库，图库首屏直接用 */
export function seedFromEntries(entries: Entry[]): void {
  let changed = false
  for (const entry of entries) {
    for (const media of entry.media) {
      const text = (entry.content || '').replace(/\s+/g, ' ').trim()
      byId.set(media.id, {
        ...media,
        entry_id: entry.id,
        entry_happened_at: entry.happened_at,
        entry_tz_offset: entry.happened_tz_offset,
        place_name: entry.place_name,
        entry_excerpt: text.length > 80 ? `${text.slice(0, 80)}…` : text
      })
      changed = true
    }
  }
  if (changed) gallery.version += 1
}

/** 已知道的照片，新的在前（按记录时间，不按 id） */
export function galleryItems(): GalleryItem[] {
  return [...byId.values()].sort(sortKey)
}

export function galleryItem(id: number): GalleryItem | undefined {
  return byId.get(id)
}

/** 每条记录有几张图（网格右上角标数字用） */
export function photoCountByEntry(): Map<number, number> {
  const counts = new Map<number, number>()
  for (const id of byId.keys()) {
    const item = byId.get(id)
    if (!item) continue
    counts.set(item.entry_id, (counts.get(item.entry_id) ?? 0) + 1)
  }
  return counts
}

/** 首屏：已经加载过就直接返回，否则拉第一页 */
export async function ensureGallery(force = false): Promise<void> {
  if (gallery.status === 'loading') return
  const fresh = gallery.status === 'ready' && !force && Date.now() - gallery.loadedAt < FRESH_MS
  if (fresh) return
  const started = ++generation
  gallery.loadingMore = false
  gallery.status = 'loading'
  gallery.error = ''
  try {
    const page = await api.gallery(null)
    if (started !== generation) return
    byId.clear()
    absorb(page)
    gallery.status = 'ready'
    gallery.loadedAt = Date.now()
  } catch (err) {
    if (started !== generation) return
    gallery.error = err instanceof Error ? err.message : '图库加载失败'
    gallery.status = 'idle'
  }
}

export async function loadMoreGallery(): Promise<void> {
  if (gallery.status !== 'ready' || gallery.loadingMore || !gallery.nextCursor) return
  const started = generation
  gallery.error = ''
  gallery.loadingMore = true
  try {
    const page = await api.gallery(gallery.nextCursor)
    if (started !== generation) return
    absorb(page)
    gallery.loadedAt = Date.now()
  } catch (err) {
    if (started !== generation) return
    gallery.error = err instanceof Error ? err.message : '加载更多失败'
  } finally {
    if (started === generation) gallery.loadingMore = false
  }
}

/** 退出登录时清空，别把上一个账号的照片留在内存里 */
export function resetGallery(): void {
  generation++
  gallery.loadingMore = false
  byId.clear()
  gallery.status = 'idle'
  gallery.total = 0
  gallery.nextCursor = null
  gallery.loadedAt = 0
  gallery.error = ''
  gallery.version += 1
}

onCacheInvalidated(resetGallery)
