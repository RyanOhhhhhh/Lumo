<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { adminApi, type AdminEntryRow, type EntryState } from '../../admin'
import type { Media } from '../../api'
import { dateTimeText } from '../../settings'
import AdminFilters from './AdminFilters.vue'

const route = useRoute()
const rows = ref<AdminEntryRow[]>([])
const total = ref(0)
const page = ref(1)
const size = 20
const q = ref('')
const state = ref<'all' | EntryState>(route.query.state === 'deleted' ? 'deleted' : 'all')
const userId = ref<number | null>(route.query.user_id ? Number(route.query.user_id) : null)
const filterUser = ref<number | null>(route.query.user_id ? Number(route.query.user_id) : null)
const start = ref('')
const end = ref('')
const loading = ref(false)
const error = ref('')
const notice = ref('')
const openId = ref<number | null>(null)
const previews = reactive<Record<number, Media[]>>({})

const pages = () => Math.max(1, Math.ceil(total.value / size))

async function load() {
  loading.value = true
  error.value = ''
  try {
    const data = await adminApi.entries({
      user_id: filterUser.value,
      q: q.value.trim() || undefined,
      state: state.value,
      start: start.value || undefined,
      end: end.value || undefined,
      page: page.value,
      size
    })
    rows.value = data.items
    total.value = data.total
    userId.value = filterUser.value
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

async function toggleOpen(row: AdminEntryRow) {
  if (openId.value === row.id) {
    openId.value = null
    return
  }
  openId.value = row.id
  if (!previews[row.id]) {
    try {
      previews[row.id] = await fetch(`/api/admin/entries/${row.id}/media`, {
        headers: { Authorization: `Bearer ${localStorage.getItem('liuguang.admin.token') ?? ''}` }
      }).then((r) => (r.ok ? r.json() : []))
    } catch {
      previews[row.id] = []
    }
  }
}

async function toggleHidden(row: AdminEntryRow) {
  try {
    await adminApi.patchEntry(row.id, { hidden: row.status !== 'hidden' })
    notice.value =
      row.status === 'hidden' ? `#${row.id} 已恢复显示` : `#${row.id} 已隐藏（用户在时间轴里看不到）`
    await load()
  } catch (err) {
    error.value = err instanceof Error ? err.message : '操作失败'
  }
}

async function softDelete(row: AdminEntryRow) {
  if (!window.confirm(`把 #${row.id} 标记为已删除？用户那边看不到，数据还在（可恢复）。`)) return
  try {
    await adminApi.patchEntry(row.id, { deleted: true })
    notice.value = `#${row.id} 已标记删除`
    await load()
  } catch (err) {
    error.value = err instanceof Error ? err.message : '操作失败'
  }
}

async function restore(row: AdminEntryRow) {
  try {
    await adminApi.patchEntry(row.id, { deleted: false, hidden: false })
    notice.value = `#${row.id} 已恢复`
    await load()
  } catch (err) {
    error.value = err instanceof Error ? err.message : '操作失败'
  }
}

async function hardDelete(row: AdminEntryRow) {
  if (!window.confirm(`彻底删除 #${row.id}？连同 ${row.media_count} 张照片的文件一起清掉，不可恢复。`)) return
  try {
    await adminApi.deleteEntry(row.id)
    openId.value = null
    notice.value = `#${row.id} 已彻底删除`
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
      <h1>记录</h1>
      <p>全部用户的记录。隐藏后用户在时间轴、地图、图库里都看不到，数据还在。</p>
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
      <input v-model="q" placeholder="搜正文或地点" @keyup.enter="search" />
      <select v-model="state" @change="search">
        <option value="all">全部状态</option>
        <option value="normal">正常</option>
        <option value="hidden">已隐藏</option>
        <option value="deleted">已删除</option>
      </select>
      <span v-if="filterUser" class="adm-tag">只看用户 #{{ filterUser }}</span>
      <button class="adm-btn" type="button" @click="search">搜索</button>
      <span style="font-size: 12px; color: var(--faint)">共 {{ total }} 条</span>
    </div>

    <p v-if="loading" class="adm-empty">加载中…</p>
    <table v-else class="adm-table">
      <thead>
        <tr>
          <th style="width: 46px"></th>
          <th>内容</th>
          <th>谁</th>
          <th>时间</th>
          <th>地点</th>
          <th>图</th>
          <th>状态</th>
          <th>操作</th>
        </tr>
      </thead>
      <tbody>
        <template v-for="row in rows" :key="row.id">
          <tr>
            <td>
              <img v-if="row.thumb_url" class="adm-thumb" :src="row.thumb_url" alt="" loading="lazy" />
              <div v-else class="adm-thumb" />
            </td>
            <td style="max-width: 320px">
              <button
                type="button"
                style="padding: 0; border: 0; background: none; text-align: left; font: inherit; color: inherit; cursor: pointer"
                @click="toggleOpen(row)"
              >
                #{{ row.id }} {{ row.content || '（只有图片）' }}
              </button>
            </td>
            <td class="muted">{{ row.username ? '@' + row.username : '#' + row.user_id }}</td>
            <td class="num muted">{{ dateTimeText(row.happened_at, row.happened_tz_offset) }}</td>
            <td class="muted" style="max-width: 180px">{{ row.place_name || '—' }}</td>
            <td class="num">{{ row.media_count }}</td>
            <td>
              <span class="adm-tag" :class="row.status">
                {{ row.status === 'normal' ? '正常' : row.status === 'hidden' ? '隐藏' : '已删' }}
              </span>
            </td>
            <td class="num">
              <button class="adm-btn" type="button" @click="toggleHidden(row)">
                {{ row.status === 'hidden' ? '恢复显示' : '隐藏' }}
              </button>
              <button
                v-if="row.status !== 'deleted'"
                class="adm-btn danger"
                type="button"
                style="margin-left: 6px"
                @click="softDelete(row)"
              >
                删
              </button>
              <button v-else class="adm-btn" type="button" style="margin-left: 6px" @click="restore(row)">
                恢复
              </button>
              <button
                class="adm-btn danger"
                type="button"
                style="margin-left: 6px"
                @click="hardDelete(row)"
              >
                彻底删
              </button>
            </td>
          </tr>
          <tr v-if="openId === row.id">
            <td colspan="8" style="background: var(--soft)">
              <div style="padding: 8px 4px">
                <div style="font-size: 13px; white-space: pre-wrap; line-height: 1.8">
                  {{ row.content || '（没有文字）' }}
                </div>
                <div style="font-size: 11.5px; color: var(--faint); margin-top: 6px">
                  记录 #{{ row.id }} · 用户 #{{ row.user_id }} · 创建于
                  {{ dateTimeText(row.created_at, 480) }}
                </div>
                <div v-if="(previews[row.id] ?? []).length" class="adm-grid" style="padding: 10px 0 0">
                  <figure v-for="m in previews[row.id]" :key="m.id">
                    <a :href="m.original_url" target="_blank" rel="noreferrer">
                      <img :src="m.thumb_url" alt="" loading="lazy" />
                    </a>
                    <figcaption>{{ m.width }}×{{ m.height }} · #{{ m.id }}</figcaption>
                  </figure>
                </div>
                <p v-else style="font-size: 12px; color: var(--faint); padding-top: 8px">
                  这条没有照片。
                </p>
              </div>
            </td>
          </tr>
        </template>
        <tr v-if="!rows.length">
          <td colspan="8" class="adm-empty">没有匹配的记录</td>
        </tr>
      </tbody>
    </table>

    <div class="adm-pager">
      <span>第 {{ page }} / {{ pages() }} 页</span>
      <span>
        <button class="adm-btn" type="button" :disabled="page <= 1" @click="goto(page - 1)">上一页</button>
        <button
          class="adm-btn"
          type="button"
          style="margin-left: 6px"
          :disabled="page >= pages()"
          @click="goto(page + 1)"
        >
          下一页
        </button>
      </span>
    </div>
  </div>
</template>
