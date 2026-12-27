<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'

import { localParts, type GalleryItem } from '../api'
import { ensureGallery, gallery, galleryItems, loadMoreGallery } from '../galleryStore'
import { dateTimeText } from '../settings'

const router = useRouter()

const activeId = ref<number | null>(null)
const failed = ref<Set<number>>(new Set())

/** 首屏一次最多铺 60 张；但最近 3 个月无论多少张都要完整显示 */
const PAGE_PHOTOS = 60
const MIN_MONTHS = 3
/** 点过「显示更早」之后就不再收窄 */
const showAll = ref(Boolean(history.state?.allPhotos))
const zoomed = ref(false)

const items = computed(() => {
  gallery.version // 依赖版本号，数据变化时重算
  return galleryItems()
})

interface MonthGroup {
  key: string
  label: string
  items: GalleryItem[]
}

/** 同一条记录的照片下面画同一根线；相邻两条记录的线颜色不同 */
const RUN_COLORS = [
  '#c98a5e',
  '#8f9f6b',
  '#7d94b5',
  '#b57f95',
  '#a98a6b',
  '#6f9e94',
  '#a58fb0',
  '#c2a35e'
]

function runColor(entryId: number): string {
  return RUN_COLORS[Math.abs(entryId) % RUN_COLORS.length]
}

interface PhotoRun {
  key: string
  entryId: number
  color: string
  items: GalleryItem[]
}

/** 把一个月里的照片按「同一条记录」切成连续段，段与段之间颜色不同 */
function runsOf(group: MonthGroup): PhotoRun[] {
  const out: PhotoRun[] = []
  for (const item of group.items) {
    const last = out[out.length - 1]
    if (last && last.entryId === item.entry_id) {
      last.items.push(item)
      continue
    }
    out.push({
      key: `${group.key}-${item.entry_id}-${out.length}`,
      entryId: item.entry_id,
      color: runColor(item.entry_id),
      items: [item]
    })
  }
  return out
}

const groups = computed<MonthGroup[]>(() => {
  const months = new Map<string, MonthGroup>()
  for (const item of items.value) {
    const at = localParts(item.entry_happened_at, item.entry_tz_offset)
    const key = `${at.year}-${at.month}`
    const last = months.get(key)
    if (last && last.key === key) {
      last.items.push(item)
    } else {
      months.set(key, { key, label: `${at.year} 年 ${at.month} 月`, items: [item] })
    }
  }
  return [...months.values()].sort((a, b) => b.key.localeCompare(a.key, 'en', { numeric: true }))
})

/**
 * 首屏不只铺满屏：按「月份」切窗口。
 * 规则：最近 3 个月一定整月显示；之后按月累积，直到再加一个月就超过 60 张为止。
 * 这样「最近 6 个月一共 58 张」会老老实实显示 6 个月，而不是机械地截到 60 张。
 */
const groupsShown = computed<MonthGroup[]>(() => {
  if (showAll.value) return groups.value
  const out: MonthGroup[] = []
  let count = 0
  for (let i = 0; i < groups.value.length; i += 1) {
    const group = groups.value[i]
    const mustShow = i < MIN_MONTHS || count === 0
    if (!mustShow && count + group.items.length > PAGE_PHOTOS) break
    out.push(group)
    count += group.items.length
  }
  return out
})

/** 展开后看大图也只在已显示的照片里翻 */
const rendered = computed(() => groupsShown.value.map(group => ({ ...group, runs: runsOf(group) })))
const shownItems = computed(() => groupsShown.value.flatMap((group) => group.items))

const hiddenPhotos = computed(() => Math.max(items.value.length - shownItems.value.length, 0))

const activeIndex = computed(() =>
  activeId.value === null ? -1 : shownItems.value.findIndex((item) => item.id === activeId.value)
)

const active = computed(() => (activeIndex.value >= 0 ? shownItems.value[activeIndex.value] : null))

const viewerCount = computed(() =>
  active.value ? `${activeIndex.value + 1} / ${shownItems.value.length}` : ''
)

/** 打开大图：顺手把前后两张的 display 版预取进浏览器缓存，左右翻不转圈 */
function warm(index: number) {
  for (const offset of [1, -1]) {
    const neighbour = shownItems.value[index + offset]
    if (!neighbour) continue
    const img = new Image()
    img.src = neighbour.display_url
  }
}

function open(item: GalleryItem) {
  activeId.value = item.id
  document.body.style.overflow = 'hidden'
  warm(shownItems.value.findIndex((candidate) => candidate.id === item.id))
}

function close() {
  zoomed.value = false
  activeId.value = null
  document.body.style.overflow = ''
}

function step(delta: number) {
  const next = activeIndex.value + delta
  if (next < 0 || next >= shownItems.value.length) return
  zoomed.value = false
  activeId.value = shownItems.value[next].id
  warm(next)
}

function goEntry() {
  const item = active.value
  if (!item) return
  history.replaceState({ ...history.state, photoId: item.id, allPhotos: showAll.value }, '')
  close()
  router.push(`/entry/${item.entry_id}`)
}

/** 还没显示出来的张数（本地已取到的 + 服务器上还没取的） */
const remaining = computed(() =>
  Math.max(gallery.total - shownItems.value.length, 0)
)

/** 用户主动要「更早的」：先摊开本地已取到的，本地不够就再问服务器 */
async function showEarlier() {
  const hidden = hiddenPhotos.value
  showAll.value = true
  if (hidden > 0) return
  if (gallery.nextCursor) await loadMoreGallery()
}

function markFailed(id: number, event: Event) {
  const img = event.target as HTMLImageElement
  if (!img.dataset.retried) {
    img.dataset.retried = '1'
    window.setTimeout(() => { if (img.isConnected) img.src = img.src }, 600)
    return
  }
  failed.value = new Set(failed.value).add(id)
}

function onKey(event: KeyboardEvent) {
  if (activeId.value === null) return
  if (event.key === 'Escape') close()
  else if (event.key === 'ArrowLeft') step(1)
  else if (event.key === 'ArrowRight') step(-1)
}

/* ---------- 手指左右滑：手机上没键盘，光有两侧的 ‹ › 按钮不好点 ---------- */
let swipeStart: { x: number; y: number } | null = null

function onTouchStart(event: TouchEvent) {
  if (zoomed.value || event.touches.length !== 1) {
    swipeStart = null
    return
  }
  swipeStart = { x: event.touches[0].clientX, y: event.touches[0].clientY }
}

function onTouchEnd(event: TouchEvent) {
  if (!swipeStart) return
  const touch = event.changedTouches[0]
  const dx = touch.clientX - swipeStart.x
  const dy = touch.clientY - swipeStart.y
  swipeStart = null
  // 竖着滑（看图上下沿）和轻点都不要误判成翻页
  if (Math.abs(dx) < 48 || Math.abs(dx) < Math.abs(dy) * 1.2) return
  // 左滑＝往后翻（更早的一张），右滑＝往前翻
  if (dx < 0) step(1)
  else step(-1)
}

onMounted(async () => {
  window.addEventListener('keydown', onKey)
  await ensureGallery()
  const id = history.state?.photoId
  if (Number.isInteger(id)) requestAnimationFrame(() => {
    document.getElementById('photo-' + id)?.scrollIntoView({ block: 'center' })
  })
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKey)
  document.body.style.overflow = ''
})
</script>

<template>
  <section class="page">
    <header class="page-head">
      <div>
        <h1>图库</h1>
        <p>全部照片，按月份排；点开可以看大图，也能跳回那条记录。</p>
      </div>
      <button class="ghost" :disabled="gallery.status === 'loading'" @click="ensureGallery(true)">
        {{ gallery.status === 'loading' ? '整理中…' : '刷新' }}
      </button>
    </header>

    <div class="body">
      <p v-if="gallery.error" class="err">{{ gallery.error }}</p>

      <p v-if="!items.length && gallery.status === 'loading'" class="empty">正在整理照片…</p>
      <p v-else-if="!items.length && !gallery.error" class="empty">
        还没有照片。去「记录」里发一条带图的记录，这里就会自动收进来。
      </p>

      <section v-for="group in rendered" :key="group.key" class="group">
        <h2 class="group-title">
          {{ group.label }}
          <span>{{ group.items.length }} 张</span>
        </h2>
        <div class="grid">
          <div
            v-for="run in group.runs"
            :key="run.key"
            class="run"
            :style="{ '--run': run.color }"
            :title="`同一条记录的 ${run.items.length} 张`"
          >
            <button
              v-for="item in run.items"
              :key="item.id"
              type="button"
              class="cell" :id="'photo-' + item.id"
              :title="item.entry_excerpt || item.place_name || '照片'"
              @click="open(item)"
            >
              <img
                v-if="!failed.has(item.id)"
                :src="item.thumb_url"
                :alt="item.entry_excerpt || '照片'"
                loading="lazy"
                decoding="async"
                @error="markFailed(item.id, $event)"
              />
              <span v-else class="broken">照片读不出来</span>
            </button>
            <!-- 同一条记录的几张照片靠这条同色底边 + 淡底纹成组；
                 张数写在组的末尾（之前挂在照片角上的角标不够明显） -->
            <span v-if="run.items.length > 1" class="run-count">{{ run.items.length }} 张</span>
          </div>
        </div>
      </section>

      <div v-if="remaining > 0" class="more">
        <button class="ghost" :disabled="gallery.loadingMore" @click="showEarlier">
          {{ gallery.loadingMore ? '加载中…' : `显示更早的照片（还有 ${remaining} 张）` }}
        </button>
      </div>
    </div>

    <div
      v-if="active"
      class="viewer"
      @click.self="close"
      @touchstart.passive="onTouchStart"
      @touchend="onTouchEnd"
    >
      <div class="viewer-bar">
        <span class="counter">
          {{ viewerCount }}
          <em class="swipe-hint">左右滑动也可以翻</em>
        </span>
        <button class="icon" type="button" aria-label="关闭" @click="close">✕</button>
      </div>

      <button
        v-if="activeIndex < shownItems.length - 1"
        class="nav left"
        type="button"
        aria-label="上一张"
        @click.stop="step(1)"
      >
        ‹
      </button>

      <figure class="stage" :class="{ zoomed }" @dblclick.stop="zoomed = !zoomed">
        <img class="big" :src="active.display_url" :alt="active.entry_excerpt || '照片'" decoding="async" />
      </figure>

      <button
        v-if="activeIndex > 0"
        class="nav right"
        type="button"
        aria-label="下一张"
        @click.stop="step(-1)"
      >
        ›
      </button>

      <div class="panel">
        <p class="when">
          {{ dateTimeText(active.entry_happened_at, active.entry_tz_offset) }}
          <span v-if="active.place_name"> · {{ active.place_name }}</span>
        </p>
        <p v-if="active.entry_excerpt" class="excerpt">{{ active.entry_excerpt }}</p>
        <p v-else class="excerpt muted">这条记录只有图片。</p>
        <div class="actions">
          <button class="primary" type="button" @click="goEntry">查看这条记录</button>
          <a class="link" :href="active.original_url" target="_blank" rel="noreferrer">看原图</a>
          <button class="link" type="button" @click="close">关闭</button>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.page {
  display: flex;
  flex-direction: column;
  min-height: 100%;
}
.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  padding: 22px 24px 10px;
}
.page-head h1 {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
  color: var(--ink);
}
.page-head p {
  margin: 6px 0 0;
  font-size: 13px;
  color: #a29486;
}
.body {
  flex: 1;
  padding: 4px 24px 40px;
}
.err {
  margin: 0 0 12px;
  color: #c0392b;
  font-size: 13px;
}
.empty {
  margin: 40px 0;
  text-align: center;
  font-size: 14px;
  color: #a29486;
}
.group {
  content-visibility: auto;
  contain-intrinsic-size: auto 420px;
  margin-bottom: 22px;
}
.group-title {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin: 10px 0 10px;
  font-size: 14px;
  font-weight: 600;
  color: var(--ink);
}
.group-title span {
  font-size: 12px;
  font-weight: 400;
  color: var(--faint);
}
.grid {
  display: flex;
  flex-wrap: wrap;
  gap: 14px 10px;
  align-items: flex-start;
}
.run {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  padding: 6px 6px 9px;
  border-radius: 10px;
  /* 淡底纹先给一层不依赖 color-mix 的底色，支持的浏览器再叠上组色 */
  background: rgba(61, 44, 30, 0.04);
  background: color-mix(in srgb, var(--run, var(--line)) 12%, transparent);
  border-bottom: 5px solid var(--run, var(--line));
  box-shadow: inset 0 0 0 1px color-mix(in srgb, var(--run, var(--line)) 22%, transparent);
}
/* 组的张数：贴在色条右边，颜色跟着这一组的线走 */
.run-count {
  margin-left: auto;
  align-self: flex-end;
  padding-left: 6px;
  font-size: 11px;
  line-height: 1.2;
  color: var(--run, var(--faint));
  font-weight: 600;
  white-space: nowrap;
}
.cell {
  position: relative;
  width: clamp(112px, 11vw, 148px);
  aspect-ratio: 1;
  padding: 0;
  border: none;
  border-radius: 8px;
  overflow: hidden;
  background: var(--soft);
  cursor: pointer;
}
.cell img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
  transition: transform 0.25s ease;
}
.cell:hover img {
  transform: scale(1.04);
}
.broken {
  display: grid;
  place-items: center;
  width: 100%;
  height: 100%;
  font-size: 12px;
  color: var(--faint);
}
.more {
  display: flex;
  justify-content: center;
  padding: 10px 0 0;
}
.ghost {
  padding: 8px 16px;
  border: 1px solid var(--line);
  border-radius: 999px;
  background: var(--surface);
  color: var(--muted);
  font-size: 13px;
  font-family: inherit;
  cursor: pointer;
}
.ghost:disabled {
  opacity: 0.6;
  cursor: default;
}

/* ---- 大图查看器 ---- */
.viewer {
  position: fixed;
  inset: 0;
  z-index: 60;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 14px;
  padding: 18px;
  background: rgba(24, 18, 12, 0.92);
  backdrop-filter: blur(2px);
}
.viewer-bar {
  position: absolute;
  top: 14px;
  left: 18px;
  right: 18px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  color: var(--soft);
  font-size: 13px;
}
.counter {
  letter-spacing: 0.02em;
  opacity: 0.8;
}
/* 手指滑动的提示：只在窄屏出现，桌面有键盘和箭头不需要 */
.swipe-hint {
  display: none;
  margin-left: 10px;
  font-style: normal;
  font-size: 11.5px;
  opacity: 0.6;
}
.icon {
  border: none;
  background: none;
  color: var(--soft);
  font-size: 18px;
  cursor: pointer;
  padding: 4px 8px;
}
.stage {
  position: relative;
  margin: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  min-width: 220px;
  min-height: 160px;
  max-width: min(1100px, 92vw);
  max-height: 74vh;
  border-radius: 6px;
  background: rgba(255, 247, 238, 0.06);
}
.stage.zoomed { overflow: auto; display: block; }
.stage.zoomed .big { max-width: none; max-height: none; width: 165vw; cursor: zoom-out; }
.stage .big {
  cursor: zoom-in;
  max-width: min(1100px, 92vw);
  max-height: 74vh;
  border-radius: 6px;
  object-fit: contain;
  box-shadow: 0 18px 50px rgba(0, 0, 0, 0.45);
}
.nav {
  position: absolute;
  top: 50%;
  transform: translateY(-50%);
  /* 大图几乎占满屏宽时，两侧按钮会被图盖住（手机上就点不到）：
     抬到图上面一层，底色也加深一点，方便看清 */
  z-index: 4;
  width: 46px;
  height: 46px;
  border: none;
  border-radius: 50%;
  background: rgba(20, 14, 8, 0.55);
  color: var(--on-accent);
  font-size: 26px;
  line-height: 1;
  cursor: pointer;
  backdrop-filter: blur(4px);
}
.nav:hover {
  background: rgba(255, 247, 238, 0.28);
}
.nav.left {
  left: 18px;
}
.nav.right {
  right: 18px;
}
.panel {
  width: min(680px, 92vw);
  color: var(--soft);
}
.when {
  margin: 0;
  font-size: 13px;
  opacity: 0.85;
}
.excerpt {
  margin: 6px 0 0;
  font-size: 14px;
  line-height: 1.65;
  color: var(--on-accent);
}
.excerpt.muted {
  opacity: 0.6;
}
.actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 12px;
}
.primary {
  padding: 8px 16px;
  border: none;
  border-radius: 999px;
  background: var(--on-accent);
  color: var(--ink);
  font-size: 13px;
  font-weight: 600;
  font-family: inherit;
  cursor: pointer;
}
.link {
  padding: 8px 4px;
  border: none;
  background: none;
  color: #e6d6c2;
  font-size: 13px;
  font-family: inherit;
  text-decoration: underline;
  text-underline-offset: 3px;
  cursor: pointer;
}

@media (max-width: 760px) {
  .page-head {
    padding: 16px 14px 6px;
  }
  .body {
    padding: 2px 14px 28px;
  }
  .grid {
    grid-template-columns: repeat(auto-fill, minmax(108px, 1fr));
    gap: 4px;
  }
  /* 以前这里把两侧箭头 display:none 了，以为手机上能左右滑——其实滑不动，
     结果大图翻开就只能退出重进。现在箭头留着（小一号、往里靠），滑动也支持。 */
  .nav {
    width: 40px;
    height: 40px;
    font-size: 22px;
  }
  .nav.left {
    left: 10px;
  }
  .nav.right {
    right: 10px;
  }
  .swipe-hint {
    display: inline;
  }
  .stage .big,
  .stage {
    max-height: 62vh;
  }
}
</style>
