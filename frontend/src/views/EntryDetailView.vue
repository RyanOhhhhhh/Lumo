<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import L from 'leaflet'
import 'leaflet/dist/leaflet.css'
import { api, currentTzOffset, localTime, toLocalIso, type Entry, type Media } from '../api'
import { dateTimeText } from '../settings'
import { MOODS, moodView } from '../mood'
import { seedFromEntries } from '../galleryStore'
import { TILE_OPTIONS, TILE_URL, toDisplay } from '../mapTiles'

const route = useRoute()
const router = useRouter()

const entry = ref<Entry | null>(null)
const loading = ref(true)
const error = ref('')
const lightbox = ref<Media | null>(null)
const photoIndex = ref(0)
const deleting = ref(false)
const hiding = ref(false)
const askPassword = ref(false)
const password = ref('')
const deleteError = ref('')
const mapEl = ref<HTMLDivElement | null>(null)

// 编辑态：只有真的改了才提交，改完立刻刷新这一条
const editing = ref(false)
const saving = ref(false)
const saveError = ref('')
const draftContent = ref('')
const draftWhen = ref('')
const draftPlace = ref('')
const draftMood = ref('')
const moodInfo = computed(() => moodView(entry.value?.mood))
const textarea = ref<HTMLTextAreaElement | null>(null)

// 编辑态里的图片：标了「将删除」的 id，和还没上传的新文件（带本地预览 URL）
const removedIds = ref<number[]>([])
const newFiles = ref<{ file: File; url: string }[]>([])
const uploading = ref('')
const fileInput = ref<HTMLInputElement | null>(null)

let map: L.Map | null = null

function goBack() {
  if (window.history.length > 1) router.back()
  else router.push({ name: 'timeline' })
}

async function load() {
  const id = Number(route.params.id)
  if (!Number.isFinite(id)) {
    error.value = '记录不存在'
    loading.value = false
    return
  }
  loading.value = true
  error.value = ''
  try {
    entry.value = await api.entry(id)
    seedFromEntries([entry.value])
    if (entry.value.lat !== null && entry.value.lng !== null) {
      // 等 DOM 里出现地图容器再初始化
      requestAnimationFrame(() => initMap())
    }
  } catch (err) {
    error.value = err instanceof Error ? err.message : '加载失败'
  } finally {
    loading.value = false
  }
}

function initMap() {
  if (!mapEl.value || !entry.value || map) return
  const [lat, lng] = toDisplay(entry.value.lat as number, entry.value.lng as number)
  map = L.map(mapEl.value, {
    center: [lat, lng],
    zoom: 15,
    zoomSnap: 0.25,
    wheelPxPerZoomLevel: 120,
    zoomControl: false,
    scrollWheelZoom: false
  })
  L.tileLayer(TILE_URL, TILE_OPTIONS).addTo(map)
  const thumb = entry.value.media[0]?.thumb_url
  // 别用 html: '<img src="...">' 拼字符串：壳（Capacitor）只改写属性赋值 / fetch / XHR.open，
  // innerHTML 里的相对地址会落到 https://localhost，App 里必破图（见决策记录 §5 第 13 条）。
  let icon: L.DivIcon
  if (thumb) {
    const img = document.createElement('img')
    img.src = thumb
    img.alt = ''
    img.width = 64
    img.height = 64
    img.draggable = false
    icon = L.divIcon({ className: 'lg-photo', html: img, iconSize: [64, 64], iconAnchor: [32, 32] })
  } else {
    const dot = document.createElement('i')
    icon = L.divIcon({ className: 'lg-pin', html: dot, iconSize: [18, 18], iconAnchor: [9, 9] })
  }
  L.marker([lat, lng], { icon }).addTo(map)
  // 从详情里点地图等于「去地图页看」
  map.on('click', () => router.push({ name: 'map' }))
}

onMounted(load)
watch(() => route.params.id, load)

onBeforeUnmount(() => {
  map?.remove()
  map = null
  window.removeEventListener('keydown', onKey)
})

function openLightbox(media: Media, index: number) {
  lightbox.value = media
  photoIndex.value = index
}

function closeLightbox() {
  lightbox.value = null
}

/** 下载原图：靠 download 属性让浏览器存文件，不走新窗口 */
async function downloadOriginal(media: Media) {
  const name = `留光-${(entry.value?.happened_at || '').slice(0, 10)}-${media.id}.jpg`
  try {
    const res = await fetch(media.original_url)
    if (!res.ok) throw new Error(String(res.status))
    const blob = await res.blob()
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = name
    document.body.appendChild(a)
    a.click()
    a.remove()
    URL.revokeObjectURL(url)
  } catch {
    error.value = '下载失败，原图链接可能过期了，刷新页面再试'
  }
}

function openDelete() {
  deleteError.value = ''
  password.value = ''
  askPassword.value = true
}

function closeDelete() {
  askPassword.value = false
  password.value = ''
  deleteError.value = ''
}

/** 删除要输密码：密码只用来挡误点，真正的删除在服务端只是打标记 */
async function confirmDelete() {
  if (!entry.value || deleting.value) return
  if (!password.value) {
    deleteError.value = '请输入密码'
    return
  }
  deleting.value = true
  deleteError.value = ''
  try {
    await api.deleteEntryWithPassword(entry.value.id, password.value)
    askPassword.value = false
    router.push({ name: 'timeline' })
  } catch (err) {
    deleteError.value = err instanceof Error ? err.message : '删除失败'
  } finally {
    deleting.value = false
  }
}

/** 隐藏：不删数据，时间轴/地图/报告里都看不到，设置页能恢复 */
async function hideEntry() {  if (!entry.value || hiding.value) return
  hiding.value = true
  try {
    await api.hideEntry(entry.value.id)
    router.push({ name: 'timeline' })
  } catch (err) {
    error.value = err instanceof Error ? err.message : '隐藏失败'
  } finally {
    hiding.value = false
  }
}

/** 进入编辑态：把当前值灌进草稿，时间换成 datetime-local 要的格式 */
function startEdit() {
  if (!entry.value) return
  draftContent.value = entry.value.content
  draftWhen.value = localTime(
    entry.value.happened_at,
    entry.value.happened_tz_offset
  ).replace(' ', 'T')
  draftPlace.value = entry.value.place_name ?? ''
  draftMood.value = entry.value.mood ?? ''
  removedIds.value = []
  clearNewFiles()
  saveError.value = ''
  editing.value = true
  requestAnimationFrame(() => {
    textarea.value?.focus()
    textarea.value?.setSelectionRange(draftContent.value.length, draftContent.value.length)
  })
}

function cancelEdit() {
  editing.value = false
  saveError.value = ''
  uploading.value = ''
  removedIds.value = []
  clearNewFiles()
}

/** 把待上传的本地预览 URL 释放掉，不然一直占内存 */
function clearNewFiles() {
  for (const item of newFiles.value) URL.revokeObjectURL(item.url)
  newFiles.value = []
}

/** 编辑时点图上的 ×：先只打标记，保存时才真的删 */
function toggleRemove(mediaId: number) {
  removedIds.value = removedIds.value.includes(mediaId)
    ? removedIds.value.filter((id) => id !== mediaId)
    : [...removedIds.value, mediaId]
}

function onPickFiles(event: Event) {
  const input = event.target as HTMLInputElement
  for (const file of Array.from(input.files ?? [])) {
    if (!file.type.startsWith('image/')) continue
    newFiles.value.push({ file, url: URL.createObjectURL(file) })
  }
  input.value = ''
}

function dropNew(index: number) {
  const [gone] = newFiles.value.splice(index, 1)
  if (gone) URL.revokeObjectURL(gone.url)
}

/** 保存：空字符串也要带上，否则后端不知道你是想清空 */
async function saveEdit() {
  if (!entry.value || saving.value) return
  saving.value = true
  saveError.value = ''
  try {
    const original = entry.value
    const payload: Record<string, unknown> = {}
    if (draftContent.value !== original.content) payload.content = draftContent.value.trim()
    if (draftPlace.value !== (original.place_name ?? '')) payload.place_name = draftPlace.value.trim()
    if (draftMood.value !== (original.mood ?? '')) payload.mood = draftMood.value.trim()
    // 输入框只显示到分钟。没改时间就保留原有的秒、毫秒与时区。
    const when = localTime(original.happened_at, original.happened_tz_offset).replace(' ', 'T')
    if (draftWhen.value && draftWhen.value !== when) {
      payload.happened_at = toLocalIso(draftWhen.value)
      payload.tz_offset_minutes = original.happened_tz_offset
    }
    const id = original.id
    if (Object.keys(payload).length) entry.value = await api.updateEntry(id, payload)

    // 图片：先把标了「将删除」的删掉，再逐张传新的。
    // 一边成功一边从草稿里去掉，中途失败时重试不会重复删/重复传。
    const total = newFiles.value.length
    while (removedIds.value.length) {
      const mediaId = removedIds.value[0]
      await api.deleteMedia(id, mediaId)
      removedIds.value = removedIds.value.slice(1)
    }
    while (newFiles.value.length) {
      uploading.value = total > 1 ? `正在上传图片 ${total - newFiles.value.length + 1}/${total}` : '正在上传图片…'
      await api.uploadMedia(id, newFiles.value[0].file)
      dropNew(0)
    }

    const fresh = await api.entry(id)
    entry.value = fresh
    seedFromEntries([fresh])
    uploading.value = ''
    editing.value = false
  } catch (err) {
    saveError.value = err instanceof Error ? err.message : '保存失败'
  } finally {
    uploading.value = ''
    saving.value = false
  }
}

function onKey(event: KeyboardEvent) {
  if (event.key === 'Escape') closeLightbox()
}

onMounted(() => window.addEventListener('keydown', onKey))
</script>

<template>
  <div class="detail">
    <header class="bar">
      <button class="back" @click="goBack">← 返回</button>
      <span v-if="entry" class="when">{{ dateTimeText(entry.happened_at, entry.happened_tz_offset) }}</span>
      <button v-if="entry && !editing" class="act" @click="startEdit">编辑</button>
      <button v-if="entry && !editing" class="act" :disabled="hiding" @click="hideEntry">
        {{ hiding ? '隐藏中…' : '隐藏' }}
      </button>
      <button v-if="entry && !editing" class="del" :disabled="deleting" @click="openDelete">删除</button>
    </header>

    <p v-if="error" class="error">{{ error }}</p>
    <p v-else-if="loading" class="loading">加载中…</p>

    <main v-else-if="entry" class="body">
      <div v-if="entry.media.length || editing" class="photos" :class="{ managing: editing }">
        <div
          v-for="(media, index) in entry.media"
          :key="media.id"
          class="ph"
          :class="{ gone: removedIds.includes(media.id) }"
        >
          <img
            :src="media.display_url"
            :width="media.width"
            :height="media.height"
            alt=""
            @click="editing ? null : openLightbox(media, index)"
          />
          <button
            v-if="editing"
            type="button"
            class="ph-x"
            :title="removedIds.includes(media.id) ? '恢复这张' : '删掉这张'"
            @click="toggleRemove(media.id)"
          >
            {{ removedIds.includes(media.id) ? '↺' : '×' }}
          </button>
          <span v-if="editing && removedIds.includes(media.id)" class="ph-tag">保存后删除</span>
        </div>

        <div v-for="(item, index) in newFiles" :key="item.url" class="ph new">
          <img :src="item.url" alt="" />
          <button type="button" class="ph-x" title="不要这张" @click="dropNew(index)">×</button>
          <span class="ph-tag">保存后添加</span>
        </div>

        <label v-if="editing" class="ph add">
          <input ref="fileInput" type="file" accept="image/*" multiple hidden @change="onPickFiles" />
          <span class="add-in">＋<small>加图</small></span>
        </label>
      </div>

      <template v-if="editing">
        <textarea ref="textarea" v-model="draftContent" class="edit-content" rows="6" />
        <div class="edit-fields">
          <label>
            <span>时间</span>
            <input v-model="draftWhen" type="datetime-local" />
          </label>
          <label>
            <span>地点</span>
            <input v-model="draftPlace" type="text" placeholder="比如：家楼下" />
          </label>
          <div class="edit-mood">
            <span>心情</span>
            <div class="moods">
              <button
                v-for="item in MOODS"
                :key="item.key"
                type="button"
                class="mood-chip"
                :class="{ on: draftMood === item.key }"
                @click="draftMood = draftMood === item.key ? '' : item.key"
              >
                <i aria-hidden="true">{{ item.emoji }}</i>
                {{ item.label }}
              </button>
            </div>
          </div>
        </div>
        <p v-if="saveError" class="edit-err">{{ saveError }}</p>
        <p class="edit-hint">图片右上角 × 是删掉那张，＋ 可以再补几张；点保存才真正生效。</p>
        <div class="edit-actions">
          <button class="edit-btn ghost" :disabled="saving" @click="cancelEdit">取消</button>
          <button class="edit-btn primary" :disabled="saving" @click="saveEdit">
            {{ uploading || (saving ? '保存中…' : '保存') }}
          </button>
        </div>
      </template>

      <template v-else>
        <p v-if="entry.content" class="content">{{ entry.content }}</p>

        <dl class="facts">
          <div>
            <dt>时间</dt>
            <dd>{{ dateTimeText(entry.happened_at, entry.happened_tz_offset) }}</dd>
          </div>
          <div v-if="entry.place_name">
            <dt>地点</dt>
            <dd>{{ entry.place_name }}</dd>
          </div>
          <div v-if="moodInfo" class="mood-line">
            <dt>心情</dt>
            <dd><span class="mood">{{ moodInfo.emoji }} {{ moodInfo.label }}</span></dd>
          </div>
        </dl>

        <p v-if="entry.edit_count > 0" class="edit-meta">
          第 {{ entry.edit_count }} 次编辑
          <template v-if="entry.last_edited_at">
            · 最后编辑于 {{ dateTimeText(entry.last_edited_at, entry.happened_tz_offset) }}
          </template>
        </p>
      </template>

      <div v-if="entry.lat !== null && entry.lng !== null" class="map-wrap">
        <div ref="mapEl" class="map"></div>
        <span class="map-tip">点地图看全部地点</span>
      </div>
    </main>

    <Teleport to="body">
    <div v-if="askPassword" class="sheet-mask" @click.self="closeDelete">
      <div class="sheet">
        <h3>删除这条记录？</h3>
        <p class="sheet-tip">
          删除后时间轴、地图、AI 回顾里都不再出现，你自己也恢复不了（要管理员在后台取消删除）。
          输入登录密码确认。
        </p>
        <input
          v-model="password"
          type="password"
          class="sheet-input"
          placeholder="当前账号的密码"
          autocomplete="current-password"
          @keydown.enter="confirmDelete"
        />
        <p v-if="deleteError" class="sheet-err">{{ deleteError }}</p>
        <div class="sheet-actions">
          <button class="sheet-btn ghost" @click="closeDelete">取消</button>
          <button class="sheet-btn danger" :disabled="deleting" @click="confirmDelete">
            {{ deleting ? '删除中…' : '确认删除' }}
          </button>
        </div>
      </div>
    </div>

    </Teleport>

    <div v-if="lightbox" class="lightbox" @click.self="closeLightbox">
      <div class="lb-inner">
        <img :src="lightbox.display_url" alt="" @click="closeLightbox" />
        <div class="lb-bar" @click.stop>
          <span class="lb-idx">
            {{ photoIndex + 1 }} / {{ entry?.media.length }}
          </span>
          <button class="lb-btn" @click="downloadOriginal(lightbox)">下载原图</button>
          <button class="lb-btn ghost" @click="closeLightbox">关闭</button>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.detail {
  /* 百分比跟着外层滚动容器（App.main）的高度走，写成 100dvh 会多出一截可滚的空白 */
  min-height: 100%;
  background: var(--paper);
}

/* 编辑态 */
.edit-content {
  display: block;
  width: 100%;
  margin: 6px 0 0;
  padding: 14px 16px;
  border: 1px solid var(--line);
  border-radius: 14px;
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: 15px;
  line-height: 1.75;
  resize: vertical;
  outline: none;
}
.edit-content:focus {
  border-color: var(--accent, var(--ink));
}
.edit-fields {
  display: grid;
  gap: 10px;
  width: 100%;
  margin: 12px 0 0;
}
.edit-fields label {
  display: grid;
  grid-template-columns: 52px minmax(0, 1fr);
  align-items: center;
  gap: 10px;
}
.edit-fields span {
  font-size: 13px;
  color: var(--faint);
}
.edit-fields input {
  width: 100%;
  padding: 9px 12px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: 14px;
  outline: none;
}
.edit-fields input:focus {
  border-color: var(--accent, var(--ink));
}
.edit-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  width: 100%;
  margin: 14px 0 0;
}
.edit-btn {
  padding: 8px 18px;
  border-radius: 999px;
  border: 1px solid var(--line);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: 14px;
  cursor: pointer;
}
.edit-btn.primary {
  border-color: transparent;
  background: var(--accent, var(--ink));
  color: var(--on-accent);
}
.edit-btn:disabled {
  opacity: 0.6;
  cursor: default;
}
.edit-err {
  margin: 10px 0 0;
  font-size: 13px;
  color: #b3452f;
}
.edit-hint {
  margin: 10px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--faint);
}
.edit-meta {
  margin: 10px 0 0;
  font-size: 12px;
  color: var(--faint);
}
.bar {
  position: sticky;
  top: 0;
  z-index: 5;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  max-width: 720px;
  margin: 0 auto;
  padding: 14px 14px 10px;
  background: var(--paper);
  background: color-mix(in srgb, var(--paper) 92%, transparent);
  backdrop-filter: blur(6px);
}
.back {
  padding: 7px 14px;
  border-radius: 999px;
  border: 1px solid var(--line);
  background: var(--surface);
  color: var(--muted);
  font-size: 13px;
  cursor: pointer;
}
.back:hover {
  color: var(--ink);
  border-color: #d8cbbc;
}
.when {
  margin-right: auto;
  font-size: 12px;
  color: var(--faint);
}
.body {
  max-width: 720px;
  margin: 0 auto;
  padding: 4px 14px 60px;
  display: grid;
  gap: 16px;
}
.photos {
  display: grid;
  gap: 8px;
}
.photos img {
  width: 100%;
  height: auto;
  border-radius: 16px;
  cursor: zoom-in;
  background: #f4eee6;
  display: block;
}

/* 编辑态：图片变成缩略图网格，能标删除、能加新图 */
.photos.managing {
  grid-template-columns: repeat(auto-fill, minmax(92px, 1fr));
}
.photos.managing .ph {
  position: relative;
  aspect-ratio: 1 / 1;
  border-radius: 14px;
  overflow: hidden;
  background: #f4eee6;
}
.photos.managing .ph img {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  object-fit: cover;
  border-radius: 0;
  cursor: default;
}
.photos.managing .ph.gone img {
  opacity: 0.28;
  filter: grayscale(1);
}
.photos.managing .ph-x {
  position: absolute;
  top: 4px;
  right: 4px;
  width: 24px;
  height: 24px;
  padding: 0;
  border: 0;
  border-radius: 50%;
  background: rgba(20, 14, 8, 0.62);
  color: #fff;
  font-size: 14px;
  line-height: 24px;
  cursor: pointer;
}
.photos.managing .ph-tag {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  padding: 3px 0;
  text-align: center;
  font-size: 10px;
  line-height: 1.4;
  color: #fff;
  background: rgba(20, 14, 8, 0.55);
}
.photos.managing .ph.new .ph-tag {
  background: rgba(122, 82, 48, 0.78);
}
.photos.managing .ph.add {
  display: grid;
  place-items: center;
  aspect-ratio: 1 / 1;
  border: 1px dashed var(--line, #d9cfc2);
  border-radius: 14px;
  color: var(--faint);
  font-size: 18px;
  cursor: pointer;
}
.photos.managing .ph.add small {
  display: block;
  font-size: 11px;
  line-height: 1.6;
}
.content {
  margin: 0;
  font-size: 16px;
  line-height: 1.8;
  white-space: pre-wrap;
  word-break: break-word;
  color: var(--ink);
}
.facts {
  margin: 0;
  display: grid;
  gap: 8px;
  padding: 14px 16px;
  border-radius: 14px;
  background: var(--surface);
  border: 1px solid #f2eae0;
}
.facts div {
  display: flex;
  gap: 12px;
  font-size: 14px;
}
.facts dt {
  flex: 0 0 44px;
  color: var(--faint);
}
.facts dd {
  margin: 0;
  color: var(--ink);
}
.mood-line dd {
  display: flex;
  align-items: center;
}
.mood {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 10px;
  font-size: 12.5px;
  color: var(--accent);
  background: var(--accent-soft);
  border-radius: 999px;
}
.edit-mood {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  font-size: 14px;
  color: var(--faint);
}
.edit-mood > span {
  flex: 0 0 44px;
  padding-top: 5px;
}
.moods {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  min-width: 0;
}
.mood-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 5px 10px;
  font-size: 12.5px;
  font-family: inherit;
  color: var(--muted);
  background: var(--soft);
  border: 1px solid transparent;
  border-radius: 999px;
  cursor: pointer;
  transition: background 0.15s ease, color 0.15s ease, border-color 0.15s ease;
}
.mood-chip i {
  font-style: normal;
  font-size: 14px;
  line-height: 1;
}
.mood-chip:hover {
  border-color: var(--line);
}
.mood-chip.on {
  color: var(--on-accent);
  background: var(--accent);
  border-color: var(--accent);
}
.map-wrap {
  position: relative;
  border-radius: 16px;
  overflow: hidden;
  border: 1px solid var(--soft);
}
.map {
  height: 220px;
  background: var(--soft);
}
/* 详情页地图上的照片针：白边 + 阴影，和地图页的 .lg-photo 一个观感 */
.lg-photo {
  background: none;
  border: none;
}
.lg-photo img {
  display: block;
  object-fit: cover;
  border-radius: 14px;
  border: 3px solid #fff;
  box-shadow: 0 6px 18px rgba(60, 40, 20, 0.38);
}
.lg-pin {
  background: none;
  border: none;
}
.lg-pin i {
  display: block;
  width: 18px;
  height: 18px;
  border-radius: 50%;
  background: var(--accent, #7a5230);
  border: 3px solid #fff;
  box-shadow: 0 2px 8px rgba(40, 25, 12, 0.45);
}
.map-tip {
  position: absolute;
  right: 10px;
  bottom: 10px;
  padding: 4px 10px;
  border-radius: 999px;
  background: rgba(61, 44, 30, 0.78);
  color: var(--on-accent);
  font-size: 11px;
  z-index: 400;
}
.error,
.loading {
  text-align: center;
  color: var(--faint);
  font-size: 14px;
  padding: 40px 0;
}
.error {
  color: #c0392b;
}
.act {
  padding: 6px 12px;
  border: 1px solid var(--line);
  border-radius: 999px;
  background: var(--surface);
  color: #6b5442;
  font-size: 13px;
  cursor: pointer;
}
.act:hover:not(:disabled) {
  background: #faf5ef;
}

.sheet-mask {
  position: fixed;
  inset: 0;
  z-index: 80;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
  background: rgba(16, 11, 8, 0.55);
}
.sheet {
  width: min(380px, 100%);
  padding: 20px 20px 16px;
  border-radius: 18px;
  background: var(--surface);
  box-shadow: 0 18px 50px rgba(0, 0, 0, 0.28);
}
.sheet h3 {
  margin: 0 0 8px;
  font-size: 16px;
  color: var(--ink);
}
.sheet-tip {
  margin: 0 0 12px;
  font-size: 13px;
  line-height: 1.7;
  color: #8a7666;
}
.sheet-input {
  width: 100%;
  padding: 10px 12px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: var(--surface);
  font-size: 14px;
  color: var(--ink);
}
.sheet-err {
  margin: 8px 0 0;
  font-size: 12px;
  color: #b4553f;
}
.sheet-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 14px;
}
.sheet-btn {
  padding: 8px 14px;
  border: none;
  border-radius: 999px;
  font-size: 13px;
  cursor: pointer;
}
.sheet-btn.ghost {
  background: #f4ece3;
  color: #6b5442;
}
.sheet-btn.danger {
  background: #b4553f;
  color: #fff8f4;
}
.sheet-btn:disabled {
  opacity: 0.7;
  cursor: default;
}

.del {
  margin-left: 0;
  padding: 6px 12px;
  border: 1px solid #e8d5cf;
  border-radius: 999px;
  background: var(--surface);
  color: #b4553f;
  font-size: 13px;
  cursor: pointer;
}
.del:hover:not(:disabled) {
  background: #fdf1ed;
}
.del:disabled {
  opacity: 0.6;
  cursor: default;
}

.lb-inner {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  max-width: min(92vw, 1100px);
}
.lb-bar {
  display: flex;
  align-items: center;
  gap: 10px;
}
.lb-idx {
  color: #e8ddd2;
  font-size: 13px;
  font-variant-numeric: tabular-nums;
}
.lb-btn {
  padding: 7px 14px;
  border: none;
  border-radius: 999px;
  background: var(--on-accent);
  color: var(--ink);
  font-size: 13px;
  cursor: pointer;
}
.lb-btn.ghost {
  background: transparent;
  color: #f0e6da;
  border: 1px solid #6b5b4d;
}

.lightbox {
  position: fixed;
  inset: 0;
  z-index: 999;
  display: grid;
  place-items: center;
  padding: 20px;
  background: rgba(16, 11, 8, 0.97);
  cursor: zoom-out;
}
.lightbox img {
  box-shadow: 0 18px 50px rgba(0, 0, 0, 0.55);
  cursor: zoom-out;
  max-width: 100%;
  max-height: 100%;
  border-radius: 8px;
}
</style>

<style>
/* 详情页小地图里的照片针沿用地图页的样式 */
.detail .lg-photo {
  background: none;
  border: none;
}
.detail .lg-photo img {
  width: 64px;
  height: 64px;
  object-fit: cover;
  border-radius: 14px;
  border: 3px solid #fff;
  box-shadow: 0 6px 18px rgba(60, 40, 20, 0.38);
}
</style>
