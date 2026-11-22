<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api, currentTzOffset, toLocalIso } from '../api'
import { readExifGps } from '../exif'
import MapPicker from '../components/MapPicker.vue'

const router = useRouter()

type LocSource = 'photo' | 'device' | 'map'

const content = ref('')
const files = ref<File[]>([])
const previews = ref<string[]>([])
// 默认空着：不填就是「发布这一刻」的时间，由后端按收到请求的时刻记录
const happenedAt = ref('')

// 地点不再手填：坐标来自「照片 EXIF / 手机定位 / 地图点选」，地名由后端反查
const lat = ref<number | null>(null)
const lng = ref<number | null>(null)
const placeName = ref('')
const locSource = ref<LocSource | null>(null)
const placeLoading = ref(false)
const locating = ref(false)
const pickerOpen = ref(false)

const submitting = ref(false)
const error = ref('')

const hasCoord = computed(() => lat.value !== null && lng.value !== null)
const canSubmit = computed(() => Boolean(content.value.trim() || files.value.length))

const sourceLabel = computed(() => {
  if (locSource.value === 'photo') return '照片位置'
  if (locSource.value === 'device') return '当前定位'
  if (locSource.value === 'map') return '地图选点'
  return ''
})

const placeText = computed(() => {
  if (placeName.value) return placeName.value
  if (!hasCoord.value) return '未定位'
  if (placeLoading.value) return '正在解析地点…'
  return '地点未解析'
})

/** 手机浏览器在 http 下拿不到定位：给出能照做的提示，而不是只说「失败」 */
const insecureContext = computed(
  () => window.isSecureContext === false && !/^(localhost|127\.0\.0\.1)$/.test(location.hostname)
)

function nowLocalInput(): string {
  const d = new Date()
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`
}

/** 「现在」：日期 + 时间一起换成此刻 */
function setNow() {
  happenedAt.value = nowLocalInput()
}

function clearTime() {
  happenedAt.value = ''
}

const timeHint = computed(() =>
  happenedAt.value ? '' : '不选就是发布的那一刻（按当前时间记录）'
)

async function onPick(event: Event) {
  const input = event.target as HTMLInputElement
  const picked = Array.from(input.files ?? [])
  for (const file of picked) {
    files.value.push(file)
    previews.value.push(URL.createObjectURL(file))
  }
  input.value = ''
  // 第一张照片自带拍摄地点时直接用它（需求里的第一优先级）
  if (!hasCoord.value && picked.length) {
    await usePhotoLocation(picked[0])
  }
}

function removeAt(index: number) {
  URL.revokeObjectURL(previews.value[index])
  files.value.splice(index, 1)
  previews.value.splice(index, 1)
}

function setLocation(nextLat: number, nextLng: number, source: LocSource) {
  lat.value = Number(nextLat.toFixed(7))
  lng.value = Number(nextLng.toFixed(7))
  locSource.value = source
  void resolvePlace()
}

async function resolvePlace() {
  if (!hasCoord.value) return
  placeLoading.value = true
  const target = { lat: lat.value as number, lng: lng.value as number }
  try {
    const result = await api.reverseGeo(target.lat, target.lng)
    // 解析期间用户可能又选了新位置，别把旧结果盖上去
    if (lat.value === target.lat && lng.value === target.lng) {
      placeName.value = result.place_name ?? ''
    }
  } catch {
    placeName.value = ''
  } finally {
    placeLoading.value = false
  }
}

async function usePhotoLocation(file: File) {
  const name = file.name.toLowerCase()
  const isHeic = /\.(heic|heif)$/.test(name) || file.type.includes('heic') || file.type.includes('heif')
  if (!isHeic) {
    const gps = await readExifGps(file)
    if (gps) {
      setLocation(gps.lat, gps.lng, 'photo')
      return
    }
  }
  // HEIC 浏览器解不了 EXIF，交给后端读（这里只是预览，不会存两张图）
  if (isHeic) {
    try {
      const result = await api.photoLocation(file)
      if (result.lat !== null && result.lng !== null) {
        setLocation(result.lat, result.lng, 'photo')
      }
    } catch {
      /* 读不出来就当这张照片没带位置，不打断发布 */
    }
  }
}

function clearLocation() {
  lat.value = null
  lng.value = null
  placeName.value = ''
  locSource.value = null
}

function locateDevice() {
  if (!navigator.geolocation) {
    error.value = '这个浏览器不支持定位，可以在地图上选点'
    return
  }
  error.value = ''
  locating.value = true
  navigator.geolocation.getCurrentPosition(
    (pos) => {
      locating.value = false
      // 浏览器定位就是 WGS84，后端也只存 WGS84，不用转换
      setLocation(pos.coords.latitude, pos.coords.longitude, 'device')
    },
    (err) => {
      locating.value = false
      if (insecureContext.value) {
        error.value = '通过局域网 http 打开时浏览器禁止定位（安全限制）。用「在地图上选点」即可，或改用带 HTTPS 的访问方式。'
      } else {
        error.value = `定位失败：${err.message}`
      }
    },
    { enableHighAccuracy: true, timeout: 10_000 }
  )
}

function onPicked(value: { lat: number; lng: number }) {
  setLocation(value.lat, value.lng, 'map')
}

async function submit() {
  if (!canSubmit.value || submitting.value) return
  submitting.value = true
  error.value = ''
  try {
    const payload: Record<string, unknown> = {
      content: content.value.trim(),
      tz_offset_minutes: currentTzOffset(),
      lat: lat.value,
      lng: lng.value,
      coord_system: 'wgs84',
      place_name: placeName.value || null
    }
    // 没选时间就不传 happened_at，后端按收到请求的时刻记账
    if (happenedAt.value) payload.happened_at = toLocalIso(happenedAt.value)
    const entry = await api.createEntry(payload)
    for (const file of files.value) {
      await api.uploadMedia(entry.id, file)
    }
    router.push({ name: 'timeline' })
  } catch (err) {
    error.value = err instanceof Error ? err.message : '发布失败'
  } finally {
    submitting.value = false
  }
}

onBeforeUnmount(() => previews.value.forEach((url) => URL.revokeObjectURL(url)))
</script>

<template>
  <div class="compose">
    <header class="bar">
      <div class="bar-inner">
        <div class="head">
          <h1>记录</h1>
          <p>图片、文字，想记什么记什么</p>
        </div>
        <div class="head-actions">
          <button class="ghost" @click="router.push({ name: 'timeline' })">取消</button>
          <button class="primary" :disabled="!canSubmit || submitting" @click="submit">
            {{ submitting ? '发布中…' : '发布' }}
          </button>
        </div>
      </div>
    </header>

    <main class="body">
      <div class="gallery">
        <div v-for="(url, index) in previews" :key="url" class="thumb">
          <img :src="url" alt="" />
          <button class="remove" @click="removeAt(index)">×</button>
        </div>
        <label class="add">
          ＋
          <input type="file" accept="image/*" multiple hidden @change="onPick" />
        </label>
      </div>

      <textarea v-model="content" rows="5" placeholder="今天发生了什么？只发图也可以。" />

      <div class="rows">
        <div class="row">
          <span>时间</span>
          <div class="time-field">
            <input v-model="happenedAt" type="datetime-local" />
            <button class="mini" title="日期和时间都换成此刻" @click="setNow">现在</button>
            <button v-if="happenedAt" class="mini plain" @click="clearTime">清除</button>
          </div>
        </div>
        <p v-if="timeHint" class="time-hint">{{ timeHint }}</p>

        <div class="row">
          <span>地点</span>
          <div class="place">
            <b :class="{ muted: !hasCoord }">{{ placeText }}</b>
            <em v-if="sourceLabel">{{ sourceLabel }}</em>
          </div>
        </div>
        <div class="loc-actions">
          <button class="mini" :disabled="locating" @click="locateDevice">
            {{ locating ? '定位中…' : '用当前位置' }}
          </button>
          <button class="mini" @click="pickerOpen = true">在地图上选点</button>
          <button v-if="hasCoord" class="mini plain" @click="clearLocation">清除地点</button>
        </div>
        <p class="loc-hint">
          有照片时会自动用照片的拍摄地点；也可以不定位，只在时间轴上留一条纯文字记录。
        </p>
      </div>

      <p v-if="error" class="error">{{ error }}</p>
    </main>

    <MapPicker v-model="pickerOpen" :lat="lat" :lng="lng" @picked="onPicked" />
  </div>
</template>

<style scoped>
.compose {
  min-height: 100dvh;
  background: #fdfbf8;
}
.bar {
  position: sticky;
  top: 0;
  z-index: 10;
  background: rgba(253, 251, 248, 0.92);
  backdrop-filter: blur(10px);
  border-bottom: 1px solid #f0e8de;
}
.bar-inner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  max-width: 640px;
  margin: 0 auto;
  padding: 16px 16px 12px;
}
.head h1 {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
}
.head p {
  margin: 4px 0 0;
  font-size: 13px;
  color: #a89a8c;
}
.head-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}
.ghost,
.primary,
.mini {
  border-radius: 999px;
  font-size: 14px;
  cursor: pointer;
}
.ghost {
  border: 1px solid #e6ded4;
  background: transparent;
  color: #7a6a5c;
  padding: 8px 14px;
}
.primary {
  border: none;
  background: #3d2c1e;
  color: #fff7ee;
  padding: 8px 16px;
}
.primary:disabled {
  opacity: 0.45;
  cursor: default;
}
.body {
  max-width: 640px;
  margin: 0 auto;
  padding: 16px;
  display: grid;
  gap: 14px;
}
.gallery {
  display: flex;
  gap: 8px;
  overflow-x: auto;
}
.thumb,
.add {
  position: relative;
  flex: 0 0 auto;
  width: 96px;
  height: 96px;
  border-radius: 12px;
  overflow: hidden;
  background: #f3ece4;
}
.thumb img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.remove {
  position: absolute;
  top: 4px;
  right: 4px;
  width: 20px;
  height: 20px;
  border: none;
  border-radius: 50%;
  background: rgba(0, 0, 0, 0.55);
  color: #fff;
  font-size: 13px;
  line-height: 1;
  cursor: pointer;
}
.add {
  display: grid;
  place-items: center;
  color: #b0a294;
  font-size: 24px;
  cursor: pointer;
}
textarea {
  width: 100%;
  padding: 14px;
  border: 1px solid #eee4d9;
  border-radius: 14px;
  background: #fff;
  font: inherit;
  font-size: 15px;
  line-height: 1.7;
  color: #3d2c1e;
  resize: vertical;
  outline: none;
}
textarea:focus {
  border-color: #e0a878;
  box-shadow: 0 0 0 3px rgba(224, 168, 120, 0.16);
}
.rows {
  display: grid;
  gap: 10px;
  padding: 14px;
  border-radius: 14px;
  background: #fff;
  border: 1px solid #f1e9df;
}
.row {
  display: flex;
  align-items: center;
  gap: 12px;
  font-size: 14px;
  color: #8a7a6b;
}
.row > span {
  width: 36px;
  flex: 0 0 auto;
}
.row input {
  flex: 1;
  padding: 8px 10px;
  border: 1px solid #eee4d9;
  border-radius: 8px;
  font: inherit;
  font-size: 14px;
  color: #3d2c1e;
  background: #fffdfb;
}
.time-field {
  flex: 1;
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.time-field input {
  flex: 1;
  min-width: 140px;
}
.time-hint {
  margin: -4px 0 0 48px;
  font-size: 12px;
  color: #b0a294;
}
.place {
  flex: 1;
  display: flex;
  align-items: baseline;
  gap: 8px;
  min-width: 0;
  color: #3d2c1e;
  font-size: 14px;
}
.place b {
  font-weight: 500;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.place b.muted {
  color: #b0a294;
  font-weight: 400;
}
.place em {
  flex: 0 0 auto;
  font-style: normal;
  font-size: 11px;
  color: #b0a294;
  border: 1px solid #efe6db;
  border-radius: 999px;
  padding: 1px 7px;
}
.loc-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.mini {
  padding: 7px 13px;
  border: 1px solid #e6ded4;
  background: #fffdfb;
  color: #7a6a5c;
}
.mini:disabled {
  opacity: 0.6;
  cursor: default;
}
.mini.plain {
  border-color: transparent;
  background: transparent;
  color: #b0a294;
}
.loc-hint {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: #b0a294;
}
.error {
  color: #c0392b;
  font-size: 13px;
  line-height: 1.6;
}
</style>
