<script setup lang="ts">
import { onMounted, onBeforeUnmount, ref } from 'vue'
import { api, userKey, token } from '../api'
import { readPending, updatePending, queuedKeys } from '../pending'
import { publish } from '../publication'

const prefix = userKey('queue.')
const keys = ref<string[]>([])
const busy = ref(false)
const message = ref('')
let disposed = false
const session = token.get()
function check() {
  if (disposed || token.get() !== session || userKey('queue.') !== prefix) throw Error('会话已变更')
}
async function refresh() {
  try { keys.value = await queuedKeys(prefix) }
  catch { message.value = '无法读取本机待发队列' }
}
async function send() {
  if (busy.value || !navigator.onLine) return
  busy.value = true
  try {
    await refresh()
    for (const key of keys.value) {
      const pending = await readPending(key)
      check()
      if (!pending) continue
      message.value = '正在发送 · 剩余 ' + keys.value.length + ' 条'
      await publish(pending.state, api, () => {}, async () => {
        check()
        if (!await updatePending(key, pending.state)) throw Error('进度已变更')
        check()
      })
      check()
      await updatePending(key, pending.state, true)
      await refresh()
    }
    message.value = ''
  } catch { message.value = '待发已暂停，请检查网络后重试' }
  finally { busy.value = false }
}
async function cancel(key: string) {
  if (busy.value || !confirm('移除这条待发副本？已上传的部分仍会保留。')) return
  busy.value = true
  try {
    const pending = await readPending(key)
    if (pending) await updatePending(key, pending.state, true)
    await refresh()
    message.value = ''
  } finally { busy.value = false }
}
onMounted(() => {
  window.addEventListener('online', send)
  window.addEventListener('lumo-enqueue', refresh)
  void refresh()
})
onBeforeUnmount(() => {
  disposed = true
  window.removeEventListener('online', send)
  window.removeEventListener('lumo-enqueue', refresh)
})
</script>
<template>
  <details v-if="keys.length || message" class="outbox">
    <summary>本机待发 {{ keys.length }} 条 · {{ message || '本页恢复联网时自动发送' }}</summary>
    <button :disabled="busy" @click="send">立即发送</button>
    <p v-for="(key, i) in keys" :key="key">
      第 {{ i + 1 }} 条 · {{ new Date(Number(key.slice(prefix.length).split('-')[0])).toLocaleString() }}
      <button :disabled="busy" @click="cancel(key)">移除</button>
    </p>
  </details>
</template>
<style scoped>
.outbox { margin: 12px 16px; background: var(--soft); border-radius: 14px; padding: 10px; font-size: 14px; }
button { padding: 8px; }
</style>
