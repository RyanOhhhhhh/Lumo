<script setup lang="ts">
import Outbox from './components/Outbox.vue'
import PrivateSession from './components/PrivateSession.vue'
import { computed, onBeforeUnmount, provide, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { api, token, type User } from './api'

const route = useRoute()
const user = ref<User | null>(null)
provide('account', user)
const accountError = ref(false)

/** 登录页不要导航栏 */
const bare = computed(() => Boolean(route.meta.bare))

async function loadMe() {
  if (!route.name || bare.value || !token.get()) return
  accountError.value = false
  try {
    user.value = await api.me()
  } catch {
    accountError.value = true
  }
}

// A cursor-only probe downloads no journal content. Never remount a form on focus.
let head = ''
let checking = false
const pendingRefresh = ref(false)
const generation = ref(0)
const canRefresh = computed(() => ['timeline', 'gallery', 'map', 'review'].includes(String(route.name)))
async function checkJournal() {
  const account = user.value?.id
  if (!account || checking || document.hidden || !navigator.onLine) return
  checking = true
  try {
    const latest = await api.journalHead()
    if (user.value?.id !== account || !latest) return
    if (head && latest !== head) pendingRefresh.value = true
    head = latest
  } catch { /* Offline reading must remain available. */ }
  finally { checking = false }
}
function refreshJournal() {
  if (!canRefresh.value) return
  api.refreshJournal()
  generation.value++
  pendingRefresh.value = false
}
watch(() => user.value?.id, () => {
  head = ''
  pendingRefresh.value = false
  void checkJournal()
})
watch(() => route.name, () => {
  if (pendingRefresh.value && canRefresh.value) refreshJournal()
}, { flush: 'pre' })
document.addEventListener('visibilitychange', checkJournal)
window.addEventListener('online', checkJournal)
window.addEventListener('pageshow', checkJournal)
onBeforeUnmount(() => {
  document.removeEventListener('visibilitychange', checkJournal)
  window.removeEventListener('online', checkJournal)
  window.removeEventListener('pageshow', checkJournal)
})

function logout() {
  token.clear()
}

/** 头像：点一下选图，右键回默认 */
const avatarInput = ref<HTMLInputElement | null>(null)
const avatarBusy = ref(false)
const avatarError = ref('')
const initial = computed(() => (user.value?.nickname || user.value?.username || '我').slice(0, 1))

function pickAvatar() {
  avatarInput.value?.click()
}

async function onAvatarChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  avatarBusy.value = true
  avatarError.value = ''
  try {
    user.value = await api.uploadAvatar(file)
  } catch (err) {
    avatarError.value = err instanceof Error ? err.message : '换头像失败，再试一次'
  } finally {
    avatarBusy.value = false
  }
}

async function resetAvatar() {
  if (!user.value || avatarBusy.value) return
  avatarBusy.value = true
  avatarError.value = ''
  try {
    await api.resetAvatar()
    await loadMe()
  } catch (err) {
    avatarError.value = err instanceof Error ? err.message : '恢复默认头像失败'
  } finally {
    avatarBusy.value = false
  }
}

watch(() => Boolean(route.name && !bare.value), (inside) => {
  if (inside) void loadMe()
  else user.value = null
}, { immediate: true })
</script>

<template>
  <router-view v-if="bare" />

  <PrivateSession v-else-if="user" :user="user" :key="user.id" v-slot="{ enabled, lock, toggle, locked }">
  <div class="shell">
    <aside class="sidebar">
      <router-link :to="{ name: 'timeline' }" class="brand">
        <img class="brand-mark" src="/mark.svg" alt="" />
        <span class="brand-name">留光</span>
        <span class="brand-slogan">把日子留下来</span>
      </router-link>

      <nav class="nav">
        <router-link :to="{ name: 'compose' }" class="nav-item" active-class="active">
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <path d="M12 20h9" />
            <path d="M16.5 3.5a2.1 2.1 0 0 1 3 3L7 19l-4 1 1-4Z" />
          </svg>
          <span>记录</span>
        </router-link>
        <router-link
          :to="{ name: 'timeline' }"
          class="nav-item"
          active-class="active"
          exact-active-class="active"
        >
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <circle cx="12" cy="12" r="9" />
            <path d="M12 7v5l3 2" />
          </svg>
          <span>时间轴</span>
        </router-link>
        <router-link :to="{ name: 'gallery' }" class="nav-item" active-class="active">
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <rect x="3" y="4" width="18" height="16" rx="2.5" />
            <circle cx="8.6" cy="9.4" r="1.7" />
            <path d="M4 17.5l4.6-4.3a1.6 1.6 0 0 1 2.2 0L15 17" />
            <path d="M14.2 14.6l1.6-1.5a1.6 1.6 0 0 1 2.2 0L21 16" />
          </svg>
          <span>图库</span>
        </router-link>
        <router-link :to="{ name: 'map' }" class="nav-item" active-class="active">
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <path d="M20 10c0 5-8 11-8 11S4 15 4 10a8 8 0 1 1 16 0Z" />
            <circle cx="12" cy="10" r="2.6" />
          </svg>
          <span>地图</span>
        </router-link>
        <router-link :to="{ name: 'reports' }" class="nav-item" active-class="active">
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <path d="M12 3v3M12 18v3M3 12h3M18 12h3M5.6 5.6l2.1 2.1M16.3 16.3l2.1 2.1M18.4 5.6l-2.1 2.1M7.7 16.3l-2.1 2.1" />
            <circle cx="12" cy="12" r="3.4" />
          </svg>
          <span>总结</span>
        </router-link>
        <router-link :to="{ name: 'settings' }" class="nav-item" active-class="active">
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <circle cx="12" cy="12" r="3.2" />
            <path d="M19.4 15a1.7 1.7 0 0 0 .3 1.9l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.9-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.9.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.9 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.9l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.9.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.9-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.9V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1Z" />
          </svg>
          <span>设置</span>
        </router-link>
      </nav>

      <div class="me">
        <button
          class="avatar"
          :class="{ busy: avatarBusy }"
          type="button"
          :title="user?.avatar_url ? '点一下换头像，右键恢复默认' : '点一下传头像'"
          @click="pickAvatar"
          @contextmenu.prevent="resetAvatar"
        >
          <img v-if="user?.avatar_url" :src="user.avatar_url" alt="头像" />
          <span v-else>{{ initial }}</span>
        </button>
        <input
          ref="avatarInput"
          class="avatar-file"
          type="file"
          accept="image/*"
          @change="onAvatarChange"
        />
        <div class="who">
          <b>{{ user?.nickname || '…' }}</b>
          <span v-if="avatarError" class="avatar-err">{{ avatarError }}</span>
          <span v-else-if="user?.username">@{{ user.username }}</span>
        </div>
        <button class="exit" title="退出登录" @click="logout">退出</button>
      </div>
    </aside>

    <main class="main">
      <div v-if="route.name === 'settings'" class="privacy-options">
        <button @click="toggle">{{ enabled ? '关闭隐私锁' : '开启隐私锁' }}</button>
        <button v-if="enabled" @click="lock">立即锁定</button>
        <small>本机网页重新打开或切到后台满 10 分钟后，需联网验证账号密码。仅遮挡页面。</small>
      </div>
      <Outbox :locked="locked" />
      <div v-if="pendingRefresh && canRefresh" class="sync-hint" role="status">
        记录有变化
        <button @click="refreshJournal">加载最新记录</button>
      </div>
      <router-view :key="generation" />
    </main>
  </div>
  </PrivateSession>
  <p v-else-if="accountError">暂时无法确认账号，<button @click="loadMe">重试</button></p>
      <p v-else>正在加载…</p>
</template>

<style scoped>
.sync-hint { display:flex; gap:16px; align-items:center; justify-content:center; background:var(--soft); padding:9px; font-size:14px; }
.sync-hint button { color:inherit; text-decoration:underline; text-underline-offset:3px; }
.privacy-options { display:flex; flex-wrap:wrap; gap:8px; padding:12px 20px; align-items:center; }
.privacy-options button { padding:6px 12px; border-radius:20px; background:var(--soft); }
.shell {
  display: flex;
  /* 整页只让 .main 滚：先把外壳钉成视口高并裁掉溢出，
     否则窗口那一层还会多出一根几乎全是空白的滚动条。
     高度用 --app-h（扣掉 App 的安全区），窄屏时滚动的仍然是 .main，
     不能改成 overflow: visible——那样就没有滚动容器了，页面会卡在顶部。 */
  height: var(--app-h, 100dvh);
  min-height: var(--app-h, 100dvh);
  overflow: hidden;
  background: var(--paper);
}

.sidebar {
  position: sticky;
  top: 0;
  display: flex;
  flex-direction: column;
  gap: 26px;
  width: 216px;
  flex: 0 0 216px;
  height: var(--app-h, 100dvh);
  padding: 22px 14px 16px;
  background: var(--surface);
  border-right: 1px solid var(--soft);
}

.brand {
  display: grid;
  grid-template-columns: 44px 1fr;
  gap: 0 10px;
  padding: 0 8px;
}
.brand-mark { width: 44px; grid-row: span 2; align-self: center; }
.brand-name {
  font-family: 'Songti SC', 'SimSun', serif;
  font-weight: 700;
  font-size: 23px;
  letter-spacing: 6px;
  color: var(--ink);
}
.brand-slogan {
  font-size: 11px;
  color: var(--faint);
  letter-spacing: 1px;
}

.nav {
  display: grid;
  gap: 4px;
}
.nav-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 12px;
  font-size: 15px;
  color: var(--muted);
  transition: background 0.15s, color 0.15s;
}
.nav-item svg {
  width: 18px;
  height: 18px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.7;
  stroke-linecap: round;
  stroke-linejoin: round;
}
.nav-item:hover {
  background: var(--soft);
  color: var(--ink);
}
.nav-item.active {
  background: var(--accent-soft);
  font-weight: 600;
  color: var(--ink);
}

.me {
  margin-top: auto;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 8px 0;
  border-top: 1px solid var(--soft);
}
.avatar {
  width: 34px;
  height: 34px;
  flex: 0 0 34px;
  display: grid;
  place-items: center;
  padding: 0;
  border: none;
  border-radius: 50%;
  background: var(--soft);
  color: var(--muted);
  font-size: 14px;
  cursor: pointer;
  overflow: hidden;
  transition: box-shadow 0.15s, transform 0.15s;
}
.avatar:hover {
  box-shadow: 0 0 0 3px rgba(224, 168, 120, 0.22);
}
.avatar.busy {
  opacity: 0.6;
  cursor: progress;
}
.avatar img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}
.avatar-file {
  display: none;
}
.avatar-err {
  color: #c0392b !important;
}
.who {
  display: grid;
  min-width: 0;
  flex: 1;
}
.who b {
  font-size: 13px;
  font-weight: 500;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.who span {
  font-size: 11px;
  color: var(--faint);
}
.exit {
  border: none;
  background: transparent;
  color: var(--faint);
  font-size: 12px;
  cursor: pointer;
  padding: 4px;
}
.exit:hover {
  color: #c0392b;
}

.main {
  flex: 1;
  min-width: 0;
  height: var(--app-h, 100dvh);
  overflow-y: auto;
  /* 滚到底不要把整页（body）一起带着弹，App 里手感更稳 */
  overscroll-behavior: contain;
}

@media (max-width: 760px) {
  .shell {
    flex-direction: column;
  }
  .sidebar {
    position: sticky;
    z-index: 20;
    width: 100%;
    flex: 0 0 auto;
    height: auto;
    flex-direction: row;
    align-items: center;
    gap: 12px;
    padding: 10px 12px;
    border-right: none;
    border-bottom: 1px solid var(--soft);
    overflow-x: auto;
  }
  .brand-mark { width: 32px; }
  .sidebar { gap: 5px; }
  .brand { grid-template-columns: 32px; }
  .brand-name { display: none; }
  .brand {
    padding: 0;
    flex: 0 0 auto;
  }
  .brand-name {
    white-space: nowrap;
    font-size: 20px;
    letter-spacing: 2px;
  }
  .brand-slogan {
    display: none;
  }
  .nav {
    display: flex;
    gap: 0;
    flex: 0 0 auto;
  }
  .nav-item {
    padding: 6px 8px;
    font-size: 13px;
    gap: 5px;
    flex: 0 0 auto;
    white-space: nowrap;
  }
  .nav-item svg {
    width: 15px;
    height: 15px;
  }
  .exit {
    padding: 4px 6px;
    font-size: 12px;
    white-space: nowrap;
  }
  .me {
    margin: 0 0 0 auto;
    border: none;
    padding: 0;
  }
  .who {
    display: none;
  }
  .main {
    /* 窄屏（手机 / App）继续让 .main 当滚动容器：flex 撑满剩下高度，
       min-height: 0 才能让它在 flex 列里被压到可视高度、进而内部滚动 */
    flex: 1 1 auto;
    min-height: 0;
    height: auto;
    overflow-y: auto;
    /* overflow-y: auto 会把另一轴也算成 auto，内容只要宽一点点整页就能左右拖。
       手机上没有「横向拖页面」这回事，直接裁掉，宽度问题在各页自己解决。 */
    overflow-x: hidden;
  }
}

/* 在窄屏上让六个入口同时可见。 */
@media (max-width: 640px) {
  .sidebar { gap: 6px; padding: 7px 8px; }
  .brand, .brand-name { display: none; }
  .nav { display: grid; grid-template-columns: repeat(6, minmax(0, 1fr)); flex: 1; min-width: 0; }
  .nav-item {
    flex-direction: column;
    padding: 6px 0;
    gap: 4px;
    font-size: 11px;
    line-height: 1.2;
  }
  .nav-item svg { width: 19px; height: 19px; }
  .me { gap: 3px; }
  .avatar { width: 29px; height: 29px; flex-basis: 29px; }
  .exit { font-size: 11px; padding: 10px 2px; }
}
@media (prefers-reduced-motion: no-preference) {
  .nav-item.active svg { animation: lift .32s ease-out; }
  .brand-mark { transition: transform .25s; }
  .brand:hover .brand-mark { transform: rotate(-6deg); }
}
@keyframes lift { 0% { transform: translateY(2px); } 48% { transform: translateY(-2px); } }
</style>
