<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api, localParts, userKey, type Entry, type MonthSummary } from '../api'
import { clockText, loadPrefs, prefsSync } from '../settings'
import { moodView } from '../mood'
import { seedFromEntries } from '../galleryStore'

const router = useRouter()

/** 首屏只拿「每个月几条 + 一张封面」，正文按需加载 */
const summary = ref<MonthSummary[]>([])
const error = ref('')

/** 已展开的月份（"2026-11"），记在 localStorage 里，下次进来还是开着的 */
const OPEN_STORE = userKey('timeline.open')
const expanded = ref<Set<string>>(new Set())

/** 已展开的年份，没展开的年份连月份卡片都不渲染（省流量） */
const YEAR_STORE = userKey('timeline.years')
const openedYears = ref<Set<number>>(new Set())

function yearOpen(year: number): boolean {
  return openedYears.value.has(year)
}

function saveYears() {
  try {
    localStorage.setItem(YEAR_STORE, JSON.stringify([...openedYears.value]))
  } catch {
    /* 隐身模式下会抛，忽略 */
  }
}

function toggleYear(year: number) {
  const next = new Set(openedYears.value)
  if (next.has(year)) next.delete(year)
  else next.add(year)
  openedYears.value = next
  saveYears()
  requestAnimationFrame(() => measure())
  window.setTimeout(measure, 260)
}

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

const initializing = ref(true)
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
  // 关掉「显示周几」后只留日号，圆点下面不再挤一行小字
  if (!prefsSync().show_weekday) return ''
  return WEEKDAYS[group.weekday]
}

function timeOf(entry: Entry): string {
  return clockText(entry.happened_at, entry.happened_tz_offset)
}

/** 卡片上的心情小标签；早期自由文字的心情也照原样显示 */
function moodOf(entry: Entry) {
  return moodView(entry.mood)
}

async function loadSummary() {
  error.value = ''
  try {
    const [months] = await Promise.all([api.summary(), loadPrefs()])
    summary.value = months
    if (disposed) return
    restoreOpen()
    // 只加载「年份展开 + 月份展开」的那些，收起来的年份不碰正文
    await Promise.all(
      [...expanded.value]
        .filter((key) => yearOpen(Number(key.slice(0, 4))))
        .map((key) => loadMonth(key))
    )
  } catch (err) {
    error.value = err instanceof Error ? err.message : '加载失败'
  }
}

/** 首屏开哪几个月、哪几年：设置里只留「最新一月 / 全折叠」，默认沿用上次手动展开的 */
function restoreOpen() {
  const available = new Set(summary.value.map(monthKey))
  const mode = prefsSync().timeline_default_open
  const allYears = years.value.map((block) => block.year)

  if (mode === 'none') {
    expanded.value = new Set()
    openedYears.value = new Set()
    saveOpen()
    saveYears()
    return
  }

  let keepYears: number[] = []
  try {
    const raw = localStorage.getItem(YEAR_STORE)
    const saved = raw ? (JSON.parse(raw) as number[]) : []
    keepYears = saved.filter((year) => allYears.includes(year))
  } catch {
    /* 坏数据就当没有 */
  }
  // 一个年份都没留下来，就只开最新那一年——避免一进来就把几年的封面都拉下来
  if (!keepYears.length) keepYears = allYears.slice(0, 1)
  openedYears.value = new Set(keepYears)

  try {
    const raw = localStorage.getItem(OPEN_STORE)
    const saved = raw ? (JSON.parse(raw) as string[]) : []
    const keep = saved.filter(
      (key) => available.has(key) && yearOpen(Number(key.slice(0, 4)))
    )
    if (keep.length) {
      expanded.value = new Set(keep)
      saveYears()
      return
    }
  } catch {
    /* 坏数据就当没有 */
  }
  const newest = summary.value[0]
  expanded.value = new Set(newest ? [monthKey(newest)] : [])
  saveOpen()
  saveYears()
}

async function loadMonth(key: string, more = false) {
  if (monthLoading.value[key]) return
  if (!more && monthEntries.value[key]) return
  monthLoading.value = { ...monthLoading.value, [key]: true }
  try {
    const page = await api.timeline(
      more ? monthCursor.value[key] : null,
      !more && summary.value[0] && monthKey(summary.value[0]) === key ? 3 : 12,
      undefined, undefined, key
    )
    if (disposed) return
    const prev = more ? monthEntries.value[key] ?? [] : []
    monthEntries.value = { ...monthEntries.value, [key]: [...prev, ...page.items] }
    monthCursor.value = { ...monthCursor.value, [key]: page.next_cursor }
    // 顺手把这些图塞进图库仓库：等一下进图库，这些照片不用再问服务器
    seedFromEntries(page.items)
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
  history.replaceState({ ...history.state, loadedMonths: Object.fromEntries(Object.entries(monthEntries.value).map(([key, rows]) => [key, rows.length])), timelineTop: scroller === window ? window.scrollY : (scroller as HTMLElement).scrollTop }, '')
  router.push({ name: 'entry', params: { id } })
}

/* ---------- 右侧日期导轨：年份 + 月份 + 展开月份里的每天 ---------- */

interface Anchor {
  key: string
  kind: 'year' | 'month' | 'day'
  year: number
  month: number
  day: number
  label: string
  count: number
  /** 相对 .feed 顶部的位置（像素），导轨刻度按它摆，和实际内容严格对应 */
  topRel: number
  height: number
}

const feedRef = ref<HTMLElement | null>(null)
const anchors = ref<Anchor[]>([])
const feedHeight = ref(1)
const feedTopAbs = ref(0)
const viewTop = ref(0)
const viewHeight = ref(10)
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

/** 内容里的像素位置 → 导轨上的百分比（按内容总高度算，不再按时间算） */
function pctOf(topRel: number): number {
  return Math.min(Math.max((topRel / feedHeight.value) * 100, 0), 100)
}

let disposed = false
function measure() {
  if (disposed) return
  scroller = findScroller()
  const feed = feedRef.value
  if (!feed) return
  feedTopAbs.value = offsetInScroller(feed)
  feedHeight.value = Math.max(feed.offsetHeight, 1)

  const list: Anchor[] = []
  const add = (el: HTMLElement, anchor: Omit<Anchor, 'topRel' | 'height'>) => {
    list.push({
      ...anchor,
      topRel: offsetInScroller(el) - feedTopAbs.value,
      height: el.offsetHeight,
    })
  }

  feed.querySelectorAll<HTMLElement>('.year-block[data-year]').forEach((el) => {
    const year = Number(el.dataset.year)
    add(el, {
      key: `y:${year}`,
      kind: 'year',
      year,
      month: 1,
      day: 1,
      label: `${year} 年`,
      count: Number(el.dataset.count ?? 0),
    })
  })

  feed.querySelectorAll<HTMLElement>('.month-card[data-key]').forEach((el) => {
    const key = el.dataset.key ?? ''
    const [year, month] = key.split('-').map(Number)
    add(el, {
      key,
      kind: 'month',
      year,
      month,
      day: 1,
      label: `${month} 月`,
      count: Number(el.dataset.count ?? 1),
    })
  })

  feed.querySelectorAll<HTMLElement>('.day[data-key]').forEach((el) => {
    const key = el.dataset.key ?? ''
    const ts = Number(el.dataset.ts ?? 0)
    const date = new Date(ts)
    add(el, {
      key,
      kind: 'day',
      year: date.getFullYear(),
      month: date.getMonth() + 1,
      day: date.getDate(),
      label: `${date.getMonth() + 1} 月 ${date.getDate()} 日`,
      count: Number(el.dataset.count ?? 1),
    })
  })

  list.sort((a, b) => a.topRel - b.topRel)
  anchors.value = list
  railReady.value = list.length > 1
  updateView()
}

let rafPending = false
function updateView() {
  if (rafPending) return
  rafPending = true
  requestAnimationFrame(() => {
    rafPending = false
    const scrolled = scrollPosition() - feedTopAbs.value
    viewTop.value = Math.min(Math.max((scrolled / feedHeight.value) * 100, 0), 100)
    const hPct = (viewportSize() / feedHeight.value) * 100
    viewHeight.value = Math.min(Math.max(hPct, 4), 100 - viewTop.value)

    let near = anchors.value[0]
    for (const item of anchors.value) {
      if (item.topRel <= scrolled + 140) near = item
    }
    activeKey.value = near?.key ?? ''
  })
}

function elementOf(key: string): HTMLElement | null {
  return document.querySelector<HTMLElement>(`[data-key="${key}"]`)
}

function jumpTo(key: string) {
  const item = anchors.value.find((entry) => entry.key === key)
  if (!item) return
  scrollToY(Math.max(feedTopAbs.value + item.topRel - 70, 0))
}

/** 在导轨上按下/拖动：按比例把视口挪过去（拖到哪就看到哪） */
function onRailPointerDown(event: PointerEvent) {
  const el = event.currentTarget as HTMLElement
  const rect = el.getBoundingClientRect()
  const ratio = Math.min(Math.max((event.clientY - rect.top) / rect.height, 0), 1)
  scrollToY(feedTopAbs.value + ratio * feedHeight.value - viewportSize() / 3)
}

const yearMarks = computed(() =>
  anchors.value
    .filter((item) => item.kind === 'year')
    .map((item) => ({
      key: item.key,
      year: item.year,
      top: pctOf(item.topRel),
      active: item.key === activeKey.value,
    }))
)

const monthMarks = computed(() =>
  anchors.value
    .filter((item) => item.kind === 'month')
    .map((item) => ({
      key: item.key,
      label: item.label,
      top: pctOf(item.topRel),
      active: item.key === activeKey.value,
    }))
)

function anchorTitle(item: Anchor): string {
  if (item.kind === 'year') return `${item.year} 年 · ${item.count} 条`
  if (item.kind === 'month') return `${item.year} 年 ${item.month} 月 · ${item.count} 条`
  return `${item.year} 年 ${item.month} 月 ${item.day} 日 · ${item.count} 条`
}

const viewLabel = computed(() => {
  const item = anchors.value.find((entry) => entry.key === activeKey.value)
  if (!item) return ''
  if (item.kind === 'year') return `${item.year} 年`
  return item.kind === 'month' ? `${item.month} 月` : `${item.month}/${item.day}`
})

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
  // 那天所在的年份、月份没展开就先展开，再跳
  if (!yearOpen(y)) toggleYear(y)
  if (!isOpen(key)) {
    const item = summary.value.find((entry) => monthKey(entry) === key)
    if (item) await toggleMonth(item)
  }
  const dayKey = `${key}-${String(d).padStart(2, '0')}`
  await nextTick()
  while (!disposed && !elementOf(dayKey) && cursorOf(key) && !isLoading(key)) {
    const before = cursorOf(key)
    await loadMonth(key, true)
    await nextTick()
    if (cursorOf(key) === before) break
  }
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

let resizeObserver: ResizeObserver | undefined
onMounted(async () => {
  // 先拿偏好：首屏展开哪几个月由设置决定
  await loadSummary()
  initializing.value = false
  if (disposed) return
  const saved = history.state
  for (const key of Object.keys(monthEntries.value)) {
    while (!disposed && cursorOf(key) && monthEntries.value[key].length < saved?.loadedMonths?.[key]) {
      const before = cursorOf(key)
      await loadMonth(key, true)
      if (cursorOf(key) === before) break
    }
  }
  if (disposed) return
  requestAnimationFrame(() => {
    if (disposed) return
    measure()
    if (saved?.timelineTop) scroller.scrollTo(0, saved.timelineTop)
  })
  window.addEventListener('scroll', updateView, { passive: true, capture: true })
  window.addEventListener('resize', measure)
  if (feedRef.value) {
    resizeObserver = new ResizeObserver(() => measure())
    resizeObserver.observe(feedRef.value)
  }
  window.setTimeout(measure, 900)
})

onBeforeUnmount(() => {
  disposed = true
  window.removeEventListener('scroll', updateView, true)
  window.removeEventListener('resize', measure)
  resizeObserver?.disconnect()
})
</script>

<template>
  <div class="timeline">
    <header class="page-head">
      <div>
        <h1><img src="/mark.svg" alt="" width="26" height="26" />时间轴</h1>
        <p><router-link to="/review">搜索与回顾</router-link><span v-if="total"> · {{ total }} 条记录</span></p>
      </div>
      <div class="head-actions">
        <button class="ghost jump" title="跳到某一天" @click="showPicker">跳到某天</button>
        <button class="primary" @click="router.push({ name: 'compose' })">＋ 记一条</button>
      </div>
    </header>

    <main ref="feedRef" class="feed">
      <p v-if="error" class="error">{{ error }}</p>

      <section
        v-for="block in years"
        :key="block.year"
        class="year-block"
        :class="{ open: yearOpen(block.year) }"
        :data-year="block.year"
        :data-count="block.count"
      >
        <header
          class="year-head"
          role="button"
          tabindex="0"
          :aria-expanded="yearOpen(block.year)"
          @click="toggleYear(block.year)"
          @keydown.enter.prevent="toggleYear(block.year)"
          @keydown.space.prevent="toggleYear(block.year)"
        >
          <span class="chev">{{ yearOpen(block.year) ? '▾' : '▸' }}</span>
          <b class="year-num">{{ block.year }}</b>
          <span class="year-unit">年</span>
          <span class="year-count">共 {{ block.count }} 条 · {{ block.months.length }} 个月</span>
        </header>

        <div v-if="yearOpen(block.year)" class="year-body">
          <section
            v-for="item in block.months"
            :key="monthKey(item)"
            class="month-card"
            :class="{ open: isOpen(monthKey(item)) }"
            :data-key="monthKey(item)"
            :data-count="item.count"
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
                    <span v-if="moodOf(entry)" class="mood">{{ moodOf(entry)!.emoji }} {{ moodOf(entry)!.label }}</span>
                    <span v-if="entry.place_name" class="place-name">{{ entry.place_name }}</span>
                    <span v-if="entry.edit_count > 0" class="edited">
                      已编辑 {{ entry.edit_count }} 次
                    </span>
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
        </div>
      </section>

      <p v-if="initializing && !total" class="empty" role="status">正在整理时间轴…</p>
      <p v-else-if="!error && !total" class="empty">还没有记录，点右上角「＋ 记一条」开始吧。</p>
    </main>

    <aside v-if="railReady" class="rail" aria-label="日期导航">
      <div class="rail-top">
        <button class="rail-btn" title="回到最新" @click="scrollTop">↑</button>
        <button class="rail-btn" title="跳到某一天" @click="showPicker">📅</button>
      </div>

      <div class="rail-track">
        <span class="rail-line" aria-hidden="true"></span>

        <span
          v-for="mark in yearMarks"
          :key="mark.key"
          class="rail-year"
          :class="{ active: mark.active }"
          :style="{ top: mark.top + '%' }"
          >{{ mark.year }}</span
        >

        <span
          v-for="mark in monthMarks"
          :key="mark.key"
          class="rail-month"
          :class="{ active: mark.active }"
          :style="{ top: mark.top + '%' }"
          >{{ mark.label }}</span
        >

        <button
          v-for="item in anchors"
          :key="item.key"
          class="rail-tick"
          :class="{
            active: item.key === activeKey,
            many: item.count > 1,
            month: item.kind === 'month',
            year: item.kind === 'year',
          }"
          :style="{ top: pctOf(item.topRel) + '%' }"
          :title="anchorTitle(item)"
          :aria-label="anchorTitle(item)"
          @click="jumpTo(item.key)"
        >
          <i></i>
        </button>

        <div
          class="rail-window"
          :style="{ top: viewTop + '%', height: viewHeight + '%' }"
          :title="viewLabel"
          @pointerdown.prevent="onRailPointerDown($event as PointerEvent)"
        ></div>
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
  /* 不要再撑满一屏：外层 .main 才是唯一的滚动容器 */
  min-height: 0;
  background: var(--paper);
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
.page-head h1 img { display: none; }
@media (max-width: 640px) { .page-head h1 img { display: block; } }
.page-head h1 {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0;
  font-size: 20px;
  font-weight: 600;
}
.page-head p {
  margin: 4px 0 0;
  font-size: 13px;
  color: var(--faint);
}
.primary {
  padding: 8px 14px;
  border: none;
  border-radius: 999px;
  background: var(--accent, var(--ink));
  color: var(--on-accent);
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
  border: 1px solid var(--line);
  background: var(--surface);
  color: var(--muted);
  font-size: 13px;
  cursor: pointer;
  white-space: nowrap;
}
.ghost:hover {
  border-color: var(--line);
  color: var(--ink);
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
/* 年份分组：收起时只有一行年份，点开才渲染月份卡片 */
.year-block {
  margin-bottom: 6px;
}
.year-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding: 12px 6px 10px;
  cursor: pointer;
  user-select: none;
  border-bottom: 1px solid var(--line);
  margin-bottom: 10px;
}
.year-block.open .year-head {
  border-bottom-color: transparent;
}
.year-head:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
  border-radius: 8px;
}
.year-num {
  font-size: 22px;
  font-weight: 700;
  letter-spacing: 0.02em;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
.year-unit {
  font-size: 13px;
  color: var(--muted);
}
.year-count {
  margin-left: auto;
  font-size: 12px;
  color: var(--faint);
}

/* 月份卡片：收起时是一行，点开才长出正文 */
.month-card {
  margin-bottom: 10px;
  border-radius: 16px;
  background: var(--surface);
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
  outline: 2px solid var(--accent);
  outline-offset: -2px;
}
.chev {
  width: 14px;
  font-size: 11px;
  color: var(--faint);
}
.month-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--ink);
}
.month-count {
  font-size: 12px;
  color: var(--faint);
}
.month-latest {
  margin-left: auto;
  font-size: 12px;
  color: var(--faint);
}
.cover {
  width: 46px;
  height: 46px;
  border-radius: 10px;
  object-fit: cover;
  flex: 0 0 auto;
  background: var(--soft);
}

.month-body {
  padding: 2px 10px 8px;
}
.hint {
  margin: 4px 4px 10px;
  font-size: 12px;
  color: var(--faint);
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
  background: var(--surface);
  border: 1px solid var(--line);
  font-size: 17px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: var(--muted);
}
.mark b.today {
  background: var(--accent, var(--ink));
  border-color: var(--accent, var(--ink));
  color: var(--on-accent);
}
.mark span {
  font-size: 11px;
  color: var(--faint);
}
.mark em {
  font-size: 10px;
  font-style: normal;
  color: var(--faint);
}
.day-body {
  display: grid;
  gap: 14px;
  min-width: 0;
}
.card {
  border-radius: 18px;
  background: var(--surface);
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
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}
.media-strip {
  display: flex;
  gap: 6px;
  overflow-x: auto;
  scroll-snap-type: x mandatory;
  background: var(--soft);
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
  color: var(--faint);
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 8px;
}
.meta time {
  font-variant-numeric: tabular-nums;
  color: var(--faint);
  white-space: nowrap;
}
.meta .mood {
  padding: 1px 8px;
  font-size: 11.5px;
  color: var(--accent);
  background: var(--accent-soft);
  border-radius: 999px;
  white-space: nowrap;
}
/* 地名是整行里唯一能变长的东西：给它整行宽度、正常折行，
   别让它被挤成一字一行的竖条（手机上窄一点就会发生） */
.meta .place-name {
  flex: 1 1 auto;
  /* 至少留 8 个字的位置：挤不下就整块换到下一行，而不是一字一行 */
  min-width: 8em;
}
.meta .edited {
  margin-left: auto;
  color: var(--faint);
  opacity: 0.75;
  white-space: nowrap;
}
.empty {
  text-align: center;
  color: var(--faint);
  font-size: 14px;
  padding: 40px 0;
}
.more {
  display: block;
  margin: 2px auto 8px;
  padding: 10px 20px;
  border-radius: 999px;
  border: 1px solid var(--line);
  background: var(--surface);
  color: var(--muted);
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
  border: 1px solid var(--line);
  background: var(--surface);
  color: var(--muted);
  font-size: 13px;
  cursor: pointer;
  display: grid;
  place-items: center;
  box-shadow: 0 2px 8px rgba(80, 55, 30, 0.08);
}
.rail-btn:hover {
  background: var(--surface);
  border-color: var(--line);
}
.rail-track {
  position: relative;
  flex: 1;
  width: 100%;
}
/* 轨道本身画成一条有渐变的细线，底端淡出，看起来像「还在往下长」 */
.rail-line {
  position: absolute;
  left: 50%;
  top: 0;
  bottom: 0;
  width: 2px;
  transform: translateX(-1px);
  border-radius: 2px;
  background: linear-gradient(180deg, var(--line), var(--line) 60%, transparent);
}
.rail-year {
  position: absolute;
  left: 50%;
  transform: translate(calc(-100% - 26px), -50%);
  padding: 1px 6px;
  border-radius: 999px;
  background: var(--soft);
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.04em;
  color: var(--muted);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.rail-month {
  position: absolute;
  left: 50%;
  transform: translate(calc(-100% - 22px), -50%);
  font-size: 10px;
  color: var(--faint);
  white-space: nowrap;
}
.rail-year.active {
  background: var(--accent, var(--ink));
  color: var(--surface);
}
.rail-month.active {
  color: var(--muted);
  font-weight: 600;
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
  background: var(--faint);
  transition: transform 0.15s ease, background 0.15s ease, box-shadow 0.15s ease;
}
.rail-tick.month i {
  width: 7px;
  height: 7px;
  background: var(--faint);
}
.rail-tick.many i {
  width: 9px;
  height: 9px;
  background: var(--faint);
}
.rail-tick.year i {
  width: 11px;
  height: 11px;
  background: var(--faint);
  box-shadow: 0 0 0 3px rgba(163, 128, 90, 0.14);
}
.rail-tick:hover i {
  transform: scale(1.5);
  background: var(--faint);
}
.rail-tick.active i {
  background: var(--accent, var(--ink));
  box-shadow: 0 0 0 3px rgba(120, 100, 80, 0.18);
}
.rail-window {
  position: absolute;
  left: 50%;
  transform: translateX(-50%);
  width: 34px;
  border-radius: 12px;
  background: var(--surface);
  border: 1.5px solid var(--line);
  box-shadow: 0 4px 14px rgba(80, 55, 30, 0.14);
  opacity: 0.92;
  cursor: grab;
  touch-action: none;
  z-index: 2;
}
.rail-window:active {
  cursor: grabbing;
}
.rail-date {
  /* 这个日期框只是给「跳到某天」按钮当弹板用，看不见。
     必须用 fixed 而不是 absolute：absolute 会按未定位祖先算位置，
     掉到视口下面几百像素，把整页撑高、多出一根全是空白的滚动条。 */
  position: fixed;
  top: 0;
  left: -200px;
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
