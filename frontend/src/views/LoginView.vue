<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api, token } from '../api'

const router = useRouter()

const mode = ref<'login' | 'register'>('login')
const identifier = ref('')
const username = ref('')
const password = ref('')
const loading = ref(false)
const error = ref('')

const USERNAME_MIN = 8
const USERNAME_MAX = 30
const PASSWORD_MIN = 6
const PASSWORD_MAX = 20

/** 和 backend/app/api/auth.py 的 _check_registration 保持同一套规则 */
const usernameIssue = computed(() => {
  const v = username.value.trim()
  if (!v) return ''
  if (/[\u3400-\u4dbf\u4e00-\u9fff]/.test(v)) return '账号不能包含中文'
  if (/\s/.test(v)) return '账号不能包含空格'
  if (!/^[A-Za-z0-9]+$/.test(v)) return '账号只能用字母和数字'
  if (v.length < USERNAME_MIN || v.length > USERNAME_MAX)
    return `账号长度要在 ${USERNAME_MIN} 到 ${USERNAME_MAX} 个字符之间`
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
    router.push({ name: 'timeline' })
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
      <h1 class="brand">留光</h1>
      <p class="slogan">把日子留下来</p>

      <div class="tabs" role="tablist">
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
              placeholder="8-30 位字母或数字"
              maxlength="30"
              required
            />
            <small v-if="usernameIssue" class="rule bad">{{ usernameIssue }}</small>
            <small v-else class="rule">8-30 位，只能用字母和数字</small>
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

      <p v-if="mode === 'login'" class="hint">
        还没有账号？<button class="link" type="button" @click="switchMode('register')">去注册</button>
      </p>
      <p v-else class="hint">
        注册后头像先是一张默认图，登录后在左下角可以换
      </p>
    </div>
  </div>
</template>

<style scoped>
.login-page {
  min-height: 100dvh;
  display: grid;
  place-items: center;
  padding: 24px;
  background: radial-gradient(1200px 600px at 20% -10%, #ffe7d1 0%, transparent 60%),
    radial-gradient(900px 500px at 110% 10%, #e6f0ff 0%, transparent 55%), #fdfbf8;
}
.login-card {
  width: min(380px, 100%);
  padding: 32px 28px 26px;
  border-radius: 20px;
  background: rgba(255, 255, 255, 0.86);
  backdrop-filter: blur(8px);
  box-shadow: 0 20px 50px rgba(60, 40, 20, 0.12);
}
.brand {
  margin: 0;
  font-size: 40px;
  letter-spacing: 6px;
  color: #3d2c1e;
}
.slogan {
  margin: 6px 0 20px;
  color: #9a8a7b;
  font-size: 14px;
}

.tabs {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 4px;
  padding: 4px;
  margin-bottom: 18px;
  border-radius: 999px;
  background: #f3ece4;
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
  background: #fff;
  color: #3d2c1e;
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
  color: #7a6a5c;
}
.field input {
  padding: 11px 12px;
  border: 1px solid #e6ded4;
  border-radius: 10px;
  background: #fffdfb;
  font-size: 15px;
  color: #3d2c1e;
  outline: none;
}
.field input:focus {
  border-color: #e0a878;
  box-shadow: 0 0 0 3px rgba(224, 168, 120, 0.18);
}
.rule {
  font-size: 12px;
  color: #b0a294;
}
.rule.bad {
  color: #c0392b;
}
.primary {
  margin-top: 6px;
  padding: 12px;
  border: none;
  border-radius: 10px;
  background: #3d2c1e;
  color: #fff7ee;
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
  color: #b0a294;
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
</style>
