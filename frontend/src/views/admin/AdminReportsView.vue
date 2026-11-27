<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { adminApi, type AdminReportRow } from '../../admin'
import { dateTimeText } from '../../settings'
import AdminFilters from './AdminFilters.vue'

const rows = ref<AdminReportRow[]>([])
const total = ref(0)
const page = ref(1)
const size = 20
const kind = ref('')
const filterUser = ref<number | null>(null)
const start = ref('')
const end = ref('')
const loading = ref(false)
const error = ref('')
const notice = ref('')

const KIND_LABEL: Record<string, string> = {
  daily: '日报',
  weekly: '周报',
  monthly: '月报',
  yearly: '年报'
}

const pages = () => Math.max(1, Math.ceil(total.value / size))

async function load() {
  loading.value = true
  error.value = ''
  try {
    const data = await adminApi.reports({
      kind: kind.value || undefined,
      user_id: filterUser.value,
      start: start.value || undefined,
      end: end.value || undefined,
      page: page.value,
      size
    })
    rows.value = data.items
    total.value = data.total
  } catch (err) {
    error.value = err instanceof Error ? err.message : '加载失败'
  } finally {
    loading.value = false
  }
}

function search() {
  page.value = 1
  load()
}

function goto(next: number) {
  if (next < 1 || next > pages()) return
  page.value = next
  load()
}

async function remove(row: AdminReportRow) {
  if (!window.confirm(`删掉 ${row.username ?? '#' + row.user_id} 的这份${KIND_LABEL[row.kind] ?? row.kind}？用户的报告页会少一条，流水记录保留。`)) return
  try {
    await adminApi.deleteReport(row.id)
    notice.value = `报告 #${row.id} 已删除`
    await load()
  } catch (err) {
    error.value = err instanceof Error ? err.message : '删除失败'
  }
}

onMounted(load)
</script>

<template>
  <header class="adm-head">
    <div>
      <h1>报告</h1>
      <p>AI 生成的回顾；删掉只影响这一份，生成流水（token 统计）不受影响。</p>
    </div>
    <button class="adm-btn" type="button" @click="load">刷新</button>
  </header>

  <p v-if="error" class="adm-error">{{ error }}</p>
  <p v-if="notice" class="adm-note" style="border: 0; padding: 0 0 12px">{{ notice }}</p>

  <div class="adm-panel">
    <AdminFilters
      v-model:user="filterUser"
      v-model:start="start"
      v-model:end="end"
      @apply="search"
    />
    <div class="adm-toolbar">
      <select v-model="kind" @change="search">
        <option value="">全部类型</option>
        <option value="daily">日报</option>
        <option value="weekly">周报</option>
        <option value="monthly">月报</option>
        <option value="yearly">年报</option>
      </select>
      <span style="font-size: 12px; color: var(--faint)">共 {{ total }} 份</span>
    </div>

    <p v-if="loading" class="adm-empty">加载中…</p>
    <table v-else class="adm-table">
      <thead>
        <tr>
          <th>谁</th>
          <th>类型</th>
          <th>周期</th>
          <th>状态</th>
          <th>token</th>
          <th>更新</th>
          <th>摘要</th>
          <th></th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="row in rows" :key="row.id">
          <td class="muted">{{ row.username ? '@' + row.username : '#' + row.user_id }}</td>
          <td>{{ KIND_LABEL[row.kind] ?? row.kind }}</td>
          <td class="num muted">{{ row.period_start.slice(0, 10) }} → {{ row.period_end.slice(0, 10) }}</td>
          <td>
            <span class="adm-tag" :class="{ deleted: row.status === 'failed' }">
              {{ row.status === 'done' ? '已完成' : row.status === 'failed' ? '失败' : row.status }}
            </span>
          </td>
          <td class="num">{{ (row.tokens_in + row.tokens_out).toLocaleString() }}</td>
          <td class="num muted">{{ dateTimeText(row.updated_at, 480) }}</td>
          <td class="muted" style="max-width: 300px">{{ row.excerpt || '（空）' }}</td>
          <td class="num">
            <button class="adm-btn danger" type="button" @click="remove(row)">删</button>
          </td>
        </tr>
        <tr v-if="!rows.length">
          <td colspan="8" class="adm-empty">还没有报告</td>
        </tr>
      </tbody>
    </table>

    <div class="adm-pager">
      <span>第 {{ page }} / {{ pages() }} 页</span>
      <span>
        <button class="adm-btn" type="button" :disabled="page <= 1" @click="goto(page - 1)">上一页</button>
        <button class="adm-btn" type="button" style="margin-left: 6px" :disabled="page >= pages()" @click="goto(page + 1)">下一页</button>
      </span>
    </div>
  </div>
</template>
