<script setup lang="ts">
import { ref, onMounted, onBeforeUnmount, nextTick } from 'vue'
import { token, userKey, type User } from '../api'

const props = defineProps<{ user: User }>()
const key = userKey('privacy.lock')
const enabled = ref(localStorage.getItem(key) === '1')
const locked = ref(enabled.value)
const panel = ref<HTMLDialogElement>()
const password = ref('')
const error = ref('')
const busy = ref(false)
let away = 0
let timer = 0
let revision = 0

function lock() {
  if (!enabled.value) return
  revision++
  password.value = ''
  locked.value = true
  document.querySelectorAll('video').forEach(v => v.pause())
  nextTick(() => { if (panel.value && !panel.value.open) panel.value.showModal() })
}
function visibility() {
  window.clearTimeout(timer)
  if (document.hidden) {
    away ||= Date.now()
    timer = window.setTimeout(lock, 600000)
  } else {
    if (away && Date.now() - away >= 600000) lock()
    away = 0
  }
}
function setting(event: StorageEvent) {
  if (event.key !== key) return
  enabled.value = event.newValue === '1'
  if (enabled.value) lock()
}
function toggle() {
  if (locked.value) return
  localStorage.setItem(key, enabled.value ? '0' : '1')
  enabled.value = !enabled.value
  if (enabled.value) lock()
}
async function unlock() {
  if (!password.value || busy.value) return
  const attempt = revision
  busy.value = true
  error.value = ''
  try {
    // Keep a failed unlock separate from the existing authenticated session.
    const response = await fetch('/api/auth/login', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ identifier: props.user.username || props.user.email, password: password.value }),
      signal: AbortSignal.timeout(15000)
    })
    if (response.status === 429) { error.value = '尝试太频繁，请稍后再试'; return }
    if (!response.ok || (await response.json()).user.id !== props.user.id) {
      error.value = '账号密码未通过验证'
      return
    }
    if (attempt !== revision || document.hidden) return
    panel.value?.close()
    locked.value = false
  } catch { error.value = '暂时无法验证，请联网重试' }
  finally { busy.value = false; password.value = '' }
}
onMounted(() => {
  if (enabled.value) lock()
  visibility()
  document.addEventListener('visibilitychange', visibility)
  window.addEventListener('storage', setting)
  window.addEventListener('pagehide', lock)
})
onBeforeUnmount(() => {
  revision++
  window.clearTimeout(timer)
  document.removeEventListener('visibilitychange', visibility)
  window.removeEventListener('storage', setting)
  window.removeEventListener('pagehide', lock)
})
</script>
<template>
  <div v-show="!locked" style="display:contents">
    <slot :locked="locked" :toggle="toggle" :enabled="enabled" :lock="lock" />
  </div>
  <dialog ref="panel" @cancel.prevent aria-label="隐私锁">
    <form @submit.prevent="unlock">
      <h2>留光 · 隐私锁</h2>
      <p>输入留光账号密码继续</p>
      <input v-model="password" type="password" autocomplete="current-password" required aria-label="账号密码" autofocus />
      <p v-if="error" role="alert">{{ error }}</p>
      <button :disabled="busy">{{ busy ? '验证中…' : '解锁' }}</button>
      <button type="button" @click="token.clear()">退出账号</button>
    </form>
  </dialog>
</template>
<style scoped>
dialog { color: #513f32; background: #fffaf2; border: none; border-radius: 20px; padding: 28px; }
dialog::backdrop { background: #f4efe6; }
input { display:block; width:100%; padding:10px; border-radius:10px; border:1px solid #cabaaa; }
button { padding:10px; margin-top:12px; }
</style>
