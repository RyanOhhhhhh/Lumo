<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { adminApi, formatBytes, type AdminMediaRow } from '../../admin'
import { dateTimeText } from '../../settings'
import AdminFilters from './AdminFilters.vue'

const rows = ref<AdminMediaRow[]>([])
const total = ref(0)
const bytesTotal = ref(0)
const page = ref(1)
const size = 40
const filterUser = ref<number | null>(null)
const start = ref('')
const end = ref('')
const loading = ref(false)
const error = ref('')
const notice = ref('')
const viewer = ref<AdminMediaRow | null>(null)

const pages = () => Math.max(1, Math.ceil(total.value / size))

async function load() {
  loading.value = true
  error.value = ''
  try {
    const data = await adminApi.media({
      user_id: filterUser.value,
      start: start.value || undefined,
      end: end.value || undefined,
      page: page.value,
      size
    })
    rows.value = data.items
    total.value = data.total
    bytesTotal.value = data.bytes_total
  } catch (err) {
    error.value = err instanceof Error ? err.message : '加载失败'
  } finally {
    loading.value = false
  }
}

function goto(next: number) {
  if (next < 1 || next > pages()) return
  page.value = next
  load()
}

async function remove(row: AdminMediaRow) {
  if (!window.confirm(`删掉照片 #${row.id}（${formatBytes(row.byte_size)}）？文件会一起删，不可恢复。`)) return
  try {
    await adminApi.deleteMedia(row.id)
    notice.value = `照片 #${row.id} 已删除`
    if (viewer.value?.id === row.id) viewer.value = null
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
      <h1>照片</h1>
      <p>全站照片，按上传顺序倒序；占用 {{ formatBytes(bytesTotal) }}（这是全部照片的合计）。</p>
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
      @apply="page = 1; load()"
    />
    <div class="adm-panel-head">
      <span>共 {{ total }} 张 · {{ formatBytes(bytesTotal) }}</span>
      <span style="font-size: 12px; color: var(--faint)">点图看大图，右上角 × 删掉</span>
    </div>

    <p v-if="loading" class="adm-empty">加载中…</p>
    <div v-else-if="rows.length" class="adm-grid">
      <figure v-for="row in rows" :key="row.id">
        <img :src="row.thumb_url" alt="" loading="lazy" @click="viewer = row" />
        <button class="kill" type="button" title="删除这张" @click.stop="remove(row)">×</button>
        <figcaption :title="row.place_name || ''">
          {{ row.username ? '@' + row.username : '#' + row.user_id }} ·
          {{ row.entry_happened_at ? dateTimeText(row.entry_happened_at, row.entry_tz_offset).slice(5, 16) : '—' }}
        </figcaption>
      </figure>
    </div>
    <p v-else class="adm-empty">还没有照片</p>

    <div class="adm-pager">
      <span>第 {{ page }} / {{ pages() }} 页</span>
      <span>
        <button class="adm-btn" type="button" :disabled="page <= 1" @click="goto(page - 1)">上一页</button>
        <button class="adm-btn" type="button" style="margin-left: 6px" :disabled="page >= pages()" @click="goto(page + 1)">下一页</button>
      </span>
    </div>
  </div>

  <div
    v-if="viewer"
    style="position: fixed; inset: 0; background: rgba(20, 14, 9, 0.86); display: grid; place-items: center; z-index: 50; padding: 24px"
    @click.self="viewer = null"
  >
    <div style="max-width: 900px; width: 100%">
      <img :src="viewer.display_url" alt="" style="width: 100%; max-height: 72vh; object-fit: contain; border-radius: 12px" />
      <div style="color: #f4e9dc; font-size: 12.5px; margin-top: 10px; line-height: 1.8">
        照片 #{{ viewer.id }} · 用户 {{ viewer.username ? '@' + viewer.username : '#' + viewer.user_id }} ·
        记录 #{{ viewer.entry_id }}<br />
        {{ viewer.entry_happened_at ? dateTimeText(viewer.entry_happened_at, viewer.entry_tz_offset) : '—' }}
        · {{ viewer.place_name || '没定位' }} · {{ viewer.width }}×{{ viewer.height }} ·
        {{ formatBytes(viewer.byte_size) }}
      </div>
      <div style="margin-top: 12px; display: flex; gap: 8px">
        <a class="adm-btn" :href="viewer.display_url" target="_blank" rel="noreferrer">看原图</a>
        <button class="adm-btn danger" type="button" @click="remove(viewer)">删除这张</button>
        <button class="adm-btn" type="button" @click="viewer = null">关闭</button>
      </div>
    </div>
  </div>
</template>
