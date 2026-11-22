<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { api, token } from '../api'

const router = useRouter()
const identifier = ref('ryan')
const password = ref('')
const loading = ref(false)
const error = ref('')

async function submit() {
  if (!identifier.value || !password.value) return
  loading.value = true
  error.value = ''
  try {
    const result = await api.login(identifier.value.trim(), password.value)
    token.set(result.access_token)
    router.push({ name: 'timeline' })
  } catch (err) {
    error.value = err instanceof Error ? err.message : '登录失败'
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

      <form class="login-form" @submit.prevent="submit">
        <label class="field">
          <span>账号</span>
          <input
            v-model="identifier"
            type="text"
            autocomplete="username"
            placeholder="账号或邮箱"
            required
          />
        </label>
        <label class="field">
          <span>密码</span>
          <input v-model="password" type="password" autocomplete="current-password" required />
        </label>

        <p v-if="error" class="error">{{ error }}</p>

        <button class="primary" type="submit" :disabled="loading">
          {{ loading ? '登录中…' : '登录' }}
        </button>
      </form>

      <p class="hint">账号由管理员创建，不开放注册</p>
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
  width: min(360px, 100%);
  padding: 32px 28px;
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
  margin: 6px 0 26px;
  color: #9a8a7b;
  font-size: 14px;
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
  opacity: 0.6;
  cursor: default;
}
.error {
  margin: 0;
  color: #c0392b;
  font-size: 13px;
}
.hint {
  margin: 20px 0 0;
  text-align: center;
  font-size: 12px;
  color: #b0a294;
}
</style>
