<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { adminApi, type AdminUserRow } from '../../admin'

/**
 * 后台三个列表页共用的筛选条：谁 + 哪天到哪天。
 * 用户列表只取一次（最多 100 个），够用就不做远程搜索了。
 */
const props = defineProps<{
  user: number | null
  start: string
  end: string
}>()
const emit = defineEmits<{
  'update:user': [value: number | null]
  'update:start': [value: string]
  'update:end': [value: string]
  apply: []
}>()

const users = ref<AdminUserRow[]>([])

onMounted(async () => {
  try {
    users.value = (await adminApi.users({ size: 100 })).items
  } catch {
    users.value = []
  }
})

function onUser(event: Event) {
  const value = (event.target as HTMLSelectElement).value
  emit('update:user', value ? Number(value) : null)
  emit('apply')
}

function onDate(which: 'start' | 'end', event: Event) {
  const value = (event.target as HTMLInputElement).value
  if (which === 'start') emit('update:start', value)
  else emit('update:end', value)
  emit('apply')
}

function clearAll() {
  emit('update:user', null)
  emit('update:start', '')
  emit('update:end', '')
  emit('apply')
}

const active = () => Boolean(props.user || props.start || props.end)
</script>

<template>
  <div class="adm-filters">
    <select :value="user ?? ''" @change="onUser">
      <option value="">全部用户</option>
      <option v-for="u in users" :key="u.id" :value="u.id">
        {{ u.username ? '@' + u.username : u.nickname || '#' + u.id }}
      </option>
    </select>

    <label class="adm-range">
      <span>从</span>
      <input type="date" :value="start" @change="onDate('start', $event)" />
    </label>
    <label class="adm-range">
      <span>到</span>
      <input type="date" :value="end" @change="onDate('end', $event)" />
    </label>

    <button v-if="active()" class="adm-btn" type="button" @click="clearAll">清空筛选</button>
  </div>
</template>
