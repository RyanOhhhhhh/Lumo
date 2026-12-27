<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { api, localTime, type Entry, type Organization } from '../api'

const rows = ref<Entry[]>([])
const meta = ref(new Map<number, Organization>())
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const query = ref('')
const mode = ref('')
const year = ref('')
const month = ref('')
const take = ref(30)
const today = new Date()
const anniversary = [today.getMonth() + 1, today.getDate()].map(n => String(n).padStart(2, '0')).join('-')
let stopped = false
onBeforeUnmount(() => { stopped = true })

async function load() {
  if (loading.value) return
  loading.value = true
  error.value = ''
  rows.value = []
  try {
    const data = await api.organize()
    meta.value = new Map(data.items.map(item => [item.id, item]))
    let cursor: string | null = null
    const seen = new Set<number>()
    do {
      const page = await api.timeline(cursor, 100)
      if (stopped) return
      for (const item of page.items) {
        if (!seen.has(item.id)) rows.value.push(item)
        seen.add(item.id)
      }
      if (page.next_cursor && page.next_cursor === cursor) throw Error('分页异常')
      cursor = page.next_cursor
    } while (cursor)
  } catch {
    error.value = '记录未完整加载，请重试'
  } finally {
    loading.value = false
  }
}
onMounted(load)
async function change(id: number, fields: Partial<Organization>) {
  if (saving.value) return
  saving.value = true
  try {
    const result = await api.organize([{ id, ...fields }])
    meta.value = new Map(result.items.map(item => [item.id, item]))
  } catch { error.value = '修改未确认，请重新加载后查看' }
  finally { saving.value = false }
}
function editTags(id: number) {
  const input = window.prompt('用逗号分隔标签，留空可清除', meta.value.get(id)?.tags.join('，') ?? '')
  if (input === null) return
  const tags = [...new Set(input.split(/[,，]/).map(t => t.trim()).filter(Boolean))]
  if (tags.length > 20 || tags.some(t => [...t].length > 24)) return window.alert('最多 20 个标签，每个不超过 24 字')
  void change(id, { tags })
}
const dated = computed(() => rows.value.map(e => ({ e, time: localTime(e.happened_at, e.happened_tz_offset) })))
const years = computed(() => [...new Set(dated.value.map(r => r.time.slice(0, 4)))].sort().reverse())
const annual = computed(() => dated.value.filter(r => !year.value || r.time.startsWith(year.value)))
const months = computed(() => {
  const counts = new Map<string, number>()
  for (const { time } of annual.value) {
    const key = time.slice(5, 7)
    counts.set(key, (counts.get(key) ?? 0) + 1)
  }
  return [...counts].sort(([a], [b]) => b.localeCompare(a))
})
const photos = computed(() => annual.value.reduce((sum, r) => sum + r.e.media.length, 0))
const matches = computed(() => {
  const text = query.value.trim().toLowerCase()
  return annual.value.filter(({ e, time }) => {
    const org = meta.value.get(e.id)
    if (month.value && time.slice(5, 7) !== month.value) return false
    if (mode.value === 'star' && !org?.starred) return false
    if (mode.value === 'pin' && !org?.pinned) return false
    if (mode.value === 'photo' && !e.media.length) return false
    if (mode.value === 'today' && (time.slice(5, 10) !== anniversary || Number(time.slice(0, 4)) >= today.getFullYear())) return false
    return !text || [e.content, e.place_name, e.mood, time, ...org?.tags ?? []].some(s => s?.toLowerCase().includes(text))
  }).sort((a, b) => Number(!!meta.value.get(b.e.id)?.pinned) - Number(!!meta.value.get(a.e.id)?.pinned))
})
watch(year, () => { month.value = '' })
watch([year, month, mode, query], () => { take.value = 30 })
</script>
<template>
  <main class="review">
    <router-link to="/">← 时间轴</router-link>
    <h1>搜索与回顾</h1>
    <input type="search" v-model="query" aria-label="搜索记录" placeholder="正文、地点、心情、日期或标签" />
    <div class="tools">
      <select v-model="year" aria-label="年份">
        <option value="">全部年份</option><option v-for="y in years" :key="y" :value="y">{{ y }} 年</option>
      </select>
      <select v-model="mode" aria-label="记录筛选">
        <option value="">全部记录</option><option value="star">收藏</option><option value="pin">置顶</option>
        <option value="photo">有照片</option><option value="today">往年今日</option>
      </select>
      <span>{{ annual.length }} 条 · {{ photos }} 张照片</span>
    </div>
    <div v-if="year" class="tools">
      <button v-for="[m, count] in months" :key="m" :aria-pressed="month === m" @click="month = month === m ? '' : m">{{ Number(m) }} 月 · {{ count }}</button>
    </div>
    <p role="status">{{ loading ? '正在读取记录…' : '找到 ' + matches.length + ' 条记录' }}</p>
    <p v-if="error">{{ error }} <button @click="load">重新加载</button></p>
    <article v-for="{e, time} in matches.slice(0, take)" :key="e.id">
      <router-link :to="'/entry/' + e.id">
        <img v-if="e.media.length" :src="e.media[0].thumb_url" alt="" loading="lazy" />
        <small>{{ time }} · {{ e.place_name || e.mood || '生活记录' }}</small>
        <p>{{ e.content || e.media.length + ' 张照片' }}</p>
      </router-link>
      <div class="tools">
        <button :disabled="saving" :aria-pressed="!!meta.get(e.id)?.starred" @click="change(e.id, {starred: !meta.get(e.id)?.starred})">{{ meta.get(e.id)?.starred ? '已收藏' : '收藏' }}</button>
        <button :disabled="saving" :aria-pressed="!!meta.get(e.id)?.pinned" @click="change(e.id, {pinned: !meta.get(e.id)?.pinned})">{{ meta.get(e.id)?.pinned ? '已置顶' : '置顶' }}</button>
        <button :disabled="saving" @click="editTags(e.id)">标签</button>
        <button v-for="tag in meta.get(e.id)?.tags" :key="tag" @click="query = tag">#{{ tag }}</button>
      </div>
    </article>
    <button v-if="matches.length > take" @click="take += 30">显示更多</button>
  </main>
</template>
<style scoped>
.review { max-width: 820px; margin: auto; padding: 24px 18px 100px; color: var(--ink); overflow-wrap: anywhere; }
h1 { font-size: 22px; }
input, select, button { background: #fff9; border: 1px solid #ab856544; border-radius: 16px; padding: 8px 12px; color: inherit; max-width: 100%; }
input { width: 100%; padding: 13px; }
.tools { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; margin: 10px 0; font-size: 13px; }
button[aria-pressed=true] { background: #854830; color: white; }
article { padding: 14px 0; border-top: 1px solid #ab856533; }
a { color: inherit; text-decoration: none; }
small { opacity: .75; }
article p { overflow: hidden; display: -webkit-box; -webkit-line-clamp: 3; -webkit-box-orient: vertical; }
img { float: right; width: 68px; height: 68px; object-fit: cover; border-radius: 12px; margin-left: 10px; }
</style>
