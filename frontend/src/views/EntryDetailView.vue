<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import L from 'leaflet'
import 'leaflet/dist/leaflet.css'
import { api, localTime, type Entry, type Media } from '../api'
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
  const icon = thumb
    ? L.divIcon({
        className: 'lg-photo',
        html: `<img src="${thumb}" alt="" />`,
        iconSize: [64, 64],
        iconAnchor: [32, 32]
      })
    : L.divIcon({ className: 'lg-pin', html: '<i></i>', iconSize: [18, 18], iconAnchor: [9, 9] })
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
async function hideEntry() {
  if (!entry.value || hiding.value) return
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

function onKey(event: KeyboardEvent) {
  if (event.key === 'Escape') closeLightbox()
}

onMounted(() => window.addEventListener('keydown', onKey))
</script>

<template>
  <div class="detail">
    <header class="bar">
      <button class="back" @click="goBack">← 返回</button>
      <span v-if="entry" class="when">{{ localTime(entry.happened_at, entry.happened_tz_offset) }}</span>
      <button v-if="entry" class="act" :disabled="hiding" @click="hideEntry">
        {{ hiding ? '隐藏中…' : '隐藏' }}
      </button>
      <button v-if="entry" class="del" :disabled="deleting" @click="openDelete">删除</button>
    </header>

    <p v-if="error" class="error">{{ error }}</p>
    <p v-else-if="loading" class="loading">加载中…</p>

    <main v-else-if="entry" class="body">
      <div v-if="entry.media.length" class="photos">
        <img
          v-for="(media, index) in entry.media"
          :key="media.id"
          :src="media.display_url"
          :width="media.width"
          :height="media.height"
          alt=""
          @click="openLightbox(media, index)"
        />
      </div>

      <p v-if="entry.content" class="content">{{ entry.content }}</p>

      <dl class="facts">
        <div>
          <dt>时间</dt>
          <dd>{{ localTime(entry.happened_at, entry.happened_tz_offset) }}</dd>
        </div>
        <div v-if="entry.place_name">
          <dt>地点</dt>
          <dd>{{ entry.place_name }}</dd>
        </div>
        <div v-if="entry.mood">
          <dt>心情</dt>
          <dd>{{ entry.mood }}</dd>
        </div>
      </dl>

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
  min-height: 100dvh;
  background: #fdfbf8;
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
  background: rgba(253, 251, 248, 0.92);
  backdrop-filter: blur(6px);
}
.back {
  padding: 7px 14px;
  border-radius: 999px;
  border: 1px solid #e6ded4;
  background: #fff;
  color: #7a6a5c;
  font-size: 13px;
  cursor: pointer;
}
.back:hover {
  color: #3d2c1e;
  border-color: #d8cbbc;
}
.when {
  margin-right: auto;
  font-size: 12px;
  color: #a89a8c;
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
.content {
  margin: 0;
  font-size: 16px;
  line-height: 1.8;
  white-space: pre-wrap;
  word-break: break-word;
  color: #3d2c1e;
}
.facts {
  margin: 0;
  display: grid;
  gap: 8px;
  padding: 14px 16px;
  border-radius: 14px;
  background: #fff;
  border: 1px solid #f2eae0;
}
.facts div {
  display: flex;
  gap: 12px;
  font-size: 14px;
}
.facts dt {
  flex: 0 0 44px;
  color: #a89a8c;
}
.facts dd {
  margin: 0;
  color: #3d2c1e;
}
.map-wrap {
  position: relative;
  border-radius: 16px;
  overflow: hidden;
  border: 1px solid #efe6db;
}
.map {
  height: 220px;
  background: #f6f1ea;
}
.map-tip {
  position: absolute;
  right: 10px;
  bottom: 10px;
  padding: 4px 10px;
  border-radius: 999px;
  background: rgba(61, 44, 30, 0.78);
  color: #fff7ee;
  font-size: 11px;
  z-index: 400;
}
.error,
.loading {
  text-align: center;
  color: #a89a8c;
  font-size: 14px;
  padding: 40px 0;
}
.error {
  color: #c0392b;
}
.act {
  padding: 6px 12px;
  border: 1px solid #e6ded4;
  border-radius: 999px;
  background: #fff;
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
  background: #fffdfa;
  box-shadow: 0 18px 50px rgba(0, 0, 0, 0.28);
}
.sheet h3 {
  margin: 0 0 8px;
  font-size: 16px;
  color: #3d2c1e;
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
  border: 1px solid #e6ded4;
  border-radius: 10px;
  background: #fff;
  font-size: 14px;
  color: #3d2c1e;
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
  background: #fff;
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
  background: #fff7ee;
  color: #3d2c1e;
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
