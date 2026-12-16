<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api, token } from '../api'
import { loadPrefs, prefsSync } from '../settings'

const router = useRouter()

const mode = ref<'login' | 'register'>('login')
const identifier = ref('')
const username = ref('')
const password = ref('')
const loading = ref(false)
const error = ref('')
const registration = ref<boolean | null>(null)

onMounted(async () => {
  try {
    registration.value = (await api.registration()).enabled
  } catch {
    // 兼容没有开关接口的旧服务，最终由注册接口决定。
    registration.value = true
  }
})

const USERNAME_MIN = 4
const USERNAME_MAX = 18
const PASSWORD_MIN = 6
const PASSWORD_MAX = 20

/**
 * 安卓 App 下载入口现在指向独立下载页（版本、大小、安装步骤都在那儿）；
 * 安装包地址只在 DownloadView 里出现一次，这里不再重复。
 */

/** 已经在 App 里就不用再提示下载 App 了（Capacitor 注入的原生桥会带 isNativePlatform） */
const inApp = computed(
  () => (window as unknown as { Capacitor?: { isNativePlatform?: () => boolean } }).Capacitor?.isNativePlatform?.() === true,
)


/** 和 backend/app/services/usernames.py 的 check() 保持同一套规则 */
const usernameIssue = computed(() => {
  const v = username.value.trim()
  if (!v) return ''
  if (v.length < USERNAME_MIN || v.length > USERNAME_MAX)
    return `账号长度要在 ${USERNAME_MIN} 到 ${USERNAME_MAX} 个字符之间`
  if (/\s/.test(v)) return '账号不能包含空格或换行'
  if (/[\u3400-\u4dbf\u4e00-\u9fff]/.test(v)) return '账号不能包含中文'
  if (!/^[A-Za-z0-9._-]+$/.test(v)) return '账号只能用字母、数字，以及 . _ - 三种符号'
  if (!/[A-Za-z0-9]/.test(v)) return '账号里至少要有一个字母或数字'
  if (/^[._-]|[._-]$/.test(v)) return '账号不能以 . _ - 开头或结尾'
  return ''
})

const passwordIssue = computed(() => {
  const v = password.value
  if (!v) return ''
  if (v.length < PASSWORD_MIN) return `密码至少 ${PASSWORD_MIN} 位`
  if (v.length > PASSWORD_MAX) return `密码最多 ${PASSWORD_MAX} 位`
  return ''
})

const canSubmit = computed(() => {
  if (loading.value) return false
  if (mode.value === 'login') return Boolean(identifier.value.trim() && password.value)
  return (
    Boolean(username.value.trim()) &&
    Boolean(password.value) &&
    !usernameIssue.value &&
    !passwordIssue.value
  )
})

function switchMode(next: 'login' | 'register') {
  mode.value = next
  error.value = ''
  password.value = ''
}

async function submit() {
  if (!canSubmit.value) return
  loading.value = true
  error.value = ''
  try {
    const result =
      mode.value === 'login'
        ? await api.login(identifier.value.trim(), password.value)
        : await api.register(username.value.trim(), password.value)
    token.set(result.access_token)
    // 设置里可以改「登录后先进哪个模块」；偏好拉不到就按默认进时间轴
    await loadPrefs(true)
    const home = prefsSync().home_view
    router.push({ name: home === 'map' ? 'map' : home === 'compose' ? 'compose' : 'timeline' })
  } catch (err) {
    error.value = err instanceof Error ? err.message : '操作失败，再试一次'
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <div class="login-card">
      <header class="welcome">
        <img src="/mark.svg" width="56" height="56" alt="" />
        <div><h1 class="brand">留光</h1><p class="slogan">把日子留下来</p></div>
      </header>

      <div v-if="registration" class="tabs" role="tablist">
        <button
          class="tab"
          :class="{ on: mode === 'login' }"
          type="button"
          role="tab"
          :aria-selected="mode === 'login'"
          @click="switchMode('login')"
        >
          登录
        </button>
        <button
          class="tab"
          :class="{ on: mode === 'register' }"
          type="button"
          role="tab"
          :aria-selected="mode === 'register'"
          @click="switchMode('register')"
        >
          注册
        </button>
      </div>

      <form class="login-form" @submit.prevent="submit">
        <template v-if="mode === 'login'">
          <label class="field">
            <span>账号</span>
            <input
              v-model="identifier"
              type="text"
              autocomplete="username"
              placeholder="账号"
              required
            />
          </label>
          <label class="field">
            <span>密码</span>
            <input
              v-model="password"
              type="password"
              autocomplete="current-password"
              placeholder="密码"
              required
            />
          </label>
        </template>

        <template v-else>
          <label class="field">
            <span>账号</span>
            <input
              v-model="username"
              type="text"
              autocomplete="username"
              placeholder="4-18 位字母或数字"
              maxlength="18"
              required
            />
            <small v-if="usernameIssue" class="rule bad">{{ usernameIssue }}</small>
            <small v-else class="rule">4-18 位，字母或数字，可用 . _ -，不能空格</small>
          </label>
          <label class="field">
            <span>密码</span>
            <input
              v-model="password"
              type="password"
              autocomplete="new-password"
              placeholder="6-20 位"
              maxlength="20"
              required
            />
            <small v-if="passwordIssue" class="rule bad">{{ passwordIssue }}</small>
            <small v-else class="rule">6-20 位</small>
          </label>
        </template>

        <p v-if="error" class="error">{{ error }}</p>

        <button class="primary" type="submit" :disabled="!canSubmit">
          {{ loading ? '请稍候…' : mode === 'login' ? '登录' : '注册并登录' }}
        </button>
      </form>

      <p v-if="registration === false" class="hint">新账号请联系管理员创建</p>
      <p v-else-if="mode === 'login' && registration" class="hint">
        还没有账号？<button class="link" type="button" @click="switchMode('register')">去注册</button>
      </p>
      <p v-else-if="mode === 'register'" class="hint">
        注册后头像先是一张默认图，登录后在左下角可以换
      </p>

      <!-- 安卓 App 下载：入口跳独立下载页（版本/大小/安装步骤都在那），在 App 里就不再显示 -->
      <nav v-if="!inApp" class="app-download" aria-label="安卓应用下载">
        <router-link :to="{ name: 'download' }">
          <span class="dl-icon" aria-hidden="true">↓</span>下载安卓 App
        </router-link>
        <router-link :to="{ name: 'download-native' }">
          <span class="dl-icon" aria-hidden="true">↓</span>下载原生试用版
        </router-link>
      </nav>

      <!-- 管理后台入口：点进去还要单独输一次管理员账号密码，和这里的登录互不影响 -->
      <nav class="help">
        <router-link to="/admin/login">管理后台</router-link>
        <router-link :to="{ name: 'diag' }">网络诊断</router-link>
      </nav>
    </div>
  </div>
</template>

<style scoped>
.login-page {
  /* 裸页（不套 App 外壳）：用扣掉安全区后的高度，App 里不会顶到状态栏 */
  min-height: var(--app-h, 100dvh);
  display: grid;
  place-items: center;
  padding: 16px;
  /* 登录页也吃主题：两团很淡的强调色晕染铺在纸色上（老浏览器认不出的那两行会直接被忽略） */
  background: radial-gradient(
      1200px 600px at 20% -10%,
      color-mix(in srgb, var(--accent, #3d2c1e) 12%, var(--paper, #fdfbf8)) 0%,
      transparent 60%
    ),
    radial-gradient(
      900px 500px at 110% 10%,
      color-mix(in srgb, var(--accent, #3d2c1e) 8%, var(--paper, #fdfbf8)) 0%,
      transparent 55%
    ),
    var(--paper, #fdfbf8);
}
.login-card {
  width: min(380px, 100%);
  padding: 32px 28px 26px;
  border-radius: 20px;
  background: var(--surface, #fff);
  background: color-mix(in srgb, var(--surface, #fff) 88%, transparent);
  backdrop-filter: blur(8px);
  box-shadow: 0 20px 50px rgba(60, 40, 20, 0.12);
}
.brand {
  margin: 0;
  font-size: 30px;
  font-family: "Songti SC", "SimSun", serif;
  letter-spacing: 6px;
  color: var(--ink);
}
.slogan {
  margin: 3px 0 0;
  color: var(--muted);
  font-size: 14px;
}

.tabs {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 4px;
  padding: 4px;
  margin-bottom: 18px;
  border-radius: 999px;
  background: var(--soft);
}
.tab {
  padding: 8px 0;
  border: none;
  border-radius: 999px;
  background: transparent;
  color: #8b7a6b;
  font-size: 14px;
  cursor: pointer;
  transition: background 0.15s, color 0.15s;
}
.tab.on {
  background: var(--surface);
  color: var(--ink);
  box-shadow: 0 2px 8px rgba(61, 44, 30, 0.08);
}

.login-form {
  display: grid;
  gap: 14px;
}
.field {
  display: grid;
  gap: 6px;
  font-size: 13px;
  color: var(--muted);
}
.field input {
  padding: 11px 12px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: var(--surface);
  font-size: 15px;
  color: var(--ink);
  outline: none;
}
.field input:focus {
  border-color: #e0a878;
  box-shadow: 0 0 0 3px rgba(224, 168, 120, 0.18);
}
.rule {
  font-size: 12px;
  color: var(--faint);
}
.rule.bad {
  color: #c0392b;
}
.primary {
  margin-top: 6px;
  padding: 12px;
  border: none;
  border-radius: 10px;
  background: var(--accent, var(--ink));
  color: var(--on-accent);
  font-size: 15px;
  cursor: pointer;
}
.primary:disabled {
  opacity: 0.5;
  cursor: default;
}
.error {
  margin: 0;
  color: #c0392b;
  font-size: 13px;
}
.hint {
  margin: 18px 0 0;
  text-align: center;
  font-size: 12px;
  color: var(--faint);
}
.link {
  border: none;
  background: none;
  padding: 0;
  color: #b07a49;
  font-size: 12px;
  cursor: pointer;
  text-decoration: underline;
}
.app-download {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 8px;
  margin-top: 12px;
}
.app-download a {
  display: inline-flex;
  justify-content: center;
  min-height: 40px;
  align-items: center;
  gap: 5px;
  padding: 6px 11px;
  border: 1px solid var(--line);
  border-radius: 999px;
  color: var(--muted);
  font-size: 12px;
  text-decoration: none;
  transition: border-color 0.15s, color 0.15s;
}
.app-download a:hover {
  border-color: #b07a49;
  color: #b07a49;
}
.app-download .dl-icon {
  color: #b07a49;
  font-size: 13px;
}

.welcome { display: flex; align-items: center; gap: 15px; margin-bottom: 28px; }
.help { display: flex; justify-content: center; gap: 24px; font-size: 12px; color: var(--muted); padding-top: 16px; margin-top: 18px; border-top: 1px solid var(--soft); }
@media (prefers-reduced-motion: no-preference) {
  .welcome img { animation: open-book .55s ease-out; }
}
@keyframes open-book { from { transform: translateY(5px) rotate(-8deg); opacity: .3; } }
</style>
