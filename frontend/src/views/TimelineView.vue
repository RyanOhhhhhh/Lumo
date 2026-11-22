<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api, localParts, type Entry, type MonthSummary } from '../api'

const router = useRouter()

/** 首屏只拿「每个月几条 + 一张封面」，正文按需加载 */
const summary = ref<MonthSummary[]>([])
const error = ref('')

/** 已展开的月份（"2026-11"），记在 localStorage 里，下次进来还是开着的 */
const OPEN_STORE = 'liuguang.timeline.open'
const expanded = ref<Set<string>>(new Set())

/** 每个月份已加载的记录与游标 */
const monthEntries = ref<Record<string, Entry[]>>({})
const monthCursor = ref<Record<string, string | null>>({})
const monthLoading = ref<Record<string, boolean>>({})

interface DayGroup {
  key: string
  ts: number
  year: number
  month: number
  day: number
  weekday: number
  items: Entry[]
}

const WEEKDAYS = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']

const today = (() => {
  const now = new Date()
  return { year: now.getFullYear(), month: now.getMonth() + 1, day: now.getDate() }
})()

const total = computed(() => summary.value.reduce((sum, item) => sum + item.count, 0))

interface YearBlock {
  year: number
  count: number
  months: MonthSummary[]
}

const years = computed<YearBlock[]>(() => {
  const bucket = new Map<number, YearBlock>()
  for (const item of summary.value) {
    const block = bucket.get(item.year) ?? { year: item.year, count: 0, months: [] }
    block.count += item.count
    block.months.push(item)
    bucket.set(item.year, block)
  }
  return [...bucket.values()]
})

function monthKey(item: { year: number; month: number }): string {
  return `${item.year}-${String(item.month).padStart(2, '0')}`
}

function isOpen(key: string): boolean {
  return expanded.value.has(key)
}

function isLoading(key: string): boolean {
  return Boolean(monthLoading.value[key])
}

function cursorOf(key: string): string | null {
  return monthCursor.value[key] ?? null
}

function saveOpen() {
  try {
    localStorage.setItem(OPEN_STORE, JSON.stringify([...expanded.value]))
  } catch {
    /* 隐身模式下会抛，忽略 */
  }
}

/** 某个月已加载的记录按当地日期分组 */
function dayGroups(key: string): DayGroup[] {
  const out: DayGroup[] = []
  for (const entry of monthEntries.value[key] ?? []) {
    const at = localParts(entry.happened_at, entry.happened_tz_offset)
    const dayKey = `${at.year}-${String(at.month).padStart(2, '0')}-${String(at.day).padStart(2, '0')}`
    const prev = out[out.length - 1]
    if (!prev || prev.key !== dayKey) {
      out.push({
        key: dayKey,
        ts: new Date(at.year, at.month - 1, at.day).getTime(),
        year: at.year,
        month: at.month,
        day: at.day,
        weekday: at.weekday,
        items: [],
      })
    }
    out[out.length - 1].items.push(entry)
  }
  return out
}

function latestLabel(item: MonthSummary): string {
  const at = localParts(item.latest_at, item.latest_tz_offset)
  return `最近 ${at.month} 月 ${at.day} 日`
}

function dayTone(group: DayGroup): string {
  if (group.year === today.year && group.month === today.month && group.day === today.day) {
    return '今天'
  }
  return WEEKDAYS[group.weekday]
}

function timeOf(entry: Entry): string {
  const at = localParts(entry.happened_at, entry.happened_tz_offset)
  return `${String(at.hour).padStart(2, '0')}:${String(at.minute).padStart(2, '0')}`
}

async function loadSummary() {
  error.value = ''
  try {
    summary.value = await api.summary()
    restoreOpen()
    await Promise.all([...expanded.value].map((key) => loadMonth(key)))
  } catch (err) {
    error.value = err instanceof Error ? err.message : '加载失败'
  }
}

/** 首屏只开一个月：上次开着的优先，否则开最新的那个月 */
function restoreOpen() {
  const available = new Set(summary.value.map(monthKey))
  try {
    const raw = localStorage.getItem(OPEN_STORE)
    const saved = raw ? (JSON.parse(raw) as string[]) : []
    const keep = saved.filter((key) => available.has(key))
    if (keep.length) {
      expanded.value = new Set(keep)
      return
    }
  } catch {
    /* 坏数据就当没有 */
  }
  const newest = summary.value[0]
  expanded.value = new Set(newest ? [monthKey(newest)] : [])
  saveOpen()
}

async function loadMonth(key: string, more = false) {
  if (monthLoading.value[key]) return
  if (!more && monthEntries.value[key]) return
  const [year, month] = key.split('-').map(Number)
  const start = new Date(year, month - 1, 1)
  const end = new Date(year, month, 1)
  monthLoading.value = { ...monthLoading.value, [key]: true }
  try {
    const page = await api.timeline(
      more ? monthCursor.value[key] : null,
      12,
      start.toISOString(),
      end.toISOString()
    )
    const prev = more ? monthEntries.value[key] ?? [] : []
    monthEntries.value = { ...monthEntries.value, [key]: [...prev, ...page.items] }
    monthCursor.value = { ...monthCursor.value, [key]: page.next_cursor }
  } catch (err) {
    error.value = err instanceof Error ? err.message : '加载失败'
  } finally {
    monthLoading.value = { ...monthLoading.value, [key]: false }
  }
}

async function toggleMonth(item: MonthSummary) {
  const key = monthKey(item)
  const next = new Set(expanded.value)
  if (next.has(key)) {
    next.delete(key)
  } else {
    next.add(key)
  }
  expanded.value = next
  saveOpen()
  if (next.has(key)) await loadMonth(key)
  requestAnimationFrame(() => measure())
  window.setTimeout(measure, 260)
}

async function loadMore(item: MonthSummary) {
  await loadMonth(monthKey(item), true)
  requestAnimationFrame(() => measure())
}

function open(id: number) {
  router.push({ name: 'entry', params: { id } })
}

/* ---------- 右侧日期导轨：月份固定刻度 + 展开月份里的每天 ---------- */

interface Anchor {
  key: string
  kind: 'month' | 'day'
  ts: number
  year: number
  month: number
  day: number
  label: string
  count: number
  top: number
  height: number
}

const feedRef = ref<HTMLElement | null>(null)
const anchors = ref<Anchor[]>([])
const viewTop = ref(0)
const viewHeight = ref(12)
const activeKey = ref('')
const railReady = ref(false)

let scroller: HTMLElement | Window = window

function findScroller(): HTMLElement | Window {
  let node = feedRef.value?.parentElement ?? null
  while (node) {
    const style = getComputedStyle(node)
    if (/(auto|scroll)/.test(style.overflowY) && node.scrollHeight > node.clientHeight + 4) {
      return node
    }
    node = node.parentElement
  }
  return window
}

function scrollPosition(): number {
  return scroller === window ? window.scrollY : (scroller as HTMLElement).scrollTop
}

function viewportSize(): number {
  return scroller === window ? window.innerHeight : (scroller as HTMLElement).clientHeight
}

function scrollToY(top: number) {
  const options: ScrollToOptions = { top, behavior: 'smooth' }
  if (scroller === window) window.scrollTo(options)
  else (scroller as HTMLElement).scrollTo(options)
}

function offsetInScroller(el: HTMLElement): number {
  const rect = el.getBoundingClientRect()
  if (scroller === window) return rect.top + window.scrollY
  const host = scroller as HTMLElement
  return rect.top - host.getBoundingClientRect().top + host.scrollTop
}

const timeSpan = computed(() => {
  const list = anchors.value
  if (list.length < 2) return 1
  return Math.max(list[0].ts - list[list.length - 1].ts, 1)
})

function percentOf(ts: number): number {
  const list = anchors.value
  if (!list.length) return 0
  return ((list[0].ts - ts) / timeSpan.value) * 100
}

function measure() {
  scroller = findScroller()
  const list: Anchor[] = []

  document.querySelectorAll<HTMLElement>('.month-card[data-key]').forEach((el) => {
    const key = el.dataset.key ?? ''
    const [year, month] = key.split('-').map(Number)
    list.push({
      key,
      kind: 'month',
      ts: new Date(year, month - 1, 1).getTime(),
      year,
      month,
      day: 1,
      label: `${month} 月`,
      count: 1,
      top: offsetInScroller(el),
      height: el.offsetHeight,
    })
  })

  document.querySelectorAll<HTMLElement>('.day[data-key]').forEach((el) => {
    const key = el.dataset.key ?? ''
    const ts = Number(el.dataset.ts ?? 0)
    const date = new Date(ts)
    const items = Number(el.dataset.count ?? 1)
    list.push({
      key,
      kind: 'day',
      ts,
      year: date.getFullYear(),
      month: date.getMonth() + 1,
      day: date.getDate(),
      label: `${date.getMonth() + 1} 月 ${date.getDate()} 日`,
      count: items,
      top: offsetInScroller(el),
      height: el.offsetHeight,
    })
  })

  list.sort((a, b) => b.ts - a.ts)
  anchors.value = list
  railReady.value = list.length > 1
  updateView()
}

/** 像素 → 时间：在相邻两个锚点之间线性插值 */
function tsAt(y: number): number {
  const list = [...anchors.value].sort((a, b) => a.top - b.top)
  if (!list.length) return Date.now()
  if (y <= list[0].top) return list[0].ts
  const last = list[list.length - 1]
  if (y >= last.top + last.height) return last.ts
  for (let i = 0; i < list.length - 1; i += 1) {
    const from = list[i]
    const to = list[i + 1]
    if (y >= from.top && y <= to.top) {
      const span = to.top - from.top
      const t = span <= 0 ? 0 : (y - from.top) / span
      return from.ts + (to.ts - from.ts) * t
    }
  }
  return last.ts
}

let rafPending = false
function updateView() {
  if (rafPending) return
  rafPending = true
  requestAnimationFrame(() => {
    rafPending = false
    const top = scrollPosition()
    const height = viewportSize()
    const topPct = percentOf(tsAt(top))
    const bottomPct = percentOf(tsAt(top + height))
    viewTop.value = Math.min(Math.max(topPct, 0), 98)
    viewHeight.value = Math.min(Math.max(bottomPct - topPct, 3), 100 - viewTop.value)

    let near = anchors.value[0]
    for (const item of anchors.value) {
      if (item.top <= top + 160) near = item
    }
    activeKey.value = near?.key ?? ''
  })
}

function elementOf(key: string): HTMLElement | null {
  return document.querySelector<HTMLElement>(`[data-key="${key}"]`)
}

function jumpTo(key: string) {
  const el = elementOf(key)
  if (!el) return
  scrollToY(Math.max(offsetInScroller(el) - 70, 0))
}

function onRailPointerDown(event: PointerEvent) {
  const el = event.currentTarget as HTMLElement
  const rect = el.getBoundingClientRect()
  const ratio = Math.min(Math.max((event.clientY - rect.top) / rect.height, 0), 1)
  const target = tsAt(scrollPosition() + viewportSize() * ratio)
  let best = anchors.value[0]
  let gap = Number.POSITIVE_INFINITY
  for (const item of anchors.value) {
    const d = Math.abs(item.ts - target)
    if (d < gap) {
      gap = d
      best = item
    }
  }
  if (best) jumpTo(best.key)
}

const jumpDate = ref('')
const dateInput = ref<HTMLInputElement | null>(null)

function showPicker() {
  const el = dateInput.value
  if (!el) return
  if (typeof el.showPicker === 'function') el.showPicker()
  else el.focus()
}

async function onDateJump() {
  if (!jumpDate.value) return
  const [y, m, d] = jumpDate.value.split('-').map(Number)
  const key = `${y}-${String(m).padStart(2, '0')}`
  // 那天所在的月份没展开就先展开，再跳
  if (!isOpen(key)) {
    const item = summary.value.find((entry) => monthKey(entry) === key)
    if (item) await toggleMonth(item)
  }
  const dayKey = `${key}-${String(d).padStart(2, '0')}`
  const exact = elementOf(dayKey)
  if (exact) {
    jumpTo(dayKey)
    return
  }
  const monthEl = elementOf(key)
  if (monthEl) jumpTo(key)
}

function scrollTop() {
  scrollToY(0)
}

function pad(value: number): string {
  return String(value).padStart(2, '0')
}

/** 导轨左侧的月份文字标签 */
const monthMarks = computed(() => {
  return anchors.value
    .filter((item) => item.kind === 'month')
    .map((item) => ({ key: item.key, label: item.label, top: percentOf(item.ts) }))
})

const viewLabel = computed(() => {
  const item = anchors.value.find((entry) => entry.key === activeKey.value)
  if (!item) return ''
  return item.kind === 'month' ? `${item.month} 月` : `${item.month}/${item.day}`
})

let resizeObserver: ResizeObserver | undefined
onMounted(async () => {
  await loadSummary()
  requestAnimationFrame(() => measure())
  window.addEventListener('scroll', updateView, { passive: true, capture: true })
  window.addEventListener('resize', measure)
  if (feedRef.value) {
    resizeObserver = new ResizeObserver(() => measure())
    resizeObserver.observe(feedRef.value)
  }
  window.setTimeout(measure, 900)
})

onBeforeUnmount(() => {
  window.removeEventListener('scroll', updateView, true)
  window.removeEventListener('resize', measure)
  resizeObserver?.disconnect()
})
</script>

<template>
  <div class="timeline">
    <header class="page-head">
      <div>
        <h1>时间轴</h1>
        <p>按月折叠，点开看那个月<span v-if="total"> · 共 {{ total }} 条</span></p>
      </div>
      <div class="head-actions">
        <button class="ghost jump" title="跳到某一天" @click="showPicker">跳到某天</button>
        <button class="primary" @click="router.push({ name: 'compose' })">＋ 记一条</button>
      </div>
    </header>

    <main ref="feedRef" class="feed">
      <p v-if="error" class="error">{{ error }}</p>

      <template v-for="block in years" :key="block.year">
        <p v-if="years.length > 1" class="year">
          {{ block.year }} 年<span v-if="block.count"> · {{ block.count }} 条</span>
        </p>

        <section
          v-for="item in block.months"
          :key="monthKey(item)"
          class="month-card"
          :class="{ open: isOpen(monthKey(item)) }"
          :data-key="monthKey(item)"
        >
          <header
            class="month-head"
            role="button"
            tabindex="0"
            :aria-expanded="isOpen(monthKey(item))"
            @click="toggleMonth(item)"
            @keydown.enter.prevent="toggleMonth(item)"
            @keydown.space.prevent="toggleMonth(item)"
          >
            <span class="chev">{{ isOpen(monthKey(item)) ? '▾' : '▸' }}</span>
            <span class="month-title">{{ item.month }} 月</span>
            <span class="month-count">{{ item.count }} 条</span>
            <span class="month-latest">{{ latestLabel(item) }}</span>
            <img
              v-if="item.cover_thumb_url"
              class="cover"
              :src="item.cover_thumb_url"
              alt=""
              loading="lazy"
              decoding="async"
            />
          </header>

          <div v-if="isOpen(monthKey(item))" class="month-body">
            <p v-if="isLoading(monthKey(item)) && !monthEntries[monthKey(item)]" class="hint">
              正在加载 {{ item.month }} 月…
            </p>

            <section
              v-for="group in dayGroups(monthKey(item))"
              :key="group.key"
              class="day"
              :data-key="group.key"
              :data-ts="group.ts"
              :data-count="group.items.length"
            >
              <div class="mark">
                <b :class="{ today: dayTone(group) === '今天' }">{{ group.day }}</b>
                <span>{{ dayTone(group) }}</span>
                <em v-if="group.items.length > 1">{{ group.items.length }} 条</em>
              </div>

              <div class="day-body">
                <article
                  v-for="entry in group.items"
                  :key="entry.id"
                  class="card"
                  role="button"
                  tabindex="0"
                  :aria-label="`查看 ${timeOf(entry)} 的记录`"
                  @click="open(entry.id)"
                  @keydown.enter.prevent="open(entry.id)"
                  @keydown.space.prevent="open(entry.id)"
                >
                  <div
                    v-if="entry.media.length"
                    class="media-strip"
                    :class="{ single: entry.media.length === 1 }"
                  >
                    <img
                      v-for="media in entry.media"
                      :key="media.id"
                      :src="media.thumb_url"
                      :srcset="`${media.thumb_url} 480w, ${media.display_url} 2560w`"
                      :sizes="entry.media.length === 1 ? '(max-width: 720px) 92vw, 620px' : '240px'"
                      :width="media.width"
                      :height="media.height"
                      loading="lazy"
                      decoding="async"
                      alt=""
                    />
                  </div>

                  <p v-if="entry.content" class="content">{{ entry.content }}</p>

                  <div class="meta">
                    <time>{{ timeOf(entry) }}</time>
                    <span v-if="entry.place_name">{{ entry.place_name }}</span>
                  </div>
                </article>
              </div>
            </section>

            <button
              v-if="cursorOf(monthKey(item))"
              class="more"
              :disabled="isLoading(monthKey(item))"
              @click="loadMore(item)"
            >
              {{ isLoading(monthKey(item)) ? '加载中…' : `看 ${item.month} 月更早的` }}
            </button>
          </div>
        </section>
      </template>

      <p v-if="!error && !total" class="empty">还没有记录，点右上角「＋ 记一条」开始吧。</p>
    </main>

    <aside v-if="railReady" class="rail" aria-label="日期导航">
      <div class="rail-top">
        <button class="rail-btn" title="回到最新" @click="scrollTop">↑</button>
        <button class="rail-btn" title="跳到某一天" @click="showPicker">📅</button>
      </div>

      <div class="rail-track">
        <span
          v-for="mark in monthMarks"
          :key="mark.key"
          class="rail-month"
          :style="{ top: mark.top + '%' }"
          >{{ mark.label }}</span
        >

        <button
          v-for="item in anchors"
          :key="item.key"
          class="rail-tick"
          :class="{ active: item.key === activeKey, many: item.count > 1, month: item.kind === 'month' }"
          :style="{ top: percentOf(item.ts) + '%' }"
          :title="`${item.year}-${pad(item.month)}-${pad(item.day)}`"
          @click="jumpTo(item.key)"
        >
          <i></i>
        </button>

        <div
          class="rail-window"
          :style="{ top: viewTop + '%', height: viewHeight + '%' }"
          @pointerdown.prevent="onRailPointerDown($event as PointerEvent)"
        >
          <em>{{ viewLabel }}</em>
        </div>
      </div>
    </aside>

    <input
      ref="dateInput"
      v-model="jumpDate"
      class="rail-date"
      type="date"
      @change="onDateJump"
    />
  </div>
</template>

<style scoped>
.timeline {
  min-height: 100dvh;
  background: #fdfbf8;
}
.page-head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  justify-content: space-between;
  gap: 12px;
  row-gap: 8px;
  max-width: 680px;
  margin: 0 auto;
  padding: 18px 14px 4px;
}
.page-head h1 {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
}
.page-head p {
  margin: 4px 0 0;
  font-size: 13px;
  color: #a89a8c;
}
.primary {
  padding: 8px 14px;
  border: none;
  border-radius: 999px;
  background: #3d2c1e;
  color: #fff7ee;
  font-size: 14px;
  cursor: pointer;
  white-space: nowrap;
}
.head-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}
.ghost {
  padding: 8px 13px;
  border-radius: 999px;
  border: 1px solid #e6ded4;
  background: #fff;
  color: #7a6a5c;
  font-size: 13px;
  cursor: pointer;
  white-space: nowrap;
}
.ghost:hover {
  border-color: #d8c9b8;
  color: #3d2c1e;
}
.jump {
  display: none;
}
@media (max-width: 1100px) {
  .jump {
    display: inline-flex;
  }
}

.feed {
  position: relative;
  max-width: 680px;
  margin: 0 auto;
  padding: 12px 14px 60px;
}
.year {
  margin: 16px 0 8px;
  font-size: 13px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: #8d7358;
}

/* 月份卡片：收起时是一行，点开才长出正文 */
.month-card {
  margin-bottom: 10px;
  border-radius: 16px;
  background: #fff;
  box-shadow: 0 4px 16px rgba(60, 40, 20, 0.05);
  overflow: hidden;
}
.month-card.open {
  box-shadow: 0 6px 22px rgba(60, 40, 20, 0.08);
}
.month-head {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 14px;
  cursor: pointer;
  user-select: none;
}
.month-head:focus-visible {
  outline: 2px solid #c9a98a;
  outline-offset: -2px;
}
.chev {
  width: 14px;
  font-size: 11px;
  color: #b9a893;
}
.month-title {
  font-size: 16px;
  font-weight: 600;
  color: #3d2c1e;
}
.month-count {
  font-size: 12px;
  color: #a89a8c;
}
.month-latest {
  margin-left: auto;
  font-size: 12px;
  color: #b3a294;
}
.cover {
  width: 46px;
  height: 46px;
  border-radius: 10px;
  object-fit: cover;
  flex: 0 0 auto;
  background: #f4ece2;
}

.month-body {
  padding: 2px 10px 8px;
}
.hint {
  margin: 4px 4px 10px;
  font-size: 12px;
  color: #b3a294;
}
.day {
  display: grid;
  grid-template-columns: 52px minmax(0, 1fr);
  gap: 12px;
  padding: 10px 0 18px;
}
.mark {
  position: sticky;
  top: 8px;
  align-self: start;
  display: grid;
  justify-items: center;
  gap: 4px;
  padding-top: 2px;
}
.mark b {
  display: grid;
  place-items: center;
  width: 58px;
  height: 32px;
  border-radius: 16px;
  background: #fffaf3;
  border: 1px solid #e7d9c7;
  font-size: 17px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: #5c4532;
}
.mark b.today {
  background: #3d2c1e;
  border-color: #3d2c1e;
  color: #fff7ee;
}
.mark span {
  font-size: 11px;
  color: #b3a294;
}
.mark em {
  font-size: 10px;
  font-style: normal;
  color: #c0b0a1;
}
.day-body {
  display: grid;
  gap: 14px;
  min-width: 0;
}
.card {
  border-radius: 18px;
  background: #fff;
  box-shadow: 0 6px 20px rgba(60, 40, 20, 0.06);
  overflow: hidden;
  cursor: pointer;
  transition: transform 0.16s ease, box-shadow 0.16s ease;
}
.card:hover {
  transform: translateY(-2px);
  box-shadow: 0 12px 28px rgba(60, 40, 20, 0.12);
}
.card:focus-visible {
  outline: 2px solid #c9a98a;
  outline-offset: 2px;
}
.media-strip {
  display: flex;
  gap: 6px;
  overflow-x: auto;
  scroll-snap-type: x mandatory;
  background: #f4ece2;
}
.media-strip img {
  height: 320px;
  width: auto;
  max-width: 100%;
  object-fit: cover;
  scroll-snap-align: start;
  flex: 0 0 auto;
}
.media-strip.single img {
  width: 100%;
  height: auto;
  max-height: 560px;
}
.content {
  margin: 0;
  padding: 14px 16px 0;
  font-size: 15px;
  line-height: 1.7;
  white-space: pre-wrap;
}
.meta {
  padding: 10px 16px 14px;
  font-size: 12px;
  color: #a89a8c;
  display: flex;
  gap: 8px;
}
.meta time {
  font-variant-numeric: tabular-nums;
  color: #8d7a68;
}
.empty {
  text-align: center;
  color: #a89a8c;
  font-size: 14px;
  padding: 40px 0;
}
.more {
  display: block;
  margin: 2px auto 8px;
  padding: 10px 20px;
  border-radius: 999px;
  border: 1px solid #e6ded4;
  background: #fff;
  color: #7a6a5c;
  cursor: pointer;
}
.error {
  color: #c0392b;
  font-size: 13px;
  text-align: center;
}

/* ---------- 右侧日期导轨 ---------- */
.rail {
  position: fixed;
  top: 96px;
  right: 8px;
  bottom: 96px;
  width: 96px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  z-index: 20;
}
.rail-top {
  display: flex;
  gap: 6px;
  justify-content: center;
  padding-right: 8px;
}
.rail-btn {
  width: 30px;
  height: 30px;
  border-radius: 50%;
  border: 1px solid #e8ddcf;
  background: #fffaf3;
  color: #6b5540;
  font-size: 13px;
  cursor: pointer;
  display: grid;
  place-items: center;
  box-shadow: 0 2px 8px rgba(80, 55, 30, 0.08);
}
.rail-btn:hover {
  background: #fff;
  border-color: #d9c9b6;
}
.rail-track {
  position: relative;
  flex: 1;
  width: 100%;
}
.rail-track::before {
  content: '';
  position: absolute;
  left: 50%;
  top: 0;
  bottom: 0;
  width: 2px;
  transform: translateX(-1px);
  border-radius: 2px;
  background: linear-gradient(#ece0d1, #f3ece3);
}
.rail-month {
  position: absolute;
  left: 50%;
  transform: translate(calc(-100% - 14px), -50%);
  font-size: 10px;
  color: #b9a893;
  white-space: nowrap;
}
.rail-tick {
  position: absolute;
  left: 50%;
  transform: translate(-50%, -50%);
  width: 18px;
  height: 18px;
  padding: 0;
  border: none;
  background: transparent;
  cursor: pointer;
  display: grid;
  place-items: center;
  z-index: 3;
}
.rail-tick i {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: #d5c3ae;
  transition: transform 0.15s ease, background 0.15s ease;
}
.rail-tick.month i {
  width: 8px;
  height: 8px;
  background: #c0a486;
}
.rail-tick.many i {
  width: 10px;
  height: 10px;
  background: #b99a78;
}
.rail-tick:hover i {
  transform: scale(1.5);
  background: #8d6f52;
}
.rail-tick.active i {
  background: #3d2c1e;
  box-shadow: 0 0 0 3px rgba(61, 44, 30, 0.14);
}
.rail-window {
  position: absolute;
  left: 50%;
  transform: translateX(-50%);
  width: 34px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.82);
  border: 1.5px solid #d9c7b2;
  box-shadow: 0 4px 14px rgba(80, 55, 30, 0.14);
  cursor: grab;
  touch-action: none;
  z-index: 2;
}
.rail-window:active {
  cursor: grabbing;
}
.rail-window em {
  position: absolute;
  right: calc(100% + 12px);
  top: 50%;
  transform: translateY(-50%);
  padding: 1px 6px;
  border-radius: 999px;
  background: #fffaf3;
  border: 1px solid #eadfce;
  font-size: 10px;
  font-style: normal;
  color: #6b5540;
  white-space: nowrap;
  pointer-events: none;
}
.rail-date {
  position: absolute;
  width: 1px;
  height: 1px;
  opacity: 0;
  pointer-events: none;
}
@media (max-width: 1100px) {
  .rail {
    display: none;
  }
}
</style>
