<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ApiError, api, type Billing, type Report } from '../api'
import { renderMarkdown } from '../md'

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
const includePhotos = ref(localStorage.getItem('liuguang.report.photos') === '1')
watch(includePhotos, (value) => {
  localStorage.setItem('liuguang.report.photos', value ? '1' : '0')
})

const kindMeta = computed(() => KINDS.find((k) => k.key === kind.value)!)

// 花销：余额是账户里的真实数字（DeepSeek /user/balance），花费是按价目表算的
const billing = ref<Billing | null>(null)

async function loadBilling() {
  try {
    billing.value = await api.billing()
  } catch {
    billing.value = null
  }
}

/** 钱：小额保留 4 位（一次日报才几厘钱），大额 2 位 */
function money(value: number | null | undefined): string {
  if (value === null || value === undefined) return '—'
  if (value === 0) return '0'
  if (Math.abs(value) < 0.01) return value.toFixed(4).replace(/0+$/, '')
  return value.toFixed(2)
}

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
    const index = reports.value.findIndex((item) => item.id === report.id)
    if (index >= 0) reports.value.splice(index, 1, report)
    else reports.value.unshift(report)
    void loadBilling()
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
    const fresh = await api.generateReport(report.kind, false, includePhotos.value)
    const index = reports.value.findIndex((item) => item.id === fresh.id)
    if (index >= 0) reports.value.splice(index, 1, fresh)
    void loadBilling()
  } catch (err) {
    error.value = err instanceof ApiError ? err.message : '更新失败，稍后再试'
  } finally {
    busy.value = false
  }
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

const emptyHint = computed(() => `还没有${kindMeta.value.label}。点右上角「生成${kindMeta.value.label}」试一份。`)

onMounted(() => {
  void load()
  void loadBilling()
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

    <div v-if="billing" class="billing">
      <span class="b-item">
        账户余额
        <b>{{ billing.balance === null ? '读不到' : `¥${money(billing.balance)}` }}</b>
      </span>
      <span class="b-sep">·</span>
      <span class="b-item">
        本月已花 <b>¥{{ money(billing.month_cost) }}</b>
        <span class="b-dim">（{{ billing.month_reports }} 份）</span>
      </span>
      <span class="b-sep">·</span>
      <span class="b-item">
        累计 <b>¥{{ money(billing.total_cost) }}</b>
        <span class="b-dim">（{{ billing.total_reports }} 份）</span>
      </span>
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
        <span v-if="report.stale" class="badge stale">{{ report.source_entry_count }} 条时生成 · 有新记录</span>
        <span class="grow"></span>
        <span v-if="report.status === 'done'" class="meta">
          <span v-if="report.cost_cny !== null" class="cost">¥{{ money(report.cost_cny) }} · </span>
          {{ report.tokens_out }} tokens · {{ report.model }}
        </span>
        <button v-if="report.stale" class="link strong" :disabled="busy" @click="update(report)">
          更新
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
      日报每天 00:01 自动生成「前一天」的（只生成一次，记录改过会在下次生成时更新）；周报、月报、年报不会自动生成，要自己点。
    </p>
    <p class="foot">
      金额说明：余额是账户里的真实数字；单份花费按官方价目表精算（缓存命中/未命中分开算），
      接口本身不返回金额。早期几份报告生成时还没有记录花费，显示为空。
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
  color: #3d2c1e;
}

.sub {
  margin: 4px 0 0;
  font-size: 12.5px;
  color: #9a8878;
  line-height: 1.5;
}

.head-actions {
  margin-left: auto;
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
  background: #fff;
  color: #7a6a5c;
  font-size: 13px;
  cursor: pointer;
}

.tab.active {
  background: #3d2c1e;
  border-color: #3d2c1e;
  color: #fff7ee;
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
  color: #9a8878;
  font-size: 12px;
  line-height: 1.7;
}

.error {
  margin: 0 0 12px;
  padding: 10px 12px;
  border-radius: 10px;
  background: #fdf0ec;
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
  color: #9a8878;
  font-size: 13px;
  line-height: 1.7;
}

.card {
  margin-bottom: 14px;
  padding: 14px 16px;
  border: 1px solid #f0e8de;
  border-radius: 14px;
  background: #fff;
}

.card-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}

.period {
  color: #3d2c1e;
  font-size: 14px;
}

.badge {
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11.5px;
  background: #f3ece2;
  color: #8a7663;
}

.badge.done {
  background: #eaf3ea;
  color: #4b7a4b;
}

.badge.failed {
  background: #fdf0ec;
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
  color: #b3a294;
}

/* 花销条：余额是真实数字，花费按价目表算 */
.billing {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 6px;
  margin: 0 0 12px;
  padding: 9px 12px;
  border-radius: 10px;
  background: #fbf6ef;
  color: #8a7767;
  font-size: 12.5px;
}

.billing .b-item b {
  color: #3d2c1e;
  font-weight: 600;
}

.billing .b-sep {
  color: #d8c9ba;
}

.billing .b-dim {
  color: #b3a294;
}

.cost {
  color: #8a7767;
}

.link {
  border: none;
  background: none;
  color: #b3a294;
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
  color: #3d2c1e;
}

.md :deep(h3),
.md :deep(h4),
.md :deep(h5) {
  margin: 12px 0 6px;
  font-size: 15px;
  color: #3d2c1e;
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
  color: #7a6a5c;
}

.md :deep(code) {
  padding: 1px 5px;
  border-radius: 5px;
  background: #f6f1ea;
  font-size: 13px;
}

.foot {
  margin-top: 18px;
  font-size: 12px;
  color: #b3a294;
  line-height: 1.7;
}
</style>
