<script setup lang="ts">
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

// 「高级」是隐藏入口：平时只有一个小小的「高级」按钮，点开才看见照片开关。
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


async function load() {
  loading.value = true
  error.value = ''
  try {
    reports.value = await api.reports(kind.value)
  } catch (err) {
    error.value = err instanceof ApiError ? err.message : '报告列表加载失败'
  } finally {
    loading.value = false
  }
}

async function generate() {
  busy.value = true
  error.value = ''
  try {
    const report = await api.generateReport(kind.value, false, includePhotos.value)
    replaceReport(report)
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
  else reports.value.unshift(fresh)
}

/** 报告周期的第一天（本地日期），交给后端当 anchor 用。 */
function periodAnchor(report: Report): string {
  const start = localDate(report.period_start)
  return `${start.getUTCFullYear()}-${pad(start.getUTCMonth() + 1)}-${pad(start.getUTCDate())}`
}

async function remove(report: Report) {
  if (!window.confirm(`删除${kindMeta.value.label}（${periodText(report)}）？`)) return
  try {
    await api.deleteReport(report.id)
    reports.value = reports.value.filter((item) => item.id !== report.id)
  } catch (err) {
    error.value = err instanceof ApiError ? err.message : '删除失败'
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

const emptyHint = computed(() => `还没有${kindMeta.value.label}。点右上角「生成${kindMeta.value.label}」试一份。`)

onMounted(async () => {
  await load()
  if (storedPhotos === null) {
    // 没在本机选过，就跟随设置里的「把照片一起给 AI」
    await loadPrefs()
    includePhotos.value = prefsSync().report_include_photos
  }
})
watch(kind, load)
</script>

<template>
  <section class="page">
    <header class="page-head">
      <div>
        <h1>报告</h1>
        <p class="sub">把记录交给 AI 写成回顾。默认只发文字，不发照片；每份报告可单独删除。</p>
      </div>
      <div class="head-actions">
        <button class="primary" :disabled="busy" @click="generate">
          {{ busy ? '生成中…' : `生成${kindMeta.label}（${kindMeta.single}）` }}
        </button>
      </div>
    </header>

    <div class="tabs">
      <button
        v-for="item in KINDS"
        :key="item.key"
        class="tab"
        :class="{ active: item.key === kind }"
        @click="kind = item.key"
      >
        {{ item.label }}
      </button>
      <button class="adv-toggle" :aria-expanded="advOpen" @click="advOpen = !advOpen">高级</button>
    </div>

    <div v-if="advOpen" class="adv-body">      <label class="adv-line">
        <input v-model="includePhotos" type="checkbox" />
        <span>生成时把照片一起发给模型</span>
      </label>
      <p class="adv-hint">
        默认关闭。开了之后每份最多带 8 张缩略图，模型会据此描述画面，费用比纯文字高一些；
        关掉后只发文字，照片不出本机。
      </p>
    </div>

    <p v-if="error" class="error">
      {{ error }}
      <span v-if="error.includes('API Key')" class="error-hint">
        在 <code>backend/.env</code> 里加一行 <code>DEEPSEEK_API_KEY=你的 key</code>，然后重启后端。
      </span>
    </p>

    <p v-if="loading" class="hint">读取中…</p>
    <p v-else-if="!reports.length && !error" class="hint">{{ emptyHint }}</p>

    <article v-for="report in reports" :key="report.id" class="card">
      <header class="card-head">
        <b class="period">{{ periodText(report) }}</b>
        <span class="badge" :class="report.status">{{ statusText(report.status) }}</span>
        <span class="gen">生成于 {{ generatedText(report) }}</span>
        <span v-if="report.stale" class="badge stale">{{ report.source_entry_count }} 条时生成 · 有新记录</span>
        <span class="grow"></span>
        <span v-if="report.status === 'done'" class="meta">
          {{ report.tokens_out }} tokens · {{ report.model }}
        </span>
        <button v-if="report.stale" class="link strong" :disabled="busy" @click="update(report)">
          更新
        </button>
        <button
          v-else-if="report.status === 'done'"
          class="link"
          :disabled="busy"
          @click="regenerate(report)"
        >
          重新生成
        </button>
        <button
          v-else-if="report.status === 'failed'"
          class="link strong"
          :disabled="busy"
          @click="regenerate(report)"
        >
          重试
        </button>
        <button class="link" @click="remove(report)">删除</button>
      </header>

      <div v-if="report.status === 'done'" class="md" v-html="renderMarkdown(report.content_md)"></div>
      <p v-else class="hint">{{ report.error || '正在生成，稍后刷新看看。' }}</p>
    </article>

    <p class="foot">
      模型 {{ 'deepseek-flash' }}，日报约 0.002 元、月报年报约 0.02 元。报告可以重复生成，同一周期只保留一份。
    </p>
    <p class="foot">
      自动生成：日报次日、周报下周一、月报次月 1 号、年报次年 1 月 1 号；时间与开关在
      <router-link to="/settings">设置 → 报告</router-link> 里改（默认 00:01）。那天没有记录就跳过。
    </p>
  </section>
</template>

<style scoped>
.page {
  max-width: 680px;
  margin: 0 auto;
  padding: 18px 14px 40px;
}

.page-head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  justify-content: space-between;
  gap: 12px;
  row-gap: 8px;
}

h1 {
  margin: 0;
  font-size: 22px;
  color: var(--ink);
}

.sub {
  margin: 4px 0 0;
  font-size: 12.5px;
  color: var(--faint);
  line-height: 1.5;
}

.head-actions {
  margin-left: auto;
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

.primary:disabled {
  opacity: 0.6;
  cursor: default;
}

.tabs {
  display: flex;
  gap: 6px;
  margin: 16px 0 14px;
}

.tab {
  padding: 6px 14px;
  border: 1px solid #ece2d6;
  border-radius: 999px;
  background: var(--surface);
  color: var(--muted);
  font-size: 13px;
  cursor: pointer;
}

.tab.active {
  background: var(--accent, var(--ink));
  border-color: var(--accent, var(--ink));
  color: var(--on-accent);
}

/* 隐藏入口：平时只是个几乎不显眼的小按钮 */
.adv-toggle {
  margin-left: auto;
  padding: 6px 10px;
  border: none;
  background: transparent;
  color: #c4b5a6;
  font-size: 12px;
  cursor: pointer;
}
.adv-toggle:hover {
  color: #8a7768;
  text-decoration: underline;
}

.adv-body {
  margin: -4px 0 14px;
  padding: 12px 14px;
  border: 1px dashed #e5d9ca;
  border-radius: 12px;
  background: #fdfaf6;
}
.adv-line {
  display: flex;
  align-items: center;
  gap: 8px;
  color: #5d4a3a;
  font-size: 13px;
  cursor: pointer;
}
.adv-hint {
  margin: 8px 0 0;
  color: var(--faint);
  font-size: 12px;
  line-height: 1.7;
}

.error {
  margin: 0 0 12px;
  padding: 10px 12px;
  border-radius: 10px;
  background: var(--soft);
  color: #b4452f;
  font-size: 13px;
  line-height: 1.6;
}

.error-hint {
  display: block;
  margin-top: 4px;
  color: #8a5a4a;
}

.hint {
  color: var(--faint);
  font-size: 13px;
  line-height: 1.7;
}

.card {
  margin-bottom: 14px;
  padding: 14px 16px;
  border: 1px solid var(--soft);
  border-radius: 14px;
  background: var(--surface);
}

.card-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 8px;
  margin-bottom: 8px;
}

/* 手机上这一行挤了「周期 / 状态 / 生成时间 / 新记录角标 / tokens / 三个按钮」，
   不允许换行时每个字都被压成一行——统统 nowrap，挤不下就整块换行。 */
.period,
.badge,
.gen,
.meta {
  white-space: nowrap;
}

.period {
  color: var(--ink);
  font-size: 14px;
}

.badge {
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11.5px;
  background: #f3ece2;
  color: #8a7663;
}

.gen {
  font-size: 11.5px;
  color: var(--faint);
  font-variant-numeric: tabular-nums;
}

.badge.done {
  background: #eaf3ea;
  color: #4b7a4b;
}

.badge.failed {
  background: var(--soft);
  color: #b4452f;
}

.badge.stale {
  background: #fdf5e6;
  color: #a87a2c;
}

.link.strong {
  color: #7a5a2c;
  font-weight: 600;
}

.link.strong:disabled {
  opacity: 0.5;
  cursor: default;
}

.grow {
  flex: 1;
}

.meta {
  font-size: 11.5px;
  color: var(--faint);
}


.link {
  border: none;
  background: none;
  color: var(--faint);
  font-size: 12px;
  cursor: pointer;
}

.link:hover {
  color: #b4452f;
}

.md {
  color: #4a3a2c;
  font-size: 14.5px;
  line-height: 1.85;
}

.md :deep(h2) {
  margin: 4px 0 10px;
  font-size: 17px;
  color: var(--ink);
}

.md :deep(h3),
.md :deep(h4),
.md :deep(h5) {
  margin: 12px 0 6px;
  font-size: 15px;
  color: var(--ink);
}

.md :deep(p) {
  margin: 0 0 10px;
}

.md :deep(ul) {
  margin: 0 0 10px;
  padding-left: 20px;
}

.md :deep(li) {
  margin: 2px 0;
}

.md :deep(blockquote) {
  margin: 0 0 10px;
  padding-left: 12px;
  border-left: 3px solid #ece2d6;
  color: var(--muted);
}

.md :deep(code) {
  padding: 1px 5px;
  border-radius: 5px;
  background: var(--soft);
  font-size: 13px;
}

.foot {
  margin-top: 18px;
  font-size: 12px;
  color: var(--faint);
  line-height: 1.7;
}
</style>
