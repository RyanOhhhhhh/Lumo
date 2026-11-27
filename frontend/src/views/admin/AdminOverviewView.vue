<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { adminApi, formatBytes, type AdminEntryRow, type AdminOverview } from '../../admin'
import { dateTimeText } from '../../settings'

const data = ref<AdminOverview | null>(null)
const recentEntries = ref<AdminEntryRow[]>([])
const loading = ref(true)
const error = ref('')

const maxEntries = computed(() => Math.max(1, ...(data.value?.recent ?? []).map((r) => r.entries)))
const maxMedia = computed(() => Math.max(1, ...(data.value?.recent ?? []).map((r) => r.media)))

const firstDay = computed(() => data.value?.recent[0]?.day.slice(5) ?? '')
const lastDay = computed(() => data.value?.recent.at(-1)?.day.slice(5) ?? '')

/** 每根柱子按自己那组最大值折算成像素高；0 值只留一条 2px 的底线，不显得像有数据 */
function barHeight(value: number, max: number, px: number) {
  if (!value) return '2px'
  return `${Math.max(4, Math.round((value / max) * px))}px`
}

function barOpacity(value: number, base = 0.75) {
  return value ? base : 0.12
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    const [overview, entries] = await Promise.all([
      adminApi.overview(),
      adminApi.entries({ page: 1, size: 5 })
    ])
    data.value = overview
    recentEntries.value = entries.items
  } catch (err) {
    error.value = err instanceof Error ? err.message : '加载失败'
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<template>
  <header class="adm-head">
    <div>
      <h1>概览</h1>
      <p>全站数据一眼看完；数字是实时查库的。</p>
    </div>
    <button class="adm-btn" type="button" @click="load">刷新</button>
  </header>

  <p v-if="error" class="adm-error">{{ error }}</p>
  <p v-else-if="loading" class="adm-empty">加载中…</p>

  <template v-else-if="data">
    <div class="adm-cards">
      <div class="adm-card">
        <b>{{ data.users_active }} / {{ data.users_total }}</b>
        <span>活跃用户 / 全部</span>
      </div>
      <div class="adm-card">
        <b>{{ data.entries_total }}</b>
        <span>记录总数（隐藏 {{ data.entries_hidden }} · 已删 {{ data.entries_deleted }}）</span>
      </div>
      <div class="adm-card">
        <b>{{ data.media_total }}</b>
        <span>照片总数 · {{ formatBytes(data.media_bytes) }}</span>
      </div>
      <div class="adm-card">
        <b>{{ data.reports_total }}</b>
        <span>报告 · 生成 {{ data.runs_total }} 次</span>
      </div>
      <div class="adm-card">
        <b>{{ (data.tokens_in + data.tokens_out).toLocaleString() }}</b>
        <span>累计 token（入 {{ data.tokens_in.toLocaleString() }} / 出 {{ data.tokens_out.toLocaleString() }}）</span>
      </div>
    </div>

    <div class="adm-panel" style="margin-bottom: 16px">
      <div class="adm-panel-head">
        <span>最近 14 天</span>
        <span style="font-size: 11.5px; color: var(--faint)">
          上 = 每天记录（最多 {{ maxEntries }} 条）· 下 = 每天照片（最多 {{ maxMedia }} 张）
        </span>
      </div>
      <div class="adm-bars">
        <div
          v-for="row in data.recent"
          :key="row.day"
          :style="{ height: barHeight(row.entries, maxEntries, 48), opacity: barOpacity(row.entries) }"
          :title="`${row.day} · ${row.entries} 条记录`"
        />
      </div>
      <div class="adm-bars" style="height: 40px; align-items: flex-end">
        <div
          v-for="row in data.recent"
          :key="`m-${row.day}`"
          :style="{ height: barHeight(row.media, maxMedia, 34), opacity: barOpacity(row.media, 0.32) }"
          :title="`${row.day} · ${row.media} 张照片`"
        />
      </div>
      <div class="adm-legend">
        <span>{{ firstDay }}</span>
        <span>{{ lastDay }}</span>
      </div>
    </div>

    <div class="adm-panel">
      <div class="adm-panel-head">
        <span>最近记录</span>
        <router-link :to="{ name: 'admin-entries' }" style="font-size: 12px">全部 →</router-link>
      </div>
      <table v-if="recentEntries.length" class="adm-table">
        <tbody>
          <tr v-for="row in recentEntries" :key="row.id">
            <td style="width: 46px">
              <img v-if="row.thumb_url" class="adm-thumb" :src="row.thumb_url" alt="" loading="lazy" />
              <div v-else class="adm-thumb" />
            </td>
            <td>
              <div>{{ row.content || '（只有图片）' }}</div>
              <div class="muted" style="font-size: 11px">
                {{ dateTimeText(row.happened_at, row.happened_tz_offset) }} ·
                {{ row.place_name || '没定位' }}
              </div>
            </td>
            <td class="num muted">{{ row.username ? '@' + row.username : '#' + row.user_id }}</td>
          </tr>
        </tbody>
      </table>
      <p v-else class="adm-empty">还没有记录</p>
    </div>
  </template>
</template>
