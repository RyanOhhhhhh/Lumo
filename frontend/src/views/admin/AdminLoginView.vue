<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { adminApi, adminToken } from '../../admin'

const router = useRouter()
const destination = useRoute().query.trash === '1' ? { name: 'admin-entries', query: { state: 'deleted' } } : { name: 'admin-overview' }
const identifier = ref('ryan')
const password = ref('')
const busy = ref(false)
const error = ref('')

onMounted(() => {
  // 已经登录且确实是管理员的话，直接进去
  if (adminToken.get()) router.replace(destination)
})

async function submit() {
  if (busy.value) return
  error.value = ''
  if (!identifier.value.trim() || !password.value) {
    error.value = '账号和密码都要填'
    return
  }
  busy.value = true
  try {
    await adminApi.login(identifier.value.trim(), password.value)
    router.replace(destination)
  } catch (err) {
    error.value = err instanceof Error ? err.message : '登录失败'
    adminToken.clear()
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div class="adm-login">
    <form class="adm-login-card" @submit.prevent="submit">
      <span class="adm-badge">管理后台</span>
      <h1>留光 · 后台</h1>
      <p>只有管理员账号能进来。这里能看到全部用户、全部记录和照片，操作要小心。</p>

      <label for="adm-id">账号</label>
      <input id="adm-id" v-model="identifier" autocomplete="username" placeholder="账号或邮箱" />

      <label for="adm-pw">密码</label>
      <input
        id="adm-pw"
        v-model="password"
        type="password"
        autocomplete="current-password"
        placeholder="密码"
      />

      <p v-if="error" class="adm-error">{{ error }}</p>
      <button class="adm-btn primary" type="submit" :disabled="busy">
        {{ busy ? '正在验证…' : '进入后台' }}
      </button>
      <p class="adm-note" style="border: 0; padding: 14px 0 0; text-align: center">
        <router-link to="/login">← 回到留光登录</router-link>
      </p>
    </form>
  </div>
</template>
