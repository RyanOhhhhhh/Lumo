<script setup lang="ts">
import { computed, watch, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import L from 'leaflet'
import 'leaflet/dist/leaflet.css'
import { api, localTime, type MapPin } from '../api'
import { TILE_OPTIONS, TILE_URL, toDisplay } from '../mapTiles'
import { readMapView, writeMapView } from '../mapState'
import { loadPrefs } from '../settings'

const router = useRouter()
const container = ref<HTMLDivElement | null>(null)
type PhotoPin = MapPin & { thumb_url: string }
const source = ref<PhotoPin[]>([])
const year = ref('')
const month = ref('')
const place = ref('')
const trip = ref('')
const routeDays = computed(() => [...new Set(dates.value.map(d => d.slice(0,10)))].sort().reverse())
let path: L.Polyline | undefined
const dates = computed(() => source.value.map(pin => localTime(pin.happened_at, pin.happened_tz_offset)))
const years = computed(() => [...new Set(dates.value.map(d => d.slice(0, 4)))].sort().reverse())
const pins = computed(() => source.value.filter((pin, i) =>
  (!trip.value || dates.value[i].startsWith(trip.value)) &&
  (!year.value || dates.value[i].startsWith(year.value)) &&
  (!month.value || dates.value[i].slice(5, 7) === month.value) &&
  (!place.value || (pin.place_name ?? '').includes(place.value.trim()))))
watch([year, month, place, trip], () => { drawTrip(); draw(); if (pins.value.length) fitView() })
const loading = ref(false)
const error = ref('')

let map: L.Map | null = null
let markers: L.LayerGroup | null = null
// 缩放到不同层级时把照片换个尺寸，像地图相册那样
let sizeBucket = 0
let resizeObserver: ResizeObserver | null = null
// 用户自己拖过地图之后，就不再因为窗口变化把他拽回原来的视野
let userMoved = false
// 上次离开地图时停在哪：有就恢复，没有就按记录范围自动框一次
let restoredView = false

const SIZE_BUCKETS = [
  { maxZoom: 10, size: 72 },
  { maxZoom: 13, size: 88 },
  { maxZoom: 22, size: 104 }
]

function thumbSize(): number {
  const zoom = map?.getZoom() ?? 4
  const bucket = SIZE_BUCKETS.findIndex((item) => zoom <= item.maxZoom)
  sizeBucket = bucket < 0 ? SIZE_BUCKETS.length - 1 : bucket
  return SIZE_BUCKETS[sizeBucket].size
}

interface Cluster {
  pin: PhotoPin
  members: PhotoPin[]
  point: L.Point
}

/** 缩小时屏幕上挨在一起的记录合成一个，只留最新的那条当代表 */
const projected = new WeakMap<PhotoPin, ReturnType<typeof toDisplay>>()
function displayPoint(pin: PhotoPin) {
  let coords = projected.get(pin)
  if (!coords) {
    coords = toDisplay(pin.lat, pin.lng)
    projected.set(pin, coords)
  }
  return coords
}

function clusterPins(list: PhotoPin[], size: number): Cluster[] {
  if (!map) return []
  const threshold = size * 1.15
  const bounds = map.getSize()
  const cells = new Map<string, Cluster[]>()
  const clusters: Cluster[] = []
  for (const pin of list) {
    const [lat, lng] = displayPoint(pin)
    const point = map.latLngToContainerPoint(L.latLng(lat, lng))
    if (point.x < -threshold || point.y < -threshold ||
        point.x > bounds.x + threshold || point.y > bounds.y + threshold) continue
    const x = Math.floor(point.x / threshold)
    const y = Math.floor(point.y / threshold)
    let near: Cluster | undefined
    for (let i = x - 1; i <= x + 1 && !near; i++) {
      for (let j = y - 1; j <= y + 1 && !near; j++) {
        near = cells.get(i + ',' + j)?.find(c => c.point.distanceTo(point) <= threshold)
      }
    }
    if (near) near.members.push(pin)
    else {
      const cluster = { pin, members: [pin], point }
      clusters.push(cluster)
      const key = x + ',' + y
      cells.set(key, [...(cells.get(key) ?? []), cluster])
    }
  }
  return clusters
}

function photoIcon(pin: PhotoPin, size: number, count: number): L.DivIcon {
  // 用 DOM 节点而不是拼 HTML 字符串：App 壳（Capacitor）靠改写 <img src> 的 setter
  // 把 '/api/...' 换成服务器绝对地址，而 innerHTML 解析不经过 setter，
  // 拼字符串的话这里会一直去请求壳自己的 origin（https://localhost）→ 全部破图。
  const body = document.createElement('div')
  body.className = 'lg-photo-body'
  const img = document.createElement('img')
  img.src = pin.thumb_url
  img.style.width = `${size}px`
  img.style.height = `${size}px`
  img.alt = ''
  body.appendChild(img)
  // 合在一起时右下角挂个数字，告诉用户下面还压着几张
  if (count > 1) {
    const badge = document.createElement('i')
    badge.className = 'lg-badge'
    badge.textContent = String(count)
    body.appendChild(badge)
  }
  return L.divIcon({
    className: 'lg-photo',
    html: body,
    iconSize: [size, size],
    iconAnchor: [size / 2, size / 2]
  })
}

const chooser = ref<HTMLDialogElement>()
const choices = ref<PhotoPin[]>([])
function openCluster(cluster: Cluster) {
  if (!map) return
  if (cluster.members.length > 1) {
    // 合着的就放大把它们拆开；已经很近了就再推两级
    if (map.getZoom() >= 18 || cluster.members.every(p => p.lat === cluster.pin.lat && p.lng === cluster.pin.lng)) {
      choices.value = cluster.members
      chooser.value?.showModal()
      return
    }
    if (map.getZoom() >= 13) {
      const [lat, lng] = displayPoint(cluster.pin)
      map.flyTo([lat, lng], Math.min(map.getZoom() + 2, 18))
    } else {
      const bounds = L.latLngBounds(
        cluster.members.map((pin) => {
          const [lat, lng] = toDisplay(pin.lat, pin.lng)
          return [lat, lng] as [number, number]
        })
      )
      map.flyToBounds(bounds, { padding: [90, 90], maxZoom: 14 })
    }
    return
  }
  router.push({ name: 'entry', params: { id: cluster.pin.id } })
}

const visible = new Map<number, { marker: L.Marker; tag: string; cluster: Cluster }>()
function drawTrip() {
  path?.remove()
  path = undefined
  if (!map || !trip.value || pins.value.length < 2) return
  path = L.polyline([...pins.value].reverse().map(p => L.latLng(...displayPoint(p))), {
    color: '#ab5433', weight: 3, dashArray: '6 7', interactive: false
  }).addTo(map)
}
function draw() {
  if (!map) return
  const stale = new Set(visible.keys())
  markers ??= L.layerGroup().addTo(map)
  const size = thumbSize()

  for (const cluster of clusterPins(pins.value, size)) {
    const [lat, lng] = displayPoint(cluster.pin)
    const id = cluster.pin.id
    stale.delete(id)
    const tag = [lat, lng, size, cluster.members.length, cluster.pin.thumb_url].join('|')
    const old = visible.get(id)
    if (old?.tag === tag) {
      old.cluster = cluster
      continue
    }
    if (old) markers.removeLayer(old.marker)
    const marker = L.marker([lat, lng], {
      icon: photoIcon(cluster.pin, size, cluster.members.length),
      riseOnHover: true
    })
    const entry = { marker, tag, cluster }
    visible.set(id, entry)
    marker.on('click', () => openCluster(entry.cluster))
    markers.addLayer(marker)
  }
  for (const id of stale) {
    markers.removeLayer(visible.get(id)!.marker)
    visible.delete(id)
  }
}

let drawTimer: number | undefined
function scheduleDraw() {
  if (drawTimer) window.clearTimeout(drawTimer)
  drawTimer = window.setTimeout(() => draw(), 120)
}

let saveTimer: number | undefined
/** 记住当前视野：切模块、点进记录再回来都停在这里 */
function saveView() {
  if (!map) return
  if (saveTimer) window.clearTimeout(saveTimer)
  saveTimer = window.setTimeout(() => writeCurrentView(), 250)
}

function writeCurrentView() {
  if (!map) return
  const center = map.getCenter()
  writeMapView({ lat: center.lat, lng: center.lng, zoom: map.getZoom() })
}

function fitView() {
  if (!map) return
  if (pins.value.length === 1) {
    const [lat, lng] = toDisplay(pins.value[0].lat, pins.value[0].lng)
    map.setView([lat, lng], 13)
  } else if (pins.value.length > 1) {
    const bounds = L.latLngBounds(
      pins.value.map((pin) => {
        const [lat, lng] = toDisplay(pin.lat, pin.lng)
        return [lat, lng] as [number, number]
      })
    )
    map.fitBounds(bounds, { padding: [56, 56], maxZoom: 15 })
  }
}

async function load(force = false) {
  loading.value = true
  error.value = ''
  try {
    const result = await api.mapPoints(force)
    if (!map) return
    // 旧接口可能包含纯文字记录，先过滤再计算取景范围和聚合数量。
    source.value = result.items.filter((pin): pin is PhotoPin => Boolean(pin.thumb_url))
    drawTrip()
    draw()
    if (!restoredView && !userMoved) fitView()
  } catch (err) {
    error.value = err instanceof Error ? err.message : '加载失败'
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  if (!container.value) return
  // 先拿到偏好：地图视野记多久由设置项决定（永久 / 本次会话 / 不记）
  await loadPrefs()
  if (!container.value) return
  const saved = readMapView()
  if (saved) {
    restoredView = true
    // 恢复的视野就是用户自己选的，别再让窗口变化去 fitView 打扰他
    userMoved = true
  }
  map = L.map(container.value, {
    center: saved ? [saved.lat, saved.lng] : [34.5, 108.0],
    zoom: saved ? saved.zoom : 4,
    // 这几项决定了滚轮缩放的手感：默认按整档跳，一格就是一级，
    // 国内地图要一级一级放大看着很僵。放开到 0.25 一档、0.5 一级就顺了。
    zoomSnap: 0.25,
    zoomDelta: 0.5,
    wheelPxPerZoomLevel: 120,
    wheelDebounceTime: 30,
    zoomAnimation: true,
    fadeAnimation: true,
    markerZoomAnimation: true,
    zoomControl: true,
    worldCopyJump: true
  })
  L.tileLayer(TILE_URL, TILE_OPTIONS).addTo(map)
  map.on('dragstart', () => {
    userMoved = true
  })
  // 缩放、平移都会改变照片在屏幕上的距离：重新算一次要不要合并
  map.on('zoomend moveend', () => {
    scheduleDraw()
    saveView()
  })
  // 手机横竖屏切换、窗口拉伸、侧栏折叠都会改容器尺寸，
  // 不通知 Leaflet 的话瓦片和标记会按旧尺寸摆放，照片跑到屏幕外
  resizeObserver = new ResizeObserver(() => {
    map?.invalidateSize()
    if (!userMoved) fitView()
  })
  resizeObserver.observe(container.value)
  load()
})

onBeforeUnmount(() => {
  if (drawTimer) window.clearTimeout(drawTimer)
  if (saveTimer) window.clearTimeout(saveTimer)
  // 卸载前把最后一帧的视野写掉，否则刚拖完就点进记录会丢掉这次移动
  writeCurrentView()
  resizeObserver?.disconnect()
  resizeObserver = null
  map?.remove()
  map = null
})
</script>

<template>
  <div class="map-page">
    <dialog ref="chooser" aria-label="附近的记录" class="pin-list">
      <button class="ghost" @click="chooser?.close()">关闭</button>
      <button v-for="p in choices" :key="p.id" @click="router.push('/entry/' + p.id)">
        <img :src="p.thumb_url" width="52" height="52" loading="lazy" alt="" />
        {{ localTime(p.happened_at, p.happened_tz_offset) }}
      </button>
    </dialog>
    <header class="page-head">
      <div>
        <h1>地图</h1>
        <p>点照片，回看那天的记录</p>
      </div>
      <div class="head-actions">
        <span v-if="pins.length" class="count">{{ pins.length }} 条记录</span>
        <button class="ghost" :disabled="loading" @click="load(true)">
          {{ loading ? '刷新中…' : '刷新' }}
        </button>
      </div>
    </header>

    <div class="map-filter">
      <select v-model="year" aria-label="足迹年份"><option value="">全部年份</option><option v-for="y in years" :key="y">{{ y }}</option></select>
      <select v-model="month" aria-label="足迹月份"><option value="">全部月份</option><option v-for="m in 12" :key="m" :value="String(m).padStart(2,'0')">{{ m }} 月</option></select>
      <input type="search" placeholder="查找地点" v-model="place" aria-label="查找地点" />
      <select v-model="trip" aria-label="每日轨迹" @change="year = month = place = ''">
        <option value="">每日轨迹</option><option v-for="date in routeDays" :key="date">{{ date }}</option>
      </select>
      <button v-if="trip && pins.length" @click="choices = [...pins].reverse(); chooser?.showModal()">当天行程</button>
      <button v-if="year || month || place || trip" @click="year = month = place = trip = ''">重置</button>
      <small v-if="trip">虚线按时间连接照片地点，仅示意顺序</small>
    </div>
    <div class="map-wrap">
      <div ref="container" class="map"></div>

      <p v-if="error" class="error">{{ error }}</p>

      <div v-if="!loading && !error && !pins.length" class="empty-tip">
        还没有带地点的照片记录。添加照片和地点后，就能在这里看到。
      </div>
    </div>
  </div>
</template>

<style scoped>
.map-page {
  display: flex;
  flex-direction: column;
  height: 100%;
  /* 地图页要正好占满滚动容器剩下的高度，不能再按 100dvh 撑（会超出可视区） */
  min-height: 100%;
}
.page-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 12px;
  padding: 18px 24px 12px;
}
.page-head h1 {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
}
.page-head p {
  margin: 4px 0 0;
  font-size: 13px;
  color: var(--faint);
}
.head-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}
.count {
  font-size: 13px;
  color: var(--faint);
}
.ghost {
  padding: 7px 14px;
  border-radius: 999px;
  border: 1px solid var(--line);
  background: var(--surface);
  color: var(--muted);
  font-size: 13px;
  cursor: pointer;
}
.ghost:disabled {
  opacity: 0.6;
  cursor: default;
}
.map-wrap {
  position: relative;
  flex: 1;
  min-height: 420px;
  margin: 0 24px 24px;
  border-radius: 18px;
  overflow: hidden;
  border: 1px solid var(--soft);
  background: var(--soft);
}
.map {
  width: 100%;
  height: 100%;
  min-height: 420px;
}
.error {
  position: absolute;
  left: 50%;
  top: 16px;
  transform: translateX(-50%);
  margin: 0;
  padding: 6px 14px;
  border-radius: 999px;
  background: #fdecea;
  color: #c0392b;
  font-size: 13px;
}
.empty-tip {
  position: absolute;
  left: 50%;
  bottom: 20px;
  transform: translateX(-50%);
  padding: 10px 18px;
  border-radius: 999px;
  background: rgba(61, 44, 30, 0.86);
  color: var(--on-accent);
  font-size: 13px;
  white-space: nowrap;
}

@media (max-width: 760px) {
  .map-page {
    /* 手机 / App：高度交给外层滚动容器，地图正好铺满标题以下 */
    height: 100%;
  }
  .map-wrap {
    flex: 1;
    min-height: 0;
    margin: 0 12px 12px;
    border-radius: 14px;
  }
  .map {
    min-height: 0;
  }
  .page-head {
    padding: 14px 14px 10px;
  }
  .empty-tip {
    white-space: normal;
    width: max-content;
    max-width: calc(100% - 24px);
    text-align: center;
    border-radius: 14px;
  }
}
.pin-list { max-height: 65vh; border: none; border-radius: 18px; }
.pin-list button { display: flex; align-items: center; gap: 12px; padding: 8px; }
.pin-list img { object-fit: cover; border-radius: 8px; }
.map-filter { display:flex; flex-wrap:wrap; gap:6px; padding:0 14px 10px; }
.map-filter input { flex:1; min-width:100px; }
.map-filter select, .map-filter input { padding:6px; border-radius:12px; border:1px solid #ad907855; }
</style>

<style>
/* Leaflet 注入的 DOM 不受 scoped 约束，这几个类必须放全局 */
/* 地图相册的照片针：白边 + 阴影，放大纸片感 */
.lg-photo {
  background: none;
  border: none;
}
/* 针内节点的壳：display: contents 让它不参与布局，
   img 与角标仍像 .lg-photo 的直接子节点一样排（Leaflet 只接受 Element，不能传 Fragment） */
.lg-photo-body {
  display: contents;
}
.lg-photo img {
  display: block;
  object-fit: cover;
  border-radius: 16px;
  border: 4px solid #fff;
  box-shadow: 0 6px 18px rgba(60, 40, 20, 0.38);
  cursor: pointer;
  transition: transform 0.16s ease, box-shadow 0.16s ease;
}
.lg-photo:hover img {
  transform: scale(1.08);
  box-shadow: 0 10px 24px rgba(60, 40, 20, 0.45);
}
/* 合在一起时右下角的张数 */
.lg-badge {
  position: absolute;
  right: -6px;
  bottom: -6px;
  min-width: 22px;
  height: 22px;
  padding: 0 6px;
  display: grid;
  place-items: center;
  border-radius: 999px;
  background: var(--accent, var(--ink));
  color: var(--on-accent);
  font-size: 11px;
  font-style: normal;
  border: 2px solid #fff;
  box-shadow: 0 2px 8px rgba(60, 40, 20, 0.35);
  pointer-events: none;
}
.leaflet-container {
  font-family: inherit;
  background: var(--soft);
}
</style>
