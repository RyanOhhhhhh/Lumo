<script setup lang="ts">
import Poster from '../components/Poster.vue'
import { computed, onMounted, ref, watch } from 'vue'
import { ApiError, api, userKey, type Report } from '../api'
import { renderMarkdown } from '../md'
import { loadPrefs, dateTimeText, prefsSync } from '../settings'

type Kind = 'daily' | 'weekly' | 'monthly' | 'yearly'

const KINDS: { key: Kind; label: string; single: string }[] = [
  { key: 'daily', label: '日报', single: '今天' },
  { key: 'weekly', label: '周报', single: '本周' },
  { key: 'monthly', label: '月报', single: '本月' },
  { key: 'yearly', label: '年报', single: '今年' }
]

const kind = ref<Kind>('daily')
const reports = ref<Report[]>([])
const loading = ref(false)
const busy = ref(false)
const error = ref('')

// 照片开关放在生成选项里。
// 状态存在 localStorage，刷新后保持；默认关闭（照片默认不发给模型）。
const advOpen = ref(false)
// 勾选状态优先读本机上次的选择；一次都没选过时跟随设置里「把照片一起给 AI」。
const photoKey = userKey('report.photos')
const storedPhotos = localStorage.getItem(photoKey)
const includePhotos = ref(storedPhotos === '1')
watch(includePhotos, (value) => {
  localStorage.setItem(photoKey, value ? '1' : '0')
})

const kindMeta = computed(() => KINDS.find((k) => k.key === kind.value)!)


const archived = ref(false)
const archiveOpen = ref(false)
const scope = computed(() => archived.value ? 'archive' as const : 'current' as const)
const expanded = ref<number | null>(null)
const historyBusy = ref(false)
const historyError = ref('')
const hasMore = ref(true)
const history = computed(() => reports.value.slice(1))
let requestId = 0

function closeHistory() {
  archiveOpen.value = false
  expanded.value = null
}

async function load() {
  const id = ++requestId
  closeHistory()
  reports.value = []
  historyBusy.value = false
  historyError.value = ''
  hasMore.value = true
  loading.value = true
  error.value = ''
  try {
    const rows = await api.reports(kind.value, undefined, scope.value)
    if (id === requestId) reports.value = rows.slice(0, 1)
  } catch (err) {
    if (id === requestId) error.value = err instanceof ApiError ? err.message : '读取失败，请重试'
  } finally {
    if (id === requestId) loading.value = false
  }
}

async function loadEarlier() {
  if (historyBusy.value || !hasMore.value || busy.value) return
  const id = requestId
  const last = reports.value[reports.value.length - 1]
  if (!last) return
  historyBusy.value = true
  historyError.value = ''
  try {
    const rows = await api.reports(kind.value, last.id, scope.value)
    if (id !== requestId) return
    hasMore.value = rows.length > 8
    reports.value.push(...rows.slice(0, 8))
  } catch (err) {
    if (id === requestId) historyError.value = err instanceof ApiError ? err.message : '往期总结读取失败'
  } finally {
    if (id === requestId) historyBusy.value = false
  }
}

function toggleHistory() {
  if (archiveOpen.value) return closeHistory()
  archiveOpen.value = true
  if (!history.value.length) void loadEarlier()
}

async function generate() {
  busy.value = true
  error.value = ''
  try {
    const report = await api.generateReport(kind.value, false, includePhotos.value)
    replaceReport(report)
    closeHistory()
  } catch (err) {
    error.value = err instanceof ApiError ? err.message : '生成失败，稍后再试'
  } finally {
    busy.value = false
  }
}

async function update(report: Report) {
  busy.value = true
  error.value = ''
  try {
    const fresh = await api.generateReport(
      report.kind,
      true,
      includePhotos.value,
      periodAnchor(report)
    )
    replaceReport(fresh)
  } catch (err) {
    error.value = err instanceof ApiError ? err.message : '更新失败，稍后再试'
  } finally {
    busy.value = false
  }
}

/** 重新生成某一份：同周期覆盖同一行记录（后端按 period_start 找已有报告）。 */
async function regenerate(report: Report) {
  const cost = report.kind === 'daily' ? '约 0.002 元' : '约 0.02 元'
  const ok = window.confirm(
    `重新生成${kindMeta.value.label}（${periodText(report)}）？\n` +
      `会用当前设置的语气与篇幅重写，覆盖现在这一份，费用${cost}。`
  )
  if (!ok) return
  busy.value = true
  error.value = ''
  try {
    const fresh = await api.generateReport(
      report.kind,
      true,
      includePhotos.value,
      periodAnchor(report)
    )
    replaceReport(fresh)
  } catch (err) {
    error.value = err instanceof ApiError ? err.message : '重新生成失败，稍后再试'
  } finally {
    busy.value = false
  }
}

function replaceReport(fresh: Report) {
  const index = reports.value.findIndex((item) => item.id === fresh.id)
  if (index >= 0) reports.value.splice(index, 1, fresh)
  else {
    reports.value = [fresh]
    closeHistory()
    hasMore.value = true
  }
}

/** 报告周期的第一天（本地日期），交给后端当 anchor 用。 */
function periodAnchor(report: Report): string {
  const start = localDate(report.period_start)
  return `${start.getUTCFullYear()}-${pad(start.getUTCMonth() + 1)}-${pad(start.getUTCDate())}`
}

async function remove(report: Report) {
  if (!window.confirm(`删除${kindMeta.value.label}（${periodText(report)}）？`)) return
  busy.value = true
  error.value = ''
  try {
    await api.deleteReport(report.id)
    if (report.id === reports.value[0]?.id) {
      await load()
      return
    }
    expanded.value = null
    reports.value = reports.value.filter((item) => item.id !== report.id)
  } catch (err) {
    error.value = err instanceof ApiError ? err.message : '删除失败'
  } finally {
    busy.value = false
  }
}

/** 周期起止是 UTC，报告按 +08:00 切日，这里换算成本地日期显示。 */
function localDate(iso: string): Date {
  const base = new Date(iso.endsWith('Z') ? iso : `${iso}Z`)
  return new Date(base.getTime() + 8 * 3600_000)
}

function pad(n: number): string {
  return String(n).padStart(2, '0')
}

function periodText(report: Report): string {
  const start = localDate(report.period_start)
  const end = new Date(localDate(report.period_end).getTime() - 24 * 3600_000)
  const [y, m, d] = [start.getUTCFullYear(), start.getUTCMonth() + 1, start.getUTCDate()]
  if (report.kind === 'yearly') return `${y} 年`
  if (report.kind === 'monthly') return `${y} 年 ${m} 月`
  if (report.kind === 'weekly') {
    const tail = `${pad(end.getUTCMonth() + 1)}-${pad(end.getUTCDate())}`
    return `${pad(m)}-${pad(d)} ~ ${tail}`
  }
  return `${y}-${pad(m)}-${pad(d)}`
}

function statusText(status: Report['status']): string {
  if (status === 'done') return '已完成'
  if (status === 'failed') return '失败'
  return '生成中'
}

/** 这份报告的生成时间（重新生成过就是最近一次的时间）。 */
function generatedText(report: Report): string {
  return dateTimeText(report.updated_at || report.created_at, 480)
}

function heading(report: Report) {
  const start = localDate(report.period_start)
  if (report.kind !== 'daily') return periodText(report)
  return `${start.getUTCMonth() + 1} 月 ${start.getUTCDate()} 日`
}

function caption(report: Report) {
  const start = localDate(report.period_start)
  const weekday = '日一二三四五六'[start.getUTCDay()]
  const stamp = report.kind === 'daily' ? `${start.getUTCFullYear()} 年 · 星期${weekday}` :
    report.kind === 'weekly' ? `${start.getUTCFullYear()} 年 · 周报` : kindMeta.value.label
  return stamp + '  ·  ' + report.source_entry_count + ' 条记录'
}

onMounted(async () => {
  await load()
  if (storedPhotos === null) {
    // 没在本机选过，就跟随设置里的「把照片一起给 AI」
    await loadPrefs()
    includePhotos.value = prefsSync().report_include_photos
  }
})
watch([kind, archived], load, { flush: 'sync' })
</script>

<template>
  <section class="page">
    <header class="page-head">
      <h1>生活总结</h1>
      <button v-if="!archived" class="primary" :disabled="busy || loading || historyBusy" @click="generate">
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M10 4Q11 12 18 13Q11 14 10 22Q9 14 2 13Q9 12 10 4ZM19 2v6m-3-3h6"/></svg>
        {{ busy ? '处理中…' : '生成' + kindMeta.label }}
      </button>
    </header>
    <p v-if="busy" role="status" class="hint">正在处理，请稍候。重新生成期间仍可阅读原来的总结。</p>
    <div class="tabs">
      <button v-for="item in KINDS" :key="item.key" class="tab"
        :aria-pressed="item.key === kind" :disabled="busy" @click="kind = item.key">
        {{ item.label }}
      </button>
      <button v-if="!archived" class="options" :aria-expanded="advOpen" @click="advOpen = !advOpen">
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M3 7h3m5 0h10M3 17h10m5 0h3"/><circle cx="8.5" cy="7" r="2.5"/><circle cx="15.5" cy="17" r="2.5"/></svg>
        {{ includePhotos ? '含照片' : '选项' }}
      </button>
    </div>

    <div class="scope">
      <button :disabled="busy" :aria-pressed="archived" @click="archived = !archived">
        {{ archived ? '← 返回生活总结' : '查看已无可见记录的总结' }}
      </button>
      <p v-if="archived">这些周期的记录已隐藏或删除，旧总结可能保留当时的内容。恢复记录后，对应总结会自动回到常规列表。</p>
    </div>
    <section v-if="advOpen && !archived" class="options-body reveal">
      <label><input v-model="includePhotos" type="checkbox" :disabled="busy" />生成时把照片一起发给 AI</label>
      <p>默认只发送文字。打开后每次最多发送 8 张缩略图，费用会略高。</p>
      <p>同一周期只保留一篇。纯文字日报约 0.002 元，周报、月报和年报约 0.02 元。</p>
      <router-link to="/settings">在设置里调整自动生成时间和写作风格 →</router-link>
    </section>

    <p v-if="error" role="alert">{{ error }} <button v-if="!reports.length" @click="load">重新加载</button></p>
    <p v-if="loading" class="hint" role="status">正在翻开这一页…</p>
    <div v-else-if="!reports.length && !error" class="empty reveal">
      <img src="/evening.svg" alt="" />
      <h2 v-if="archived">没有需要归档的{{ kindMeta.label }}</h2>
      <h2 v-else>还没有{{ kindMeta.label }}</h2>
      <p v-if="!archived">{{ kindMeta.single }}有了记录，就可以生成第一篇{{ kindMeta.label }}。</p>
    </div>

    <template v-for="(report, i) in reports" :key="report.id">
      <article v-if="!i || archiveOpen" :class="i ? 'past' : 'letter reveal'">
        <header v-if="!i" class="cover">
          <img src="/evening.svg" alt="" />
          <div><h2>{{ heading(report) }}</h2><span>{{ caption(report) }}</span></div>
        </header>
        <button v-else class="row" :aria-expanded="expanded === report.id"
          @click="expanded = expanded === report.id ? null : report.id">
          <span>{{ periodText(report) }}</span>
          <small>{{ report.status === 'done' ? (archived ? '已归档' : report.stale ? '记录有变化' : report.source_entry_count + ' 条记录') : statusText(report.status) }}</small>
          <svg class="arrow" viewBox="0 0 24 24" aria-hidden="true"><path d="m6 9 6 6 6-6"/></svg>
        </button>
        <div v-if="!i || expanded === report.id" class="body reveal">
          <p v-if="report.stale && !archived" class="stale">
            这段时间的记录有变化<span v-if="report.visible_entry_count != null">，当前可见 {{ report.visible_entry_count }} 条</span>。更新前的总结可能包含旧内容。
          </p>
          <div v-if="report.status === 'done'" class="md" v-html="renderMarkdown(report.content_md)"></div>
          <p v-else class="hint">{{ report.error || '正在生成，稍后刷新看看。' }}</p>
          <footer>
            <details>
              <summary>生成于 {{ generatedText(report) }}</summary>
              <small>{{ report.model }} · {{ report.tokens_out }} tokens</small>
            </details>
            <Poster v-if="report.status === 'done' && !report.stale && !archived" :title="periodText(report)" :text="report.content_md || ''" />
            <button v-if="report.stale && !archived" :disabled="busy || historyBusy" @click="update(report)">更新</button>
            <button v-else-if="!archived && report.status !== 'pending'" :disabled="busy || historyBusy" @click="regenerate(report)">
              {{ report.status === 'failed' ? '重试' : '重新生成' }}
            </button>
            <button :disabled="busy || historyBusy" @click="remove(report)">删除</button>
          </footer>
        </div>
      </article>
      <button v-if="!i" class="row archive" :aria-expanded="archiveOpen" :disabled="busy" @click="toggleHistory">
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 8v12h16V8M3 4h18v4H3zM10 12h4"/></svg>
        往期{{ kindMeta.label }}
        <svg class="arrow" viewBox="0 0 24 24" aria-hidden="true"><path d="m6 9 6 6 6-6"/></svg>
      </button>
    </template>
    <template v-if="archiveOpen">
      <p v-if="historyError" role="alert">{{ historyError }} <button @click="load">刷新</button></p>
      <p v-else-if="historyBusy" class="hint" role="status">正在读取…</p>
      <button v-else-if="hasMore" class="more" :disabled="busy" @click="loadEarlier">查看更早的{{ kindMeta.label }}</button>
      <p v-else-if="!history.length" class="hint">还没有更早的{{ kindMeta.label }}。</p>
    </template>
  </section>
</template>

<style scoped>
.scope { margin:8px 0 16px; font-size:13px; color:var(--ink); }
.scope button { color:inherit; padding:6px 0; text-decoration:underline; text-underline-offset:4px; }
.scope p { line-height:1.7; }
.page { max-width: 712px; margin: auto; padding: clamp(20px, 5vw, 46px) clamp(14px, 4vw, 32px) 64px; }
.page-head, .tabs, footer, .row, .options, .primary, label { display: flex; align-items: center; }
.page-head { justify-content: space-between; gap: 8px; }
h1, h2 { margin: 0; letter-spacing: .035em; }
h1 { font-size: 24px; }
button { font: inherit; color: var(--muted); background: none; border: 0; padding: 0; cursor: pointer; }
button:disabled { opacity: .56; cursor: default; }
svg { width: 18px; height: 18px; stroke: currentColor; fill: none; stroke-linecap: round; stroke-linejoin: round; stroke-width: 1.7; }
.primary { gap: 6px; border-radius: 22px; padding: 10px 16px; color: var(--on-accent); background: var(--accent); font-size: 14px; }
.tabs { gap: clamp(12px, 5vw, 28px); margin: 16px 0 22px; border-bottom: 1px solid var(--line); font-size: 15px; }
.tab { position: relative; padding: 10px 0 13px; white-space: nowrap; }
.tab[aria-pressed=true] { font-weight: 650; color: var(--ink); }
.tab::after { content: ''; position: absolute; inset: auto 5% -1px; height: 3px; background: var(--ink); border-radius: 3px; transform: scaleX(0); transition: transform .24s ease; }
.tab[aria-pressed=true]::after { transform: scaleX(1); }
.options { margin-left: auto; white-space: nowrap; gap: 5px; font-size: 13px; min-height: 40px; }
.options-body { padding: 16px; border-radius: 15px; background: var(--soft); margin: 0 0 16px; font-size: 13px; line-height: 1.7; color: var(--muted); }
.options-body a, label { color: var(--ink); font-weight: 600; gap: 6px; }
input { accent-color: var(--accent); }
[role=alert], .stale { padding: 12px; border-radius: 12px; background: var(--accent-soft); font-size: 14px; }
.hint, .empty { color: var(--muted); font-size: 14px; text-align: center; }
.empty { padding: 36px 0; }
.empty h2 { color: var(--ink); margin-top: 22px; font-size: 18px; }
.empty img { width: 220px; max-width: 90%; border-radius: 0 0 42px 0; }
.letter { background: var(--surface); border-radius: 20px; border: 1px solid var(--soft); box-shadow: 0 6px 24px #41290e08; overflow: hidden; }
.cover { position: relative; isolation: isolate; padding: 23px clamp(18px,4vw,30px); background: var(--soft); overflow: hidden; }
.cover img { position: absolute; bottom: 0; right: 0; height: auto; width: min(62%,312px); z-index: -1; }
.cover h2 { font-size: clamp(20px, 4vw, 26px); margin-bottom: 6px; font-family: 'Songti SC','SimSun',serif; }
.cover span { font-size: 12px; color: var(--muted); }
@media (max-width: 480px) { .cover img { max-width: 55%; } }
.body { padding: 20px clamp(18px,4vw,30px) 8px; }
.md { font-size: 15px; line-height: 1.95; overflow-wrap: anywhere; letter-spacing: .02em; }
.md :deep(h2) { margin: 0 0 12px; font-size: 19px; line-height: 1.55; }
.md :deep(h3), .md :deep(h4), .md :deep(h5) { margin: 20px 0 4px; font-size: 16px; }
.md :deep(p), .md :deep(ul), .md :deep(blockquote) { margin: 0 0 14px; }
.md :deep(ul) { padding-left: 20px; }
.md :deep(li)::marker { color: var(--faint); }
.md :deep(blockquote) { border-left: 3px solid var(--line); color: var(--muted); padding-left: 12px; }
.md :deep(code) { background: var(--soft); font-size: 13px; }
footer { border-top: 1px solid var(--soft); margin-top: 20px; font-size: 12px; color: var(--muted); gap: 0 14px; flex-wrap: wrap; padding-top: 5px; }
details { margin-right: auto; }
summary, footer button { cursor: pointer; padding: 10px 0; }
footer button:last-child:hover { color: #cb6448; }
.row { width: 100%; text-align: left; min-height: 54px; gap: 10px; font-size: 14px; color: var(--ink); }
.archive { font-weight: 600; margin-top: 12px; font-size: 15px; }
.arrow { margin-left: auto; transition: transform .2s; }
[aria-expanded=true] .arrow { transform: rotate(180deg); }
.past { border-top: 1px solid var(--line); }
.past .body { padding: 6px 0 12px; }
.past small { color: var(--muted); margin-left: auto; }
.past .arrow { margin-left: 0; }
.more { display: block; font-size: 14px; padding: 14px; margin: auto; }
@media (max-width: 370px) {
  .tabs { gap: 12px; font-size: 14px; }
  .cover img { width: 49%; }
  .cover { padding: 18px 14px; }
  .cover span { font-size: 11px; }
  footer details { width: 100%; }
  footer button { padding-top: 3px; }
  footer button:first-of-type { margin-left: auto; }
  .primary { padding: 9px 12px; }
}
@media (prefers-reduced-motion: no-preference) {
  .reveal { animation: unfold .26s ease-out; }
  .cover img { animation: dawn .6s ease-out; }
}
@keyframes unfold { from { opacity: 0; transform: translateY(5px); } }
@keyframes dawn { from { opacity: .4; transform: translateY(8px); } }
</style>
