<script setup lang="ts">
import { onMounted, onBeforeUnmount, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { adminApi, adminToken, type AdminMe } from '../../admin'
import '../../admin.css'

const route = useRoute()
const router = useRouter()
const me = ref<AdminMe | null>(null)
const error = ref('')
const version = ref('')
const warnings = ref(0)
let timer: number | undefined
let disposed = false

async function refreshChecks() {
  if (document.hidden || disposed) return
  try {
    warnings.value = (await adminApi.checks()).warnings.length
    error.value = ''
  } catch {
    error.value = '暂时无法获取主机巡检信息，请检查网络或重新登录。'
  }
}

onBeforeUnmount(() => {
  disposed = true
  window.clearInterval(timer)
  document.removeEventListener('visibilitychange', refreshChecks)
})

const nav = [
  { name: 'admin-overview', label: '概览' },
  { name: 'admin-users', label: '用户' },
  { name: 'admin-entries', label: '记录' },
  { name: 'admin-media', label: '照片' },
  { name: 'admin-reports', label: '报告' },
  { name: 'admin-system', label: '系统' },
  { name: 'admin-restore', label: '备份恢复' }
]

onMounted(async () => {
  if (!adminToken.get()) {
    router.replace({ name: 'admin-login' })
    return
  }
  try {
    me.value = await adminApi.me()
    if (me.value.role !== 'admin') throw new Error('不是管理员')
    if (disposed) return
    void refreshChecks()
    timer = window.setInterval(refreshChecks, 300_000)
    document.addEventListener('visibilitychange', refreshChecks)
    const health = await fetch('/api/health').then((r) => r.json()).catch(() => null)
    version.value = health?.version ?? ''
  } catch {
    adminToken.clear()
    router.replace({ name: 'admin-login' })
  }
})

function logout() {
  adminToken.clear()
  router.replace({ name: 'admin-login' })
}
</script>

<template>
  <div class="adm">
    <aside class="adm-side">
      <div class="adm-brand">
        <b>留光</b>
        <span class="adm-badge">管理后台</span>
      </div>

      <nav class="adm-nav">
        <router-link
          v-for="item in nav"
          :key="item.name"
          :to="{ name: item.name }"
          :class="{ active: route.name === item.name }"
        >
          {{ item.label }}
        </router-link>
      </nav>

      <div class="adm-foot">
        <span v-if="me">{{ me.nickname }} · @{{ me.username }}</span>
        <span v-if="version">v{{ version }}</span>
        <router-link to="/" style="color: inherit; font-size: 12px">回前台 →</router-link>
        <button type="button" @click="logout">退出后台</button>
      </div>
    </aside>

    <main class="adm-main">
      <p v-if="error" class="adm-error">{{ error }}</p>
      <p v-else-if="warnings && route.name !== 'admin-system'" class="adm-error">
        有 {{ warnings }} 项巡检提醒。<router-link :to="{ name: 'admin-system' }">查看系统状态</router-link>
      </p>
      <router-view v-if="me" />
    </main>
  </div>
</template>
