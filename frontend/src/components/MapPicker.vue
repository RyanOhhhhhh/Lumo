<script setup lang="ts">
import { nextTick, ref, watch } from 'vue'
import L from 'leaflet'
import 'leaflet/dist/leaflet.css'
import { TILE_OPTIONS, TILE_URL, fromDisplay, toDisplay } from '../mapTiles'

/**
 * 地图选点弹窗。
 *
 * 为什么要有：手机浏览器在 http 下拿不到 GPS（非安全上下文），
 * 而且有时候「我记得是在这个村口拍的」比 GPS 更准，手动点一下更快。
 */
const props = defineProps<{
  modelValue: boolean
  lat: number | null
  lng: number | null
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  picked: [value: { lat: number; lng: number }]
}>()

const container = ref<HTMLDivElement | null>(null)
const hint = ref('在地图上点一下，选中你要的位置')
let map: L.Map | null = null
let marker: L.Marker | null = null
let chosen: { lat: number; lng: number } | null = null

function close() {
  emit('update:modelValue', false)
}

function confirm() {
  if (!chosen) {
    hint.value = '先在地图上点一下'
    return
  }
  emit('picked', chosen)
  close()
}

function placeMarker(displayLat: number, displayLng: number) {
  if (!map) return
  if (!marker) {
    marker = L.marker([displayLat, displayLng], { draggable: true }).addTo(map)
    marker.on('dragend', () => {
      const pos = marker!.getLatLng()
      chosen = fromDisplay(pos.lat, pos.lng)
      hint.value = '位置已选，点「用这个位置」确认'
    })
  } else {
    marker.setLatLng([displayLat, displayLng])
  }
}

function mount() {
  if (!container.value || map) return
  const start = props.lat !== null && props.lng !== null ? toDisplay(props.lat, props.lng) : null
  map = L.map(container.value, {
    center: start ?? [34.5, 108.0],
    zoom: start ? 14 : 4,
    zoomSnap: 0.25,
    zoomDelta: 0.5,
    wheelPxPerZoomLevel: 120,
    zoomControl: true
  })
  L.tileLayer(TILE_URL, TILE_OPTIONS).addTo(map)
  map.on('click', (event: L.LeafletMouseEvent) => {
    placeMarker(event.latlng.lat, event.latlng.lng)
    chosen = fromDisplay(event.latlng.lat, event.latlng.lng)
    hint.value = '位置已选，点「用这个位置」确认'
  })
  if (start) {
    placeMarker(start[0], start[1])
    chosen = fromDisplay(start[0], start[1])
  }
  // 弹窗是 v-if 挂载的，容器尺寸要等一帧才对
  nextTick(() => map?.invalidateSize())
}

watch(
  () => props.modelValue,
  async (open) => {
    if (open) {
      await nextTick()
      mount()
      map?.invalidateSize()
    } else {
      map?.remove()
      map = null
      marker = null
      chosen = null
      hint.value = '在地图上点一下，选中你要的位置'
    }
  }
)
</script>

<template>
  <div v-if="modelValue" class="picker-backdrop" @click.self="close">
    <div class="picker">
      <header class="picker-head">
        <b>在地图上选位置</b>
        <button class="x" @click="close">×</button>
      </header>
      <div ref="container" class="picker-map"></div>
      <footer class="picker-foot">
        <span class="hint">{{ hint }}</span>
        <div class="actions">
          <button class="ghost" @click="close">取消</button>
          <button class="primary" @click="confirm">用这个位置</button>
        </div>
      </footer>
    </div>
  </div>
</template>

<style scoped>
.picker-backdrop {
  position: fixed;
  inset: 0;
  z-index: 60;
  background: rgba(30, 20, 12, 0.45);
  display: grid;
  place-items: center;
  padding: 16px;
}
.picker {
  display: flex;
  flex-direction: column;
  width: min(720px, 100%);
  height: min(72dvh, 640px);
  border-radius: 18px;
  overflow: hidden;
  background: var(--surface);
  box-shadow: 0 24px 60px rgba(40, 25, 12, 0.35);
}
.picker-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 14px;
  border-bottom: 1px solid var(--soft);
  font-size: 15px;
  color: var(--ink);
}
.x {
  border: none;
  background: transparent;
  font-size: 20px;
  line-height: 1;
  color: var(--faint);
  cursor: pointer;
}
.picker-map {
  flex: 1;
  min-height: 240px;
}
.picker-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 14px 12px;
  border-top: 1px solid var(--soft);
}
.hint {
  font-size: 13px;
  color: var(--faint);
}
.actions {
  display: flex;
  gap: 8px;
  flex: 0 0 auto;
}
.ghost,
.primary {
  border-radius: 999px;
  font-size: 14px;
  cursor: pointer;
  padding: 8px 14px;
}
.ghost {
  border: 1px solid var(--line);
  background: var(--surface);
  color: var(--muted);
}
.primary {
  border: none;
  background: var(--accent, var(--ink));
  color: var(--on-accent);
}
</style>
