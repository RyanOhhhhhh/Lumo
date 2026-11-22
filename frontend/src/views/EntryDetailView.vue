<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import L from 'leaflet'
import 'leaflet/dist/leaflet.css'
import { api, localTime, type Entry } from '../api'
import { TILE_OPTIONS, TILE_URL, toDisplay } from '../mapTiles'

const route = useRoute()
const router = useRouter()

const entry = ref<Entry | null>(null)
const loading = ref(true)
const error = ref('')
const lightbox = ref<string | null>(null)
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

function closeLightbox() {
  lightbox.value = null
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
    </header>

    <p v-if="error" class="error">{{ error }}</p>
    <p v-else-if="loading" class="loading">加载中…</p>

    <main v-else-if="entry" class="body">
      <div v-if="entry.media.length" class="photos">
        <img
          v-for="media in entry.media"
          :key="media.id"
          :src="media.display_url"
          :width="media.width"
          :height="media.height"
          alt=""
          @click="lightbox = media.display_url"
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

    <div v-if="lightbox" class="lightbox" @click="closeLightbox">
      <img :src="lightbox" alt="" />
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
.lightbox {
  position: fixed;
  inset: 0;
  z-index: 999;
  display: grid;
  place-items: center;
  padding: 20px;
  background: rgba(20, 14, 10, 0.92);
  cursor: zoom-out;
}
.lightbox img {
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
