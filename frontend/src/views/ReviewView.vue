<script lang="ts">
import { onCacheInvalidated } from '../api'
let snapshot: Entry[] = []
let savedMeta = new Map<number, Organization>()
// Only keep navigation state in this tab; never write search terms to URLs or disk.
let lastSearch: {
  position: number; values: string[]; count: number; top: number; open: boolean
} | undefined
let epoch = 0
onCacheInvalidated(() => { snapshot = []; savedMeta = new Map(); lastSearch = undefined; epoch++ })
</script>
<script setup lang="ts">
import MotionPhoto from '../components/MotionPhoto.vue'
import Poster from '../components/Poster.vue'
import { moodView } from '../mood'
import { computed, nextTick, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { api, localTime, type Entry, type Organization } from '../api'

const rows = ref<Entry[]>([])
const meta = ref(new Map<number, Organization>())
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const query = ref('')
const day = ref('')
const since = ref('')
const until = ref('')
const tagFilter = ref('')
const placeFilter = ref('')
const moodFilter = ref('')
const tags = computed(() => [...new Set([...meta.value.values()].flatMap(r => r.tags))].sort())
const invalidRange = computed(() => !!since.value && !!until.value && since.value > until.value)
function resetFilters() {
  query.value = mode.value = year.value = month.value = day.value = ''
  since.value = until.value = tagFilter.value = placeFilter.value = moodFilter.value = ''
}
const offline = ref(!navigator.onLine)
function connection() {
  offline.value = !navigator.onLine
  if (!offline.value && !loading.value) void load()
}
onMounted(() => {
  window.addEventListener('online', connection)
  window.addEventListener('offline', connection)
})
onBeforeUnmount(() => {
  window.removeEventListener('online', connection)
  window.removeEventListener('offline', connection)
})
const mode = ref('')
const year = ref('')
const month = ref('')
const take = ref(30)
const criteria = [query, mode, year, month, day, since, until, tagFilter, moodFilter, placeFilter]
const panel = ref<HTMLDetailsElement>()
const positionKey = history.state?.position
const restored = lastSearch && lastSearch.position === positionKey ? lastSearch : undefined
lastSearch = undefined
if (restored) {
  criteria.forEach((field, i) => field.value = restored.values[i])
  take.value = restored.count
}
const today = new Date()
const anniversary = [today.getMonth() + 1, today.getDate()].map(n => String(n).padStart(2, '0')).join('-')
let stopped = false
onBeforeUnmount(() => {
  stopped = true
  if (epoch !== initialEpoch || positionKey == null) return
  lastSearch = {
    position: positionKey, values: criteria.map(field => field.value),
    count: take.value, top: panel.value?.closest('main.main')?.scrollTop ?? 0,
    open: !!panel.value?.open
  }
})
const initialEpoch = epoch

async function load() {
  if (loading.value) return
  if (!navigator.onLine && snapshot.length) {
    rows.value = snapshot
    meta.value = savedMeta
    return
  }
  const revision = epoch
  loading.value = true
  error.value = ''
  rows.value = []
  try {
    const data = await api.organize()
    meta.value = new Map(data.items.map(item => [item.id, item]))
    let cursor: string | null = null
    const seen = new Set<number>()
    const cursors = new Set<string>()
    do {
      const page = await api.timeline(cursor, 100)
      if (stopped) return
      for (const item of page.items) {
        if (!seen.has(item.id)) rows.value.push(item)
        seen.add(item.id)
      }
      if (page.next_cursor && (cursors.has(page.next_cursor) || !page.items.length)) throw Error('分页异常')
      cursor = page.next_cursor
      if (cursor) cursors.add(cursor)
    } while (cursor)
    if (!stopped && epoch === revision) {
      if (tagFilter.value && !tags.value.includes(tagFilter.value)) tagFilter.value = ''
      snapshot = rows.value
      savedMeta = meta.value
    }
  } catch {
    error.value = '记录未完整加载，请重试'
  } finally {
    loading.value = false
  }
}
onMounted(async () => {
  if (restored?.open && panel.value) panel.value.open = true
  await load()
  await nextTick()
  if (!stopped && restored) panel.value?.closest('main.main')?.scrollTo(0, restored.top)
})
async function change(id: number, fields: Partial<Organization>) {
  if (saving.value) return
  saving.value = true
  try {
    const result = await api.organize([{ id, ...fields }])
    meta.value = new Map(result.items.map(item => [item.id, item]))
    if (!stopped && snapshot === rows.value) savedMeta = meta.value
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
const days = computed(() => {
  if (!year.value || !month.value) return []
  const first = new Date(+year.value, +month.value - 1, 1)
  const count = new Date(+year.value, +month.value, 0).getDate()
  const present = new Set(annual.value.filter(r => r.time.slice(5,7) === month.value).map(r => r.time.slice(8,10)))
  return Array.from({ length: count }, (_, i) => {
    const key = String(i + 1).padStart(2,'0')
    return { key, enabled: present.has(key), column: i ? undefined : (first.getDay() + 6) % 7 + 1 }
  })
})
const stats = computed(() => {
  const dates = new Set(annual.value.map(r => r.time.slice(0,10)))
  const places = new Set(annual.value.map(r => r.e.place_name).filter(Boolean))
  const moods = new Map<string, number>()
  for (const { e } of annual.value) {
    const label = moodView(e.mood)?.label
    if (label) moods.set(label, (moods.get(label) || 0) + 1)
  }
  return { days: dates.size, places: places.size, moods: [...moods].sort((a,b) => b[1] - a[1]) }
})
const photos = computed(() => annual.value.reduce((sum, r) => sum + r.e.media.length, 0))
const matches = computed(() => {
  const text = query.value.trim().toLowerCase()
  return annual.value.filter(({ e, time }) => {
    const org = meta.value.get(e.id)
    if (month.value && time.slice(5, 7) !== month.value) return false
    if (since.value && time.slice(0,10) < since.value) return false
    if (until.value && time.slice(0,10) > until.value) return false
    if (tagFilter.value && !org?.tags.includes(tagFilter.value)) return false
    if (moodFilter.value && moodView(e.mood)?.label !== moodFilter.value) return false
    if (placeFilter.value && e.place_name !== placeFilter.value) return false
    if (mode.value === 'location' && (e.lat == null || e.lng == null)) return false
    if (mode.value === 'plain' && e.media.length) return false
    if (mode.value === 'untagged' && org?.tags.length) return false
    if (day.value && time.slice(8, 10) !== day.value) return false
    if (mode.value === 'star' && !org?.starred) return false
    if (mode.value === 'pin' && !org?.pinned) return false
    if (mode.value === 'photo' && !e.media.length) return false
    if (mode.value === 'today' && (time.slice(5, 10) !== anniversary || Number(time.slice(0, 4)) >= today.getFullYear())) return false
    return !text || [e.content, e.place_name, e.mood, moodView(e.mood)?.label, time, ...org?.tags ?? []].some(s => s?.toLowerCase().includes(text))
  }).sort((a, b) => Number(!!meta.value.get(b.e.id)?.pinned) - Number(!!meta.value.get(a.e.id)?.pinned))
})
const showing = ref(false)
const story = ref<HTMLDialogElement>()
const position = ref(0)
const playing = ref(false)
const directory = ref(false)
const favorites = ref(new Set<string>())
const onlyFavorites = ref(false)
const slides = computed(() => [...matches.value].sort((a,b) => a.time.localeCompare(b.time))
  .flatMap(({ e, time }) => e.media.map(photo => ({ e, time, photo })))
  .filter(p => !onlyFavorites.value || favorites.value.has(p.e.id + '-' + p.photo.id)))
const slide = computed(() => slides.value[position.value])
let timer = 0
function pause() {
  clearInterval(timer)
  playing.value = false
}
function play() {
  if (playing.value) return pause()
  playing.value = true
  timer = window.setInterval(() => {
    if (document.hidden || position.value >= slides.value.length - 1) pause()
    else position.value++
  }, 4500)
}
async function viewStory() {
  position.value = 0
  directory.value = onlyFavorites.value = false
  showing.value = true
  story.value?.showModal()
  try { favorites.value = new Set((await api.favorites()).favorites) } catch { favorites.value.clear() }
}
onBeforeUnmount(pause)
const locations = computed(() => {
  const counts = new Map<string,number>()
  for (const { e } of annual.value) {
    if (e.place_name) counts.set(e.place_name, (counts.get(e.place_name) ?? 0) + 1)
  }
  return [...counts].sort((a,b) => b[1] - a[1])
})
watch(year, () => { month.value = '' })
watch(month, () => { day.value = '' })
watch([year, month, mode, query, day, since, until, tagFilter, moodFilter, placeFilter], () => { take.value = 30 })
</script>
<template>
  <main class="review">
    <router-link to="/">← 时间轴</router-link>
    <h1>搜索与回顾</h1>
    <p v-if="offline">离线阅读 · 仅本次会话已加载的内容，联网后刷新</p>
    <input type="search" v-model="query" aria-label="搜索记录" placeholder="正文、地点、心情、日期或标签" />
    <div class="tools">
      <select v-model="year" aria-label="年份">
        <option value="">全部年份</option><option v-for="y in years" :key="y" :value="y">{{ y }} 年</option>
      </select>
      <select v-model="mode" aria-label="记录筛选">
        <option value="">全部记录</option><option value="star">收藏</option><option value="pin">置顶</option>
        <option value="photo">有照片</option><option value="location">有定位</option><option value="plain">纯文字</option><option value="untagged">未加标签</option><option value="today">往年今日</option>
      </select>
      <span>{{ annual.length }} 条 · {{ photos }} 张照片</span>
    </div>
    <details class="filters" ref="panel">
      <summary>日期范围与标签</summary>
      <div class="tools">
        <label>开始日期<input type="date" v-model="since" /></label>
        <label>结束日期<input type="date" v-model="until" /></label>
        <select v-model="tagFilter" aria-label="标签筛选">
          <option value="">全部标签</option>
          <option v-for="tag in tags" :key="tag" :value="tag">{{ tag }}</option>
        </select>
      </div>
      <p v-if="invalidRange" role="alert">开始日期不能晚于结束日期。</p>
    </details>
    <div class="tools" v-if="query || mode || year || since || until || tagFilter || placeFilter || moodFilter">
      <button v-if="tagFilter" @click="tagFilter = ''">#{{ tagFilter }} ×</button>
      <button v-if="placeFilter" @click="placeFilter = ''">{{ placeFilter }} ×</button>
      <button v-if="moodFilter" @click="moodFilter = ''">{{ moodFilter }} ×</button>
      <button @click="resetFilters">清除筛选</button>
    </div>
    <p>{{ stats.days }} 个记录日 · {{ stats.places }} 个地点</p>
    <div class="tools">
      <button v-for="[m, n] in stats.moods" :key="m" @click="moodFilter = moodFilter === m ? '' : m" :aria-pressed="moodFilter === m">{{ m }} · {{ n }}</button>
      <Poster :title="year ? year + ' 年回顾' : '时光回顾'" :text="annual.length + ' 条记录 · ' + photos + ' 张照片\n' + stats.days + ' 个记录日 · ' + stats.places + ' 个地点'" />
    </div>
    <div v-if="year" class="tools">
      <button v-for="[m, count] in months" :key="m" :aria-pressed="month === m" @click="month = month === m ? '' : m">{{ Number(m) }} 月 · {{ count }}</button>
    </div>
    <div class="calendar" v-if="days.length">
      <span v-for="d in '一二三四五六日'" :key="d">{{ d }}</span>
      <button v-for="d in days" :key="d.key" :style="{ gridColumn: d.column }" :disabled="!d.enabled"
        :aria-pressed="d.key === day" @click="day = day === d.key ? '' : d.key">{{ Number(d.key) }}</button>
    </div>
    <details v-if="locations.length">
      <summary>足迹回顾 · {{ locations.length }} 个地点</summary>
      <div class="tools">
        <button v-for="[name,n] in locations" :key="name" @click="placeFilter = placeFilter === name ? '' : name" :aria-pressed="placeFilter === name">{{ name }} · {{ n }}</button>
      </div>
    </details>
    <button v-if="!offline && matches.some(r => r.e.media.length)" @click="viewStory">照片故事</button>
    <dialog ref="story" aria-label="照片故事" @close="pause(); showing = false; directory = false">
      <div class="tools">
        <button @click="story?.close()">关闭</button>
        <button @click="pause(); directory = !directory">{{ directory ? '返回' : '照片目录' }}</button>
        <button :aria-pressed="onlyFavorites" @click="pause(); position = 0; onlyFavorites = !onlyFavorites">只看收藏</button>
      </div>
      <div v-if="directory" class="tools">
        <button v-for="(p,i) in slides" :key="p.photo.id" @click="position = i; directory = false">
          <img loading="lazy" :src="p.photo.thumb_url" :alt="p.time" />
        </button>
      </div>
      <template v-else-if="slide && showing">
        <figure @click.capture="pause">
          <img :src="slide.photo.display_url" alt="回忆照片" />
          <MotionPhoto :key="slide.photo.id" :original="slide.photo.original_url" />
        </figure>
        <p>{{ slide.time }} {{ slide.e.place_name }}</p>
        <p>{{ slide.e.content.slice(0,120) }}</p>
        <div class="tools">
          <button :disabled="!position" @click="pause(); position--">上一张</button>
          {{ position + 1 }} / {{ slides.length }}
          <button @click="play">{{ playing ? '暂停' : '播放' }}</button>
          <button :disabled="position + 1 >= slides.length" @click="pause(); position++">下一张</button>
        </div>
      </template>
      <p v-else>当前筛选没有照片</p>
    </dialog>
    <p role="status">{{ loading ? '正在读取记录…' : '找到 ' + matches.length + ' 条记录' }}</p>
    <p v-if="error">{{ error }} <button @click="load">重新加载</button></p>
    <p v-if="!loading && !error && !invalidRange && !matches.length">没有符合条件的记录，试试放宽筛选范围。</p>
    <article v-for="{e, time} in matches.slice(0, take)" :key="e.id">
      <details v-if="offline"><summary>{{ time }} · {{ e.place_name }}</summary><p style="display:block;white-space:pre-wrap">{{ e.content }}</p></details>
      <router-link v-else :to="'/entry/' + e.id">
        <img v-if="e.media.length" :src="e.media[0].thumb_url" alt="" loading="lazy" />
        <small>{{ time }} · {{ e.place_name || e.mood || '生活记录' }}</small>
        <p>{{ e.content || e.media.length + ' 张照片' }}</p>
      </router-link>
      <div class="tools">
        <Poster :title="time.slice(0,10)" :text="e.content || '照片回忆'" :photo="e.media[0]?.display_url" />
        <button :disabled="saving || offline" :aria-pressed="!!meta.get(e.id)?.starred" @click="change(e.id, {starred: !meta.get(e.id)?.starred})">{{ meta.get(e.id)?.starred ? '已收藏' : '收藏' }}</button>
        <button :disabled="saving || offline" :aria-pressed="!!meta.get(e.id)?.pinned" @click="change(e.id, {pinned: !meta.get(e.id)?.pinned})">{{ meta.get(e.id)?.pinned ? '已置顶' : '置顶' }}</button>
        <button :disabled="saving || offline" @click="editTags(e.id)">标签</button>
        <button v-for="tag in meta.get(e.id)?.tags" :key="tag" @click="tagFilter = tag">#{{ tag }}</button>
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
.calendar { display:grid; grid-template-columns:repeat(7,1fr); gap:4px; max-width:460px; text-align:center; }
.calendar button { padding:7px 0; }
.calendar button:disabled { opacity:.35; border-color:transparent; }
dialog { width:min(90vw,760px); background:#fffaf2; border:0; border-radius:20px; text-align:center; }
dialog::backdrop { background:#211e1bdd; }
dialog .tools { justify-content:center; }
figure { margin:12px 0; position:relative; }
figure img { float:none; margin:0; width:100%; height:48vh; object-fit:contain; }
.filters { padding:8px 0; }
.filters label { flex:1; min-width:135px; }
.filters input { margin-top:5px; padding:8px; min-width:0; }
summary { cursor:pointer; }
</style>
