<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { onBeforeRouteLeave, useRouter } from 'vue-router'
import { publish, startPublication, type Publication } from '../publication'
import { readPending, savePending, updatePending } from '../pending'
import { api, ApiError, currentTzOffset, toLocalIso, userKey } from '../api'
import { readExifGps } from '../exif'
import { loadPrefs, prefsSync } from '../settings'
import MapPicker from '../components/MapPicker.vue'
import { MOODS } from '../mood'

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
const mood = ref('')
const locSource = ref<LocSource | null>(null)
const placeLoading = ref(false)
const locating = ref(false)
const pickerOpen = ref(false)

const submitting = ref(false)
const publication = ref<Publication | null>(null)
const pendingKey = userKey('compose.pending')
const restoring = ref(true)
const persisted = ref(false)
onBeforeRouteLeave(() => !submitting.value)
const error = ref('')
const saved = ref('')
/** 有草稿被恢复时显示的小提示，存「几点存的那份」 */
const draftHint = ref('')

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

async function onPick(event: Event) {
  const input = event.target as HTMLInputElement
  const picked = Array.from(input.files ?? [])
  for (const file of picked) {
    files.value.push(file)
    previews.value.push(URL.createObjectURL(file))
  }
  input.value = ''
  if (picked.length) scanPhotos()
}

let revision = 0
let pendingGps = Promise.resolve()
let ignoreGps = false
let dragIndex = -1

function scanPhotos() {
  const current = ++revision
  if (ignoreGps || !prefsSync().compose_use_photo_exif || (hasCoord.value && locSource.value !== 'photo')) return
  if (locSource.value === 'photo') clearLocation()
  pendingGps = (async () => {
    for (const file of [...files.value]) {
      const gps = await usePhotoLocation(file).catch(() => null)
      if (current !== revision || disposed || publication.value) return
      if (gps) {
        setLocation(gps.lat, gps.lng, 'photo')
        break
      }
    }
  })()
}

function movePhoto(from: number, to: number) {
  if (from < 0 || from === to || submitting.value || publication.value) return
  files.value.splice(to, 0, ...files.value.splice(from, 1))
  previews.value.splice(to, 0, ...previews.value.splice(from, 1))
  scanPhotos()
}

function removeAt(index: number) {
  URL.revokeObjectURL(previews.value[index])
  files.value.splice(index, 1)
  previews.value.splice(index, 1)
  scanPhotos()
}

function setLocation(nextLat: number, nextLng: number, source: LocSource) {
  if (disposed || publication.value) return
  if (source !== 'photo') revision++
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
      return gps
    }
  }
  // HEIC 浏览器解不了 EXIF，交给后端读（这里只是预览，不会存两张图）
  if (isHeic) {
    try {
      const result = await api.photoLocation(file)
      if (result.lat !== null && result.lng !== null) {
        return { lat: result.lat, lng: result.lng }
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

/** 定位失败时别把浏览器的英文原文丢给用户看：按错误码说人话 + 给出替代路径 */
function locateErrorText(err: GeolocationPositionError) {
  if (err.code === err.PERMISSION_DENIED) {
    return '定位权限没给。手机「设置 → 应用 → 留光 → 权限」里允许使用位置，再点一次；也可以直接在下面「在地图上选点」。'
  }
  if (err.code === err.POSITION_UNAVAILABLE) {
    return '暂时拿不到位置，换到窗边或室外再试；也可以「在地图上选点」。'
  }
  if (err.code === err.TIMEOUT) {
    return '定位超时了，再点一次；也可以「在地图上选点」。'
  }
  return `定位失败：${err.message}`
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
        error.value = locateErrorText(err)
      }
    },
    { enableHighAccuracy: true, timeout: 10_000 }
  )
}

function onPicked(value: { lat: number; lng: number }) {
  setLocation(value.lat, value.lng, 'map')
}

async function forgetPending() {
  if (persisted.value && publication.value) {
    await updatePending(pendingKey, publication.value, true)
    persisted.value = false
  }
}

async function cancelRetry() {
  if (submitting.value || !publication.value) return
  if (!window.confirm('停止这次上传并清除本机待发副本？服务器已经收到的记录和照片会保留。')) return
  try {
    await forgetPending()
    clearDraft()
    resetForm()
    publication.value = null
    saved.value = ''
  } catch {
    error.value = '清除失败，请稍后重试。'
  }
}

async function submit(queue = false) {
  if (!canSubmit.value || submitting.value || restoring.value) return
  submitting.value = true
  error.value = ''
  try {
    await pendingGps
    if (disposed) return
    const payload: Record<string, unknown> = {
      content: content.value.trim(),
      tz_offset_minutes: currentTzOffset(),
      lat: lat.value,
      lng: lng.value,
      coord_system: 'wgs84',
      place_name: placeName.value || null,
      mood: mood.value || null
    }
    // 没选时间就不传 happened_at，后端按收到请求的时刻记账
    if (happenedAt.value) payload.happened_at = toLocalIso(happenedAt.value)
    if (!publication.value) {
      const state = startPublication(payload, files.value, !ignoreGps && prefsSync().compose_use_photo_exif)
      saved.value = ''
      if (queue || navigator.onLine === false) {
        if (!prefsSync().compose_draft) {
          error.value = '请先在设置开启本机草稿，再使用待发队列。'
          return
        }
        if (!payload.happened_at) payload.happened_at = toLocalIso(new Date(Date.now() - new Date().getTimezoneOffset() * 60000).toISOString().slice(0, 19))
        const owner = userKey('queue.') + Date.now() + '-' + state.key
        if (!await savePending(owner, { state, when: happenedAt.value, location: locSource.value }, !navigator.onLine)) {
          error.value = '本机保存失败，内容已留在编辑器'
          return
        }
        window.dispatchEvent(new Event('lumo-enqueue'))
        clearDraft()
        resetForm()
        saved.value = '已加入本机待发队列，可在页面顶部查看'
        return
      }
      if (prefsSync().compose_draft) {
        try {
          persisted.value = await savePending(pendingKey, {
            state, when: happenedAt.value, location: locSource.value
          })
          if (!persisted.value) {
            error.value = '此账号还有一条待发记录，请先在原页面继续上传或停止重试。'
            return
          }
        } catch {
          // 存储不足或禁用 IndexedDB 时仍能在本页发布。
          persisted.value = false
        }
      }
      if (disposed) return
      publication.value = state
    }
    const active = publication.value
    const checkpoint = async () => {
      if (disposed) throw new Error('页面已关闭')
      if (persisted.value && !await updatePending(pendingKey, active)) {
        throw new Error('其他页面已处理这条待发记录，请刷新。')
      }
    }
    if (persisted.value && navigator.onLine === false) throw new Error('网络已断开，联网后请点击重试。')
    await publish(active, api, clearDraft, checkpoint)
    await forgetPending()
    if (disposed) return
    // 发布后去哪，看设置：默认回时间轴，也可以留在这一页接着写
    resetForm()
    publication.value = null
    if (prefsSync().compose_after_save === 'stay') {
      saved.value = '已发布，接着写下一条'
    } else {
      submitting.value = false
      router.push({ name: 'timeline' })
    }
  } catch (err) {
    const reason = err instanceof Error ? err.message : '发布失败'
    const state = publication.value
    if (state?.entryId != null) {
      error.value = `记录已保存，照片已上传 ${state.uploaded}/${state.photos.length}。${reason}`
    } else {
      // 明确拒绝时允许修改表单。网络中断时保留原请求，避免重复发布。
      if (err instanceof ApiError && [400, 422].includes(err.status)) {
        await forgetPending().catch(() => {})
        publication.value = null
      }
      error.value = reason
    }
  } finally {
    submitting.value = false
  }
}

/** 清空表单，留在记录页继续写下一条 */
function resetForm() {
  revision++
  ignoreGps = false
  previews.value.forEach((url) => URL.revokeObjectURL(url))
  content.value = ''
  files.value = []
  previews.value = []
  happenedAt.value = ''
  mood.value = ''
  error.value = ''
  clearLocation()
}

/** 设置里开了「进记录页自动定位」时的静默定位：失败不弹错误，免得每次都被打扰 */
function autoLocate() {
  const initial = revision
  if (!navigator.geolocation || insecureContext.value) return
  locating.value = true
  navigator.geolocation.getCurrentPosition(
    (pos) => {
      locating.value = false
      if (initial !== revision || hasCoord.value || ignoreGps) return
      setLocation(pos.coords.latitude, pos.coords.longitude, 'device')
    },
    () => {
      locating.value = false
    },
    { enableHighAccuracy: true, timeout: 10_000 }
  )
}

/* ---------- 草稿：写了没发，回来还在 ---------- */

const DRAFT_KEY = userKey('compose.draft')
let draftTimer: number | undefined
let draftReady = false
let disposed = false

interface Draft {
  content: string
  happenedAt: string
  lat: number | null
  lng: number | null
  placeName: string
  mood?: string
  locSource: LocSource | null
  savedAt: number
}

function clearDraft() {
  window.clearTimeout(draftTimer)
  localStorage.removeItem(DRAFT_KEY)
  draftHint.value = ''
}

/** 停止输入 500ms 后落一份草稿。图片是 File 对象，存不进 localStorage，只存文字与地点。 */
function writeDraft() {
  if (persisted.value || publication.value?.entryId != null || !prefsSync().compose_draft) return
  const worthKeeping = Boolean(content.value.trim()) || hasCoord.value || Boolean(happenedAt.value)
  if (!worthKeeping) {
    localStorage.removeItem(DRAFT_KEY)
    return
  }
  const draft: Draft = {
    mood: mood.value,
    content: content.value,
    happenedAt: happenedAt.value,
    lat: lat.value,
    lng: lng.value,
    placeName: placeName.value,
    locSource: locSource.value,
    savedAt: Date.now()
  }
  try {
    localStorage.setItem(DRAFT_KEY, JSON.stringify(draft))
  } catch {
    // 隐私模式 / 配额满：草稿存不下不该影响正常写记录
  }
}

function scheduleDraft() {
  if (!draftReady || !prefsSync().compose_draft) return
  window.clearTimeout(draftTimer)
  draftTimer = window.setTimeout(writeDraft, 500)
}

/** 回到记录页时把上次没发出去的草稿接回来 */
function restoreDraft() {
  draftHint.value = ''
  if (!prefsSync().compose_draft) {
    localStorage.removeItem(DRAFT_KEY)
    return
  }
  const raw = localStorage.getItem(DRAFT_KEY)
  if (!raw) return
  try {
    const draft = JSON.parse(raw) as Partial<Draft>
    if (!draft.content?.trim() && draft.lat == null && !draft.happenedAt) {
      localStorage.removeItem(DRAFT_KEY)
      return
    }
    content.value = draft.content ?? ''
    mood.value = draft.mood ?? ''
    happenedAt.value = draft.happenedAt ?? ''
    lat.value = draft.lat ?? null
    lng.value = draft.lng ?? null
    placeName.value = draft.placeName ?? ''
    locSource.value = draft.locSource ?? null
    const pad = (n: number) => String(n).padStart(2, '0')
    draftHint.value = draft.savedAt
      ? `已恢复 ${pad(new Date(draft.savedAt).getMonth() + 1)}-${pad(new Date(draft.savedAt).getDate())} ${pad(
          new Date(draft.savedAt).getHours()
        )}:${pad(new Date(draft.savedAt).getMinutes())} 的草稿`
      : '已恢复上次的草稿'
  } catch {
    localStorage.removeItem(DRAFT_KEY)
  }
}

function discardDraft() {
  clearDraft()
  mood.value = ''
  content.value = ''
  happenedAt.value = ''
  clearLocation()
}

watch([content, happenedAt, lat, lng, placeName, mood], scheduleDraft)

onMounted(async () => {
  await loadPrefs()
  if (disposed) return
  const pending = await readPending(pendingKey).catch(() => null)
  if (disposed) return
  if (pending) {
    const { state, when, location } = pending
    publication.value = state
    persisted.value = true
    content.value = String(state.payload.content ?? '')
    happenedAt.value = when
    lat.value = typeof state.payload.lat === 'number' ? state.payload.lat : null
    lng.value = typeof state.payload.lng === 'number' ? state.payload.lng : null
    placeName.value = String(state.payload.place_name ?? '')
    mood.value = String(state.payload.mood ?? '')
    locSource.value = location
    files.value = state.photos.map(p => p.file)
    previews.value = files.value.map(f => URL.createObjectURL(f))
  } else {
    restoreDraft()
  }
  draftReady = true
  restoring.value = false
  if (!pending && prefsSync().compose_auto_location && !hasCoord.value) autoLocate()
})

onBeforeUnmount(() => {
  // 离开这一页时立刻落一次，不等防抖
  disposed = true
  window.clearTimeout(draftTimer)
  if (draftReady && prefsSync().compose_draft) writeDraft()
  previews.value.forEach((url) => URL.revokeObjectURL(url))
})
</script>

<template>
  <div class="compose">
    <header class="bar">
      <div class="bar-inner">
        <div class="head">
          <h1>记录</h1>
          <p>今天有什么想留下的？</p>
        </div>
        <div class="head-actions">
          <button class="ghost" :disabled="submitting" @click="router.push({ name: 'timeline' })">
            {{ publication?.entryId ? '稍后补图' : '取消' }}
          </button>
          <button class="primary" :disabled="!canSubmit || submitting || restoring" @click="submit()">
            {{ submitting ? '发布中…' : publication?.entryId ? '继续上传' : publication ? '重试' : '发布' }}
          </button>
        </div>
      </div>
    </header>

    <main v-if="restoring" class="body">正在检查本机草稿…</main>
    <main v-else class="body">
      <div v-if="publication" class="draft-hint" role="status">
        <span>
          {{ persisted ? '待发内容已保存在本机，回来后可继续。' : '本次仅能在当前页重试。' }}
          <template v-if="publication.photos.length">照片 {{ publication.uploaded }}/{{ publication.photos.length }}</template>
        </span>
        <button v-if="!submitting" class="mini plain" @click="cancelRetry">停止重试</button>
      </div>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <p v-else-if="saved" class="saved">{{ saved }}</p>
      <button v-if="!publication && canSubmit && prefsSync().compose_draft" :disabled="submitting" class="ghost" @click="submit(true)">加入本机待发 · 恢复联网自动发送</button>
      <p v-if="publication?.photos.length" role="status">
        已上传 {{ publication.uploaded }} / {{ publication.photos.length }} 张
        <progress :value="publication.uploaded" :max="publication.photos.length" />
      </p>
      <div class="gallery" :inert="!!publication || submitting">
        <div v-for="(url, index) in previews" :key="url" class="thumb" draggable="true"
          @dragstart="dragIndex = index" @dragend="dragIndex = -1" @dragover.prevent @drop.prevent="movePhoto(dragIndex, index)">
          <button v-if="index" class="bring" aria-label="向前移动照片" @click="movePhoto(index, index - 1)">←</button>
          <img :src="url" alt="" />
          <button class="remove" @click="removeAt(index)">×</button>
        </div>
        <label class="add">
          ＋
          <input type="file" accept="image/*" multiple hidden @change="onPick" />
        </label>
        <!-- 手机端拍照：capture 让 WebView 直接开系统相机，拍完落进同一个 onPick（EXIF 时间地点照旧自动带出）。
             桌面浏览器会忽略 capture，退化成普通的选图，所以细指针设备上把这个砖藏起来。 -->
        <label class="add shoot" title="拍一张照片">
          <svg viewBox="0 0 24 24" width="26" height="26" aria-hidden="true">
            <path
              d="M9 4.5 7.8 6H5.5A2.5 2.5 0 0 0 3 8.5v9A2.5 2.5 0 0 0 5.5 20h13a2.5 2.5 0 0 0 2.5-2.5v-9A2.5 2.5 0 0 0 18.5 6h-2.3L15 4.5Z"
              fill="none"
              stroke="currentColor"
              stroke-width="1.6"
              stroke-linejoin="round"
            />
            <circle cx="12" cy="13" r="3.4" fill="none" stroke="currentColor" stroke-width="1.6" />
          </svg>
          <em>拍照</em>
          <input type="file" accept="image/*" capture="environment" hidden @change="onPick" />
        </label>
      </div>

      <p v-if="draftHint && !publication" class="draft-hint">
        {{ draftHint }}
        <button class="mini plain" @click="discardDraft">丢弃草稿</button>
      </p>
      <textarea
        v-model="content"
        :readonly="!!publication || submitting"
        class="body-input"
        rows="9"
        placeholder="今天发生了什么？只发图也可以。"
      />

      <div class="rows" :inert="!!publication || submitting">
        <div class="row">
          <span>时间</span>
          <div class="time-field">
            <div class="time-input" :class="{ blank: !happenedAt }">
              <input v-model="happenedAt" type="datetime-local" />
              <span v-if="!happenedAt" class="time-ghost">不选就按发布那一刻</span>
            </div>
            <button class="mini" title="日期和时间都换成此刻" @click="setNow">现在</button>
            <button v-if="happenedAt" class="mini plain" @click="clearTime">清除</button>
          </div>
        </div>

        <div class="row">
          <span>心情</span>
          <div class="moods">
            <button
              v-for="item in MOODS"
              :key="item.key"
              type="button"
              class="mood-chip"
              :class="{ on: mood === item.key }"
              :title="item.label"
              @click="mood = mood === item.key ? '' : item.key"
            >
              <i aria-hidden="true">{{ item.emoji }}</i>
              {{ item.label }}
            </button>
          </div>
        </div>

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
          <button v-if="hasCoord" class="mini plain" @click="ignoreGps = true; revision++; clearLocation()">清除地点</button>
        </div>
        <p class="loc-hint">
          有照片时会自动用照片的拍摄地点；也可以不定位，只在时间轴上留一条纯文字记录。
        </p>
      </div>
    </main>

    <MapPicker v-model="pickerOpen" :lat="lat" :lng="lng" @picked="onPicked" />
  </div>
</template>

<style scoped>
.compose {
  /* 百分比跟着外层滚动容器（App.main）的高度走，写成 100dvh 会多出一截可滚的空白 */
  min-height: 100%;
  background: var(--paper);
}
.bar {
  position: sticky;
  top: 0;
  z-index: 10;
  /* 顶栏要跟着主题走：先用纸色兜底，再用 color-mix 做半透明（老浏览器忽略第二行也不出错） */
  background: var(--paper);
  background: color-mix(in srgb, var(--paper) 92%, transparent);
  backdrop-filter: blur(10px);
  border-bottom: 1px solid var(--soft);
}
.bar-inner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  max-width: 760px;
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
  color: var(--faint);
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
  border: 1px solid var(--line);
  background: transparent;
  color: var(--muted);
  padding: 8px 14px;
}
.primary {
  border: none;
  background: var(--accent, var(--ink));
  color: var(--on-accent);
  padding: 8px 16px;
}
.primary:disabled {
  opacity: 0.45;
  cursor: default;
}
.body {
  max-width: 760px;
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
  background: var(--soft);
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
  color: var(--faint);
  font-size: 24px;
  cursor: pointer;
}
/* 拍照砖：竖排「相机图标 + 拍照」，只在触屏/手机（粗指针）上出现 */
.add.shoot {
  gap: 2px;
  font-size: 12px;
  color: var(--muted);
  background: var(--surface, var(--soft));
  border: 1px dashed var(--line);
}
.add.shoot em {
  font-style: normal;
  font-size: 11px;
  line-height: 1;
}
@media (hover: hover) and (pointer: fine) {
  .add.shoot {
    display: none;
  }
}
textarea {
  width: 100%;
  padding: 14px;
  border: 1px solid var(--line);
  border-radius: 14px;
  background: var(--surface);
  font: inherit;
  font-size: 15px;
  line-height: 1.7;
  color: var(--ink);
  resize: vertical;
  outline: none;
}
textarea:focus {
  border-color: var(--accent, var(--ink));
  box-shadow: 0 0 0 3px rgba(224, 168, 120, 0.16);
}
.rows {
  display: grid;
  gap: 10px;
  padding: 14px;
  border-radius: 14px;
  background: var(--surface);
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
.moods {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  flex: 1;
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
.row input {
  flex: 1;
  padding: 8px 10px;
  border: 1px solid var(--line);
  border-radius: 8px;
  font: inherit;
  font-size: 14px;
  color: var(--ink);
  background: var(--surface);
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
  /* 原生日期时间的「最小内容宽度」是整串日期+时间，压不下去就会把整行顶出去；
     交给下面的窄屏规则让它独占一行 */
  min-width: 0;
}
/* 没选时间时，浏览器原生会显示「年/月/日 --:--」，太丑：把字隐掉，盖一层「现在」 */
.time-input {
  position: relative;
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
}
.time-input input {
  width: 100%;
  min-width: 0;
}
.time-input.blank input {
  color: transparent;
}
.time-input.blank input::-webkit-datetime-edit {
  color: transparent;
}
.time-input .time-ghost {
  position: absolute;
  left: 12px;
  font-size: 14px;
  color: var(--faint);
  pointer-events: none;
  /* 只当文字用，不要 .ghost 那套按钮的边框与胶囊底 */
  border: 0;
  background: none;
  padding: 0;
}
.time-hint {
  margin: -4px 0 0 48px;
  font-size: 12px;
  color: var(--faint);
}
/* 正文框放宽放宽：写长文字时别被一行行挤着 */
.body-input {
  min-height: 230px;
  line-height: 1.85;
}
.draft-hint {
  margin: 0 0 8px;
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 12px;
  color: var(--faint);
  background: var(--soft);
  border-radius: 10px;
  padding: 8px 12px;}
.place {
  flex: 1;
  display: flex;
  align-items: baseline;
  gap: 8px;
  min-width: 0;
  color: var(--ink);
  font-size: 14px;
}
.place b {
  font-weight: 500;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.place b.muted {
  color: var(--faint);
  font-weight: 400;
}
.place em {
  flex: 0 0 auto;
  font-style: normal;
  font-size: 11px;
  color: var(--faint);
  border: 1px solid var(--soft);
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
  border: 1px solid var(--line);
  background: var(--surface);
  color: var(--muted);
}
.mini:disabled {
  opacity: 0.6;
  cursor: default;
}
.mini.plain {
  border-color: transparent;
  background: transparent;
  color: var(--faint);
}
.loc-hint {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--faint);
}
/* 手机窄屏：标签独占一行，时间输入框独占一行。
   原生 datetime-local 要把「年月日 + 时分」整串显示出来，横排时会被
   「现在 / 清除」两个按钮挤掉分钟，所以这一档改成上下列。 */
@media (max-width: 560px) {
  .row {
    flex-wrap: wrap;
    align-items: flex-start;
    gap: 8px;
  }
  .row > span {
    width: 100%;
  }
  .time-field {
    flex-wrap: wrap;
    width: 100%;
  }
  .time-input {
    flex: 1 1 100%;
  }
  .time-field .mini {
    flex: 0 0 auto;
  }
  .place {
    flex: 1 1 100%;
  }
}

.error {
  color: #c0392b;
  font-size: 13px;
  line-height: 1.6;
}
.saved {
  color: #3f7d4f;
  font-size: 13px;
  line-height: 1.6;
}
.bring { position: absolute; left: 3px; bottom: 3px; z-index: 1; background: #fff; color: #333; border-radius: 50%; width: 28px; height: 28px; }
</style>
