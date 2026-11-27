<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { adminApi, formatBytes, type AdminUserRow } from '../../admin'
import { dateTimeText } from '../../settings'

const router = useRouter()
const rows = ref<AdminUserRow[]>([])
const total = ref(0)
const page = ref(1)
const size = 20
const q = ref('')
const loading = ref(false)
const error = ref('')
const notice = ref('')

const creating = ref(false)
const form = ref({ username: '', email: '', password: '', nickname: '', role: 'user' })

const pages = () => Math.max(1, Math.ceil(total.value / size))

async function load() {
  loading.value = true
  error.value = ''
  try {
    const data = await adminApi.users({ q: q.value.trim() || undefined, page: page.value, size })
    rows.value = data.items
    total.value = data.total
  } catch (err) {
    error.value = err instanceof Error ? err.message : '加载失败'
  } finally {
    loading.value = false
  }
}

function search() {
  page.value = 1
  load()
}

function goto(next: number) {
  if (next < 1 || next > pages()) return
  page.value = next
  load()
}

async function create() {
  error.value = ''
  notice.value = ''
  const f = form.value
  if (!f.username.trim() || !f.email.trim() || !f.password) {
    error.value = '账号、邮箱、密码都要填'
    return
  }
  try {
    await adminApi.createUser({
      username: f.username.trim(),
      email: f.email.trim(),
      password: f.password,
      nickname: f.nickname.trim() || undefined,
      role: f.role
    })
    notice.value = `建好了：@${f.username.trim()}`
    creating.value = false
    form.value = { username: '', email: '', password: '', nickname: '', role: 'user' }
    await load()
  } catch (err) {
    error.value = err instanceof Error ? err.message : '建号失败'
  }
}

async function toggleActive(row: AdminUserRow) {
  if (row.is_active && !window.confirm(`停用 @${row.username}？他登录会被拒绝。`)) return
  try {
    await adminApi.patchUser(row.id, { is_active: !row.is_active })
    await load()
  } catch (err) {
    error.value = err instanceof Error ? err.message : '操作失败'
  }
}

async function toggleRole(row: AdminUserRow) {
  const next = row.role === 'admin' ? 'user' : 'admin'
  if (
    !window.confirm(
      next === 'admin'
        ? `把 @${row.username} 也设成管理员？管理员能看全部人的记录。`
        : `取消 @${row.username} 的管理员身份？`
    )
  ) {
    return
  }
  try {
    await adminApi.patchUser(row.id, { role: next })
    await load()
  } catch (err) {
    error.value = err instanceof Error ? err.message : '操作失败'
  }
}

async function resetPassword(row: AdminUserRow) {
  const next = window.prompt(`给 @${row.username} 设一个新密码（至少 6 位）`)
  if (!next) return
  try {
    await adminApi.resetPassword(row.id, next)
    notice.value = `@${row.username} 的密码已重置`
  } catch (err) {
    error.value = err instanceof Error ? err.message : '重置失败'
  }
}

onMounted(load)
</script>

<template>
  <header class="adm-head">
    <div>
      <h1>用户</h1>
      <p>注册没开放，所以账号都在这里建；停用后那个人就登不上了。</p>
    </div>
    <button class="adm-btn primary" type="button" @click="creating = !creating">
      {{ creating ? '收起' : '＋ 建一个账号' }}
    </button>
  </header>

  <p v-if="error" class="adm-error">{{ error }}</p>
  <p v-if="notice" class="adm-note" style="border: 0; padding: 0 0 12px">{{ notice }}</p>

  <div v-if="creating" class="adm-panel" style="margin-bottom: 16px">
    <div class="adm-panel-head"><span>新账号</span><span>建好后把密码当面给他，登录名不可改</span></div>
    <div class="adm-toolbar" style="flex-wrap: wrap">
      <input v-model="form.username" placeholder="账号（登录用，小写）" />
      <input v-model="form.email" placeholder="邮箱" />
      <input v-model="form.password" placeholder="初始密码（≥6 位）" />
      <input v-model="form.nickname" placeholder="昵称（可不填）" />
      <select v-model="form.role">
        <option value="user">普通用户</option>
        <option value="admin">管理员</option>
      </select>
      <button class="adm-btn primary" type="button" @click="create">建号</button>
    </div>
  </div>

  <div class="adm-panel">
    <div class="adm-toolbar">
      <input v-model="q" placeholder="搜账号 / 邮箱 / 昵称" @keyup.enter="search" />
      <button class="adm-btn" type="button" @click="search">搜索</button>
      <span style="font-size: 12px; color: var(--faint)">共 {{ total }} 个</span>
    </div>

    <p v-if="loading" class="adm-empty">加载中…</p>
    <table v-else class="adm-table">
      <thead>
        <tr>
          <th>账号</th>
          <th>昵称</th>
          <th>角色</th>
          <th>记录</th>
          <th>照片</th>
          <th>占用</th>
          <th>最后一条</th>
          <th>注册</th>
          <th>操作</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="row in rows" :key="row.id">
          <td>
            <div>@{{ row.username || '—' }}<span v-if="!row.is_active" class="adm-tag deleted" style="margin-left: 6px">已停用</span></div>
            <div class="muted" style="font-size: 11px">{{ row.email }}</div>
          </td>
          <td>{{ row.nickname || '—' }}</td>
          <td>
            <span class="adm-tag" :class="{ admin: row.role === 'admin' }">
              {{ row.role === 'admin' ? '管理员' : '普通' }}
            </span>
          </td>
          <td class="num">
            {{ row.entry_count }}<span v-if="row.hidden_count" class="muted"> · 藏 {{ row.hidden_count }}</span>
          </td>
          <td class="num">{{ row.media_count }}</td>
          <td class="num">{{ formatBytes(row.bytes) }}</td>
          <td class="num muted">{{ row.last_entry_at ? dateTimeText(row.last_entry_at, 480).slice(0, 10) : '—' }}</td>
          <td class="num muted">{{ dateTimeText(row.created_at, 480).slice(0, 10) }}</td>
          <td class="num">
            <button class="adm-btn" type="button" @click="router.push({ name: 'admin-entries', query: { user_id: row.id } })">记录</button>
            <button class="adm-btn" type="button" style="margin-left: 6px" @click="toggleActive(row)">
              {{ row.is_active ? '停用' : '启用' }}
            </button>
            <button class="adm-btn" type="button" style="margin-left: 6px" @click="toggleRole(row)">
              {{ row.role === 'admin' ? '取消管理员' : '设为管理员' }}
            </button>
            <button class="adm-btn" type="button" style="margin-left: 6px" @click="resetPassword(row)">改密码</button>
          </td>
        </tr>
        <tr v-if="!rows.length">
          <td colspan="9" class="adm-empty">没有匹配的用户</td>
        </tr>
      </tbody>
    </table>

    <div class="adm-pager">
      <span>第 {{ page }} / {{ pages() }} 页</span>
      <span>
        <button class="adm-btn" type="button" :disabled="page <= 1" @click="goto(page - 1)">上一页</button>
        <button class="adm-btn" type="button" style="margin-left: 6px" :disabled="page >= pages()" @click="goto(page + 1)">下一页</button>
      </span>
    </div>
  </div>
</template>
