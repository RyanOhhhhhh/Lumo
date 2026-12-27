<script setup lang="ts">
import { onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { api, ApiError, userKey, token } from '../api'
import { readPending, updatePending, queuedItems, type QueuedItem } from '../pending'
import { publish } from '../publication'

const props = defineProps<{ locked: boolean }>()
const prefix = userKey('queue.')
const rows = ref<QueuedItem[]>([])
const busy = ref(false)
const active = ref('')
const message = ref('')
const preview = ref<{ owner: string; text: string; urls: string[] }>()
const session = token.get()
let disposed = false
let revision = 0
let previewRevision = 0
let reconnect = false
const channel = typeof BroadcastChannel === 'function' ? new BroadcastChannel(prefix) : null

function current() {
  return !disposed && !!session && token.get() === session && userKey('queue.') === prefix
}
function closePreview() {
  previewRevision++
  preview.value?.urls.forEach(url => URL.revokeObjectURL(url))
  preview.value = undefined
}
async function show(row: QueuedItem) {
  const opened = preview.value?.owner === row.owner
  closePreview()
  if (opened) return
  const start = previewRevision
  try {
    const data = await readPending(row.owner)
    if (!current() || props.locked || start !== previewRevision || !data) return
    preview.value = {
      owner: row.owner, text: String(data.state.payload.content ?? ''),
      urls: data.state.photos.map(p => URL.createObjectURL(p.file))
    }
  } catch { message.value = '无法读取这条待发记录' }
}
async function refresh() {
  const start = ++revision
  const list = await queuedItems(prefix)
  if (current() && start === revision) {
    rows.value = list
    if (!list.some(r => r.owner === preview.value?.owner)) closePreview()
  }
  return list
}
function reload() {
  void refresh().catch(() => { message.value = '无法读取本机待发队列' })
}
function changed() {
  channel?.postMessage('refresh')
  reload()
}
function failureText(err: unknown) {
  if (err instanceof ApiError) {
    if (err.status === 413) return '照片过大，请检查原图'
    if (err.status === 429) return '请求过于频繁，请稍后重试'
    if (err.status >= 400 && err.status < 500) return err.message
  }
  return '暂时未能发送，可从上次进度重试'
}
type Action = 'all' | 'resume' | 'single' | 'remove'
async function run(action: Action, owner = '') {
  if (busy.value || props.locked || !current()) return
  if (action === 'remove' && !confirm('移除这条待发副本？服务器已收到的部分仍会保留。')) return
  if (action !== 'remove' && !navigator.onLine) {
    if (action !== 'resume') message.value = '当前离线，恢复联网后将继续'
    return
  }
  busy.value = true
  message.value = ''
  async function process() {
    const list = await refresh()
    for (const row of list) {
      if (owner && row.owner !== owner) continue
      if (action === 'resume' && (!row.resume || row.failure)) continue
      if (!current() || props.locked) break
      const data = await readPending(row.owner)
      if (!current() || props.locked) break
      if (!data) continue
      const state = data.state
      active.value = row.owner
      if (action !== 'remove') {
        try {
          await publish(state, api, () => {}, async () => {
            if (!current() || !await updatePending(row.owner, state)) throw Error()
            changed()
            if (!current()) throw Error()
          })
        } catch (err) {
          if (!current()) break
          await updatePending(row.owner, state, false, failureText(err))
          changed()
          if (!navigator.onLine || (err instanceof ApiError && [401, 429].includes(err.status))) break
          continue
        }
      }
      if (!current()) break
      await updatePending(row.owner, state, true)
      changed()
    }
  }
  try {
    // 同账号多个标签页串行读取最新进度；旧浏览器沿用服务端幂等请求键。
    if (navigator.locks) {
      await navigator.locks.request(prefix, { ifAvailable: true }, async lock => {
        if (lock) await process()
        else if (action === 'remove' || action === 'single') message.value = '其他页面正在发送，请稍后重试'
      })
    } else await process()
    await refresh()
  } catch { message.value = '无法更新本机队列，请检查浏览器存储后重试' }
  finally {
    busy.value = false
    active.value = ''
    if (reconnect && current() && !props.locked) online()
  }
}
function online() {
  reconnect = busy.value || props.locked
  if (!reconnect) void run('all')
}
function offline() { message.value = '' }
watch(() => props.locked, locked => {
  if (locked) closePreview()
  else if (reconnect) online()
  else void run('resume')
})
onMounted(() => {
  window.addEventListener('online', online)
  window.addEventListener('offline', offline)
  window.addEventListener('lumo-enqueue', changed)
  if (channel) channel.onmessage = () => {
    message.value = ''
    reload()
  }
  if (props.locked || !navigator.onLine) reload()
  else void run('resume')
})
onBeforeUnmount(() => {
  disposed = true
  closePreview()
  channel?.close()
  window.removeEventListener('online', online)
  window.removeEventListener('offline', offline)
  window.removeEventListener('lumo-enqueue', changed)
})
</script>
<template>
  <details v-if="rows.length || message" class="outbox">
    <summary>本机待发 {{ rows.length }} 条 · {{ message || (busy ? '正在处理…' : rows.some(r => r.failure) ? '有记录需要重试' : '本页恢复联网时自动发送') }}</summary>
    <button :disabled="busy" @click="run('all')">全部发送</button>
    <article v-for="(row, i) in rows" :key="row.owner">
      <strong>第 {{ i + 1 }} 条 · {{ new Date(Number(row.owner.slice(prefix.length).split('-')[0])).toLocaleString() }}</strong>
      <p role="status">{{ active === row.owner ? '处理中' : row.entryId ? '正文已保存' : '等待发送' }}
        <span v-if="row.total"> · 照片 {{ row.uploaded }}/{{ row.total }}</span>
      </p>
      <p class="reason" v-if="row.failure">{{ row.failure }}</p>
      <button @click="show(row)">{{ preview?.owner === row.owner ? '收起' : '预览' }}</button>
      <button :disabled="busy" @click="run('single', row.owner)">{{ row.failure ? '重试这条' : '发送这条' }}</button>
      <button :disabled="busy" @click="run('remove', row.owner)">移除</button>
      <div v-if="preview && preview.owner === row.owner" class="preview">
        <p>{{ preview.text }}</p>
        <img v-for="(url, n) in preview.urls" :key="url" :src="url" loading="lazy" :alt="'待发照片 ' + (n+1)" />
      </div>
    </article>
  </details>
</template>
<style scoped>
.outbox { margin:12px 16px; background:var(--soft); border-radius:14px; padding:12px; font-size:14px; overflow-wrap:anywhere; }
summary { cursor:pointer; }
article { border-top:1px solid #ac866644; padding:12px 0; }
p { margin:6px 0; }
button { margin:8px 6px 4px 0; padding:8px 12px; border:1px solid #a9896755; border-radius:18px; }
.reason { color:#a23d23; }
.preview { white-space:pre-wrap; max-height:32vh; overflow:auto; }
img { width:76px; height:76px; object-fit:cover; border-radius:10px; margin:3px; }
</style>
