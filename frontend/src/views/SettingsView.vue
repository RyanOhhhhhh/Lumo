<script setup lang="ts">
/**
 * 设置页。
 *
 * 参考主流日记/相册类 App 的分组方式：账号 → 记录习惯 → 回看习惯 → 数据与关于。
 * 原则：每个开关都能在别处看到效果，不放「看着有用其实没接线」的项。
 * 偏好存服务端（users.prefs_json），换设备也一样。
 */
import { computed, nextTick, inject, type Ref, onBeforeUnmount, onMounted, ref } from 'vue'
import {
  api,
  token,
  userKey,
  localTime,
  type HealthInfo,
  type ReportStats,
  type SettingsStats,
  type User,
  type UserPrefs
} from '../api'
import { DEFAULT_PREFS, loadPrefs, prefsSync, savePrefs } from '../settings'
import { clearMapView } from '../mapState'
import { APP_VERSION, RELEASES } from '../version'

/**
 * 页面级的「上次看到的数据」。
 *
 * 从别的模块切回设置时，先用这份缓存把界面画出来（顶栏、折叠卡、摘要都在），
 * 再在后台静默刷新——否则每次进来都会闪一下「加载中」，明明只是本地请求。
 */
interface PageCache {
  me: User
  stats: SettingsStats
}

/** 用对象包一层，避免 TS 把模块级 `let x = null` 收窄成 never */
const pageCache: { data: PageCache | null } = { data: null }

const prefs = ref<UserPrefs>({ ...DEFAULT_PREFS })
const me = inject<Ref<User | null>>('account')!
const stats = ref<SettingsStats | null>(pageCache.data?.stats ?? null)
const reportStats = ref<ReportStats | null>(null)
const health = ref<HealthInfo | null>(null)
const loading = ref(!pageCache.data)
const saving = ref(false)
const toast = ref('')
const error = ref('')
// 「更新记录」浮层
const releasesOpen = ref(false)
// 先只列最近 10 条，点「加载更多」每次多 20 条（版本越攒越多，别一屏全铺开）
const RELEASE_INITIAL = 10
const RELEASE_STEP = 20
const releaseLimit = ref(RELEASE_INITIAL)
const shownReleases = computed(() => RELEASES.slice(0, releaseLimit.value))
function openReleases() {
  releaseLimit.value = RELEASE_INITIAL
  releasesOpen.value = true
}

// 昵称
const nickname = ref('')
// 密码
const oldPassword = ref('')
const newPassword = ref('')
const confirmPassword = ref('')

const initial = computed(() => (me.value?.nickname || me.value?.username || '我').slice(0, 1))

function flash(message: string) {
  toast.value = message
  error.value = ''
  window.setTimeout(() => {
    if (toast.value === message) toast.value = ''
  }, 2600)
}

function fail(err: unknown, fallback: string) {
  error.value = err instanceof Error ? err.message : fallback
  toast.value = ''
}

async function refresh() {
  const [loadedPrefs, data] = await Promise.all([loadPrefs(), api.settingsStats()])
  prefs.value = loadedPrefs
  const user = me.value
  if (!user) return
  nickname.value = user.nickname
  stats.value = data
  pageCache.data = { me: user, stats: data }
}

onMounted(async () => {
  // 有缓存就先把界面画出来，不在这一帧显示任何「加载中」
  if (pageCache.data) {
    prefs.value = prefsSync()
    nickname.value = pageCache.data.me.nickname
    loading.value = false
  }
  try {
    await refresh()
  } catch (err) {
    // 有旧数据时不要用红字盖住整页，只提示一句
    fail(err, '设置加载失败，刷新页面试试')
  } finally {
    loading.value = false
  }
  // 统计与版本是附加信息：单独拿，失败也不该把整页卡住
  api
    .reportStats()
    .then((value) => (reportStats.value = value))
    .catch(() => (reportStats.value = null))
  api
    .health()
    .then((value) => (health.value = value))
    .catch(() => (health.value = null))
})

/** 改一个设置项：先乐观改本地，再落库；失败就回滚成服务端的值 */
async function setPref<K extends keyof UserPrefs>(key: K, value: UserPrefs[K]) {
  if (saving.value || prefs.value[key] === value) return
  const before = { ...prefs.value }
  prefs.value = { ...prefs.value, [key]: value }
  saving.value = true
  try {
    prefs.value = await savePrefs({ [key]: value } as Partial<UserPrefs>)
    if (key === 'timeline_default_open') {
      // 换了默认展开方式，就把「上次手动展开的月份」清掉，否则看不出变化
      localStorage.removeItem(userKey('timeline.open'))
    }
    if (key === 'map_remember_view') {
      // 换记忆范围时清掉旧视野，否则旧的 session 值会立刻被当成新范围的值
      clearMapView()
    }
    flash('已保存')
  } catch (err) {
    prefs.value = before
    fail(err, '保存失败，稍后再试')
  } finally {
    saving.value = false
  }
}

async function saveNickname() {
  const next = nickname.value.trim()
  if (!next || next === me.value?.nickname) return
  saving.value = true
  try {
    me.value = await api.updateMe(next)
    nickname.value = me.value.nickname
    flash('昵称已更新')
  } catch (err) {
    fail(err, '昵称没改成，1-24 个字')
  } finally {
    saving.value = false
  }
}

async function changePassword() {
  if (newPassword.value !== confirmPassword.value) {
    error.value = '两次输入的新密码不一样'
    return
  }
  saving.value = true
  try {
    await api.changePassword(oldPassword.value, newPassword.value)
    oldPassword.value = ''
    newPassword.value = ''
    confirmPassword.value = ''
    token.clear()
  } catch (err) {
    fail(err, '改密码失败')
  } finally {
    saving.value = false
  }
}

// 头像：点按钮选图，服务端裁成 512 方图
const avatarInput = ref<HTMLInputElement | null>(null)
const avatarBusy = ref(false)

async function onAvatarChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  avatarBusy.value = true
  try {
    me.value = await api.uploadAvatar(file)
    flash('头像已更新')
  } catch (err) {
    fail(err, '换头像失败，再试一次')
  } finally {
    avatarBusy.value = false
  }
}

async function resetAvatar() {
  if (avatarBusy.value) return
  avatarBusy.value = true
  try {
    await api.resetAvatar()
    me.value = await api.me()
    flash('已恢复默认头像')
  } catch (err) {
    fail(err, '恢复默认头像失败')
  } finally {
    avatarBusy.value = false
  }
}

const hiddenList = ref<import('../api').Entry[]>([])
const hiddenCursor = ref<string | null>(null)
const hiddenBusy = ref(false)
async function hiddenPage(more = false) {
  if (hiddenBusy.value) return
  hiddenBusy.value = true
  try {
    const page = await api.hidden(more ? hiddenCursor.value : null)
    hiddenList.value = [...(more ? hiddenList.value : []), ...page.items]
    hiddenCursor.value = page.next_cursor
  } catch (err) { fail(err, '隐藏记录加载失败') }
  finally { hiddenBusy.value = false }
}
async function recover(id: number) {
  if (hiddenBusy.value || !confirm('恢复后，这条记录会重新显示在时间轴等页面。继续吗？')) return
  hiddenBusy.value = true
  try {
    await api.restoreEntry(id)
    hiddenList.value = hiddenList.value.filter(e => e.id !== id)
    await refresh()
    flash('已恢复显示')
  } catch (err) { fail(err, '恢复失败') }
  finally { hiddenBusy.value = false }
}

const exporting = ref(false)
const exportBytes = ref(0)
let controller: AbortController | undefined
onBeforeUnmount(() => controller?.abort())

async function exportAll(format: 'json' | 'md') {
  if (exporting.value) return
  exporting.value = true
  exportBytes.value = 0
  controller = new AbortController()
  const { signal } = controller
  let writer: FileSystemWritableFileStream | undefined
  try {
    const suggestedName = `留光-导出-${new Date().toISOString().slice(0, 10)}.${format}`
    const browser = window as Window & {
      showSaveFilePicker?: (opts: { suggestedName: string }) => Promise<FileSystemFileHandle>
    }
    if (browser.showSaveFilePicker) {
      const handle = await browser.showSaveFilePicker({ suggestedName })
      signal.throwIfAborted()
      writer = await handle.createWritable()
    }
    const blob = await api.exportAll(format, signal, size => exportBytes.value = size, writer)
    signal.throwIfAborted()
    if (writer) await writer.close()
    if (blob) {
      const a = document.createElement('a')
      a.href = URL.createObjectURL(blob)
      a.download = suggestedName
      a.click()
      window.setTimeout(() => URL.revokeObjectURL(a.href), 60000)
    }
    flash(writer ? '导出完成' : '已开始下载')
  } catch (err) {
    await writer?.abort().catch(() => {})
    if (!signal.aborted && (err as Error).name !== 'AbortError') fail(err, '导出失败')
  } finally {
    exporting.value = false
  }
}

function fmtBytes(bytes: number): string {
  if (!bytes) return '0 MB'
  const mb = bytes / 1024 / 1024
  return mb >= 1024 ? `${(mb / 1024).toFixed(1)} GB` : `${mb.toFixed(1)} MB`
}

function fmtDate(iso: string | null, offset: number): string {
  if (!iso) return '—'
  return localTime(iso, offset).slice(0, 10)
}

const span = computed(() => {
  const s = stats.value
  if (!s || !s.first_entry_at) return '还没有记录'
  return `${fmtDate(s.first_entry_at, s.first_entry_tz_offset)} → ${fmtDate(
    s.latest_entry_at,
    s.latest_entry_tz_offset
  )}`
})

/* ---------- 分组折叠：默认只摊开一组，其余点开再看 ---------- */

const OPEN_KEY = userKey('settings.open')
const openGroups = ref<string[]>(readOpenGroups())

function readOpenGroups(): string[] {
  try {
    const raw = localStorage.getItem(OPEN_KEY)
    if (raw) {
      const parsed: unknown = JSON.parse(raw)
      if (Array.isArray(parsed)) {
        const keys = parsed.filter((item): item is string => typeof item === 'string')
        // 全关掉也是一种合法状态，不要强行塞一组回去
        return keys
      }
    }
  } catch {
    // 存坏了就当没存过
  }
  return ['account']
}

const sections = { account: '账号', compose: '记录', review: '回顾', reports: '总结', appearance: '外观', data: '数据', system: '系统' }
async function jumpSection(key: string) {
  if (!isOpen(key)) toggleGroup(key)
  await nextTick()
  document.getElementById('settings-' + key)?.scrollIntoView({ block: 'start' })
}

function isOpen(key: string): boolean {
  return openGroups.value.includes(key)
}

function toggleGroup(key: string) {
  openGroups.value = isOpen(key)
    ? openGroups.value.filter((item) => item !== key)
    : [...openGroups.value, key]
  try {
    localStorage.setItem(OPEN_KEY, JSON.stringify(openGroups.value))
  } catch {
    // 隐私模式存不了，本次会话内仍然有效
  }
}

/** 折叠状态下的一句话摘要，让人不展开也知道里面现在是什么设置 */
const sumAccount = computed(() => {
  if (!me.value) return ''
  return `@${me.value.username ?? me.value.email} · ${me.value.nickname}`
})

const sumCompose = computed(() => {
  const after = prefs.value.compose_after_save === 'stay' ? '留在原地接着写' : '回时间轴'
  const locate = prefs.value.compose_auto_location ? '自动定位' : '不自动定位'
  const draft = prefs.value.compose_draft ? '存草稿' : '不存草稿'
  return `${after} · ${locate} · ${draft}`
})

const sumReview = computed(() => {
  const open = { latest: '只开最近一月', none: '全折叠' }[prefs.value.timeline_default_open]
  const clock = prefs.value.time_format === '12h' ? '12 小时制' : '24 小时制'
  const map = { persistent: '地图一直记住', session: '地图记本次', off: '地图不记位置' }[
    prefs.value.map_remember_view
  ]
  return `${open} · ${clock} · ${map}`
})

const sumReports = computed(() => {
  const tone = prefs.value.report_tone === 'plain' ? '平实语气' : '像朋友聊'
  const len = prefs.value.report_length === 'long' ? '写长些' : '写短些'
  const auto = prefs.value.report_auto
    ? `自动 ${pad2(prefs.value.report_auto_hour)}:${pad2(prefs.value.report_auto_minute)}`
    : '手动'
  return `${tone} · ${len} · ${auto}`
})

function pad2(n: number): string {
  return String(n).padStart(2, '0')
}

function setAutoHour(event: Event) {
  setPref('report_auto_hour', Number((event.target as HTMLSelectElement).value))
}

function setAutoMinute(event: Event) {
  setPref('report_auto_minute', Number((event.target as HTMLSelectElement).value))
}

const sumData = computed(() =>
  stats.value ? `${stats.value.entry_count} 条 · ${fmtBytes(stats.value.storage_bytes)}` : ''
)

// —— 报告统计（流水表，含已被重新生成覆盖的旧报告） ——
const REPORT_KINDS: { key: 'daily' | 'weekly' | 'monthly' | 'yearly'; label: string }[] = [
  { key: 'daily', label: '日报' },
  { key: 'weekly', label: '周报' },
  { key: 'monthly', label: '月报' },
  { key: 'yearly', label: '年报' }
]

/** 按类型取一行（没有的类型给 0，界面结构稳定不跳动） */
function kindStat(kind: (typeof REPORT_KINDS)[number]['key']) {
  const found = reportStats.value?.by_kind.find((item) => item.kind === kind)
  return found ?? { kind, runs: 0, done: 0, failed: 0, tokens_in: 0, tokens_out: 0, last_at: null }
}

const reportTokensTotal = computed(() => {
  const value = reportStats.value
  return value ? value.tokens_in + value.tokens_out : 0
})

// —— 系统 ——
const sumSystem = computed(() => {
  const backend = health.value?.version
  if (!backend) return `v${APP_VERSION}`
  return backend === APP_VERSION ? `v${APP_VERSION} · 前后端一致` : `v${APP_VERSION} · 后端 ${backend}`
})

/** 外观：主题（整套配色，不是只换一个强调色）与缩放、动效 */
const THEMES = [
  { key: 'clay' as const, label: '陶土', paper: '#fdfbf8', accent: 'var(--ink)' },
  { key: 'cream' as const, label: '奶油', paper: '#fdf7ef', accent: '#b3743f' },
  { key: 'matcha' as const, label: '抹茶', paper: '#f7faf2', accent: '#5b7c4e' },
  { key: 'mist' as const, label: '雾蓝', paper: '#f5f8fb', accent: '#4c6f8f' },
  { key: 'sakura' as const, label: '樱花', paper: '#fdf6f7', accent: '#b4627b' },
  { key: 'klein' as const, label: '克莱因', paper: '#f4f7fe', accent: '#2f4bd0' },
  { key: 'film' as const, label: '胶片', paper: '#f6f1e4', accent: '#7a5b3c' },
  { key: 'midnight' as const, label: '暗夜', paper: '#17130f', accent: '#d99a52' }
]

const SCALES = [
  { key: 'compact' as const, label: '紧凑' },
  { key: 'normal' as const, label: '标准' },
  { key: 'roomy' as const, label: '宽松' }
]

const sumAppearance = computed(() => {
  const theme = THEMES.find((item) => item.key === prefs.value.theme_accent)?.label ?? '陶土'
  const scale = SCALES.find((item) => item.key === prefs.value.ui_scale)?.label ?? '标准'
  const motion = prefs.value.reduce_motion ? '动效精简' : '动效完整'
  return `${theme} · ${scale} · ${motion}`
})

// 常用短语的编辑器已经下线（Ryan：记录页正文别被快捷词挤着），
// 后端 compose_templates 字段保留着，老偏好不会报错
</script>

<template>
  <div class="settings">
    <header class="page-head">
      <div>
        <h1>设置</h1>
        <p>账号、记录习惯、回看方式，改了立刻生效</p>
      </div>
      <div class="head-state">
        <span v-if="toast" class="ok">{{ toast }}</span>
        <span v-else-if="saving" class="dim">保存中…</span>
      </div>
    </header>

    <main class="body">
      <p v-if="error" class="error">{{ error }}</p>

      <div v-if="loading" class="skeleton" aria-hidden="true">
        <div v-for="n in 4" :key="n" class="skel-card" />
      </div>

      <template v-else>
        <!-- 账号 -->
        <nav aria-label="设置快捷入口" class="jump-links">
          <router-link class="mini plain" to="/admin/entries?state=deleted">回收站（管理验证）</router-link>
          <button class="mini plain" v-for="(label, key) in sections" :key="key" @click="jumpSection(key)">{{ label }}</button>
        </nav>
        <section id="settings-account" class="card" :class="{ open: isOpen('account') }">
          <button
            class="card-head"
            type="button"
            :aria-expanded="isOpen('account')"
            @click="toggleGroup('account')"
          >
            <span class="card-title">账号</span>
            <span class="card-sum">{{ sumAccount }}</span>
            <svg class="chev" :class="{ up: isOpen('account') }" viewBox="0 0 24 24" aria-hidden="true">
              <path d="M6 9l6 6 6-6" />
            </svg>
          </button>
          <div v-if="isOpen('account')" class="card-body">
          <div class="row avatar-row">
            <button class="avatar" type="button" @click="avatarInput?.click()">
              <img v-if="me?.avatar_url" :src="me.avatar_url" alt="头像" />
              <span v-else>{{ initial }}</span>
            </button>
            <div class="grow">
              <div class="avatar-actions">
                <button class="mini" :disabled="avatarBusy" @click="avatarInput?.click()">
                  {{ avatarBusy ? '处理中…' : '换一张' }}
                </button>
                <button class="mini plain" :disabled="avatarBusy" @click="resetAvatar">
                  恢复默认
                </button>
              </div>
              <p class="hint">会裁成正方形，原图不保留。</p>
            </div>
            <input
              ref="avatarInput"
              class="file"
              type="file"
              accept="image/*"
              @change="onAvatarChange"
            />
          </div>

          <div class="row">
            <label class="label" for="nickname">昵称</label>
            <div class="field">
              <input
                id="nickname"
                v-model="nickname"
                maxlength="24"
                placeholder="别人看到的名字"
                @keyup.enter="saveNickname"
              />
              <button
                class="mini"
                :disabled="saving || !nickname.trim() || nickname.trim() === me?.nickname"
                @click="saveNickname"
              >
                保存
              </button>
            </div>
          </div>
          <p class="hint">只是显示名，改它不影响登录——登录账号仍是 @{{ me?.username || me?.email }}。</p>

          <div class="row">
            <span class="label">账号</span>
            <span class="value">@{{ me?.username || me?.email }}</span>
          </div>
          <p class="hint">用来登录，不能改。想换账号请让管理员新建一个。</p>
          <div class="row">
            <span class="label">注册于</span>
            <span class="value">{{ me ? localTime(me.created_at, 480).slice(0, 10) : '—' }}</span>
          </div>

          <div class="divider" />

          <p class="sub">改密码</p>
          <div class="row">
            <label class="label" for="old-pw">原密码</label>
            <input id="old-pw" v-model="oldPassword" class="inline" type="password" autocomplete="current-password" />
          </div>
          <div class="row">
            <label class="label" for="new-pw">新密码</label>
            <input id="new-pw" v-model="newPassword" class="inline" type="password" autocomplete="new-password" />
          </div>
          <div class="row">
            <label class="label" for="confirm-pw">再输一次</label>
            <div class="field">
              <input
                id="confirm-pw"
                v-model="confirmPassword"
                class="inline"
                type="password"
                autocomplete="new-password"
              />
              <button
                class="mini"
                :disabled="saving || !oldPassword || newPassword.length < 6 || !confirmPassword"
                @click="changePassword"
              >
                更新密码
              </button>
            </div>
          </div>
          <p class="hint">至少 6 位。修改后所有设备都会退出，请用新密码重新登录。</p>
          </div>
        </section>

        <!-- 记录 -->
        <section id="settings-compose" class="card" :class="{ open: isOpen('compose') }">
          <button
            class="card-head"
            type="button"
            :aria-expanded="isOpen('compose')"
            @click="toggleGroup('compose')"
          >
            <span class="card-title">记录</span>
            <span class="card-sum">{{ sumCompose }}</span>
            <svg class="chev" :class="{ up: isOpen('compose') }" viewBox="0 0 24 24" aria-hidden="true">
              <path d="M6 9l6 6 6-6" />
            </svg>
          </button>
          <div v-if="isOpen('compose')" class="card-body">
          <div class="row">
            <span class="label">发布之后</span>
            <div class="seg">
              <button
                :class="{ on: prefs.compose_after_save === 'timeline' }"
                @click="setPref('compose_after_save', 'timeline')"
              >
                回时间轴
              </button>
              <button
                :class="{ on: prefs.compose_after_save === 'stay' }"
                @click="setPref('compose_after_save', 'stay')"
              >
                留在这里接着写
              </button>
            </div>
          </div>
          <p class="hint">连续记好几条时，「留在这里」省得来回跳。</p>

          <div class="row">
            <span class="label">进记录页自动定位</span>
            <button
              class="switch"
              :class="{ on: prefs.compose_auto_location }"
              role="switch"
              :aria-checked="prefs.compose_auto_location"
              @click="setPref('compose_auto_location', !prefs.compose_auto_location)"
            >
              <i />
            </button>
          </div>
          <p class="hint">打开后每次进记录页就向浏览器要一次定位；关着更省电，需要时点「用当前位置」。</p>

          <div class="row">
            <span class="label">照片带出拍摄时间地点</span>
            <button
              class="switch"
              :class="{ on: prefs.compose_use_photo_exif }"
              role="switch"
              :aria-checked="prefs.compose_use_photo_exif"
              @click="setPref('compose_use_photo_exif', !prefs.compose_use_photo_exif)"
            >
              <i />
            </button>
          </div>
          <p class="hint">关掉后选图不再自动填地点，仍可手动定位或在地图上选点。</p>

          <div class="row">
            <span class="label">自动存草稿</span>
            <button
              class="switch"
              :class="{ on: prefs.compose_draft }"
              role="switch"
              :aria-checked="prefs.compose_draft"
              @click="setPref('compose_draft', !prefs.compose_draft)"
            >
              <i />
            </button>
          </div>
          <p class="hint">自动保存文字、时间、地点和心情。点击发布后，未完成的照片也会暂存在本机，成功或停止重试后清除。关闭后不再保存新草稿。</p>
          </div>
        </section>

        <!-- 回看 -->
        <section id="settings-review" class="card" :class="{ open: isOpen('review') }">
          <button
            class="card-head"
            type="button"
            :aria-expanded="isOpen('review')"
            @click="toggleGroup('review')"
          >
            <span class="card-title">回看</span>
            <span class="card-sum">{{ sumReview }}</span>
            <svg class="chev" :class="{ up: isOpen('review') }" viewBox="0 0 24 24" aria-hidden="true">
              <path d="M6 9l6 6 6-6" />
            </svg>
          </button>
          <div v-if="isOpen('review')" class="card-body">
          <div class="row">
            <span class="label">进时间轴时</span>
            <div class="seg">
              <button
                :class="{ on: prefs.timeline_default_open === 'latest' }"
                @click="setPref('timeline_default_open', 'latest')"
              >
                只开最近一月
              </button>
              <button
                :class="{ on: prefs.timeline_default_open === 'none' }"
                @click="setPref('timeline_default_open', 'none')"
              >
                全折叠
              </button>
            </div>
          </div>
          <p class="hint">
            年份、月份都可以点开点收，收起来的部分不会去服务器取，翻旧记录也不费流量。
          </p>

          <div class="row">
            <span class="label">时间格式</span>
            <div class="seg">
              <button
                :class="{ on: prefs.time_format === '24h' }"
                @click="setPref('time_format', '24h')"
              >
                24 小时制
              </button>
              <button
                :class="{ on: prefs.time_format === '12h' }"
                @click="setPref('time_format', '12h')"
              >
                12 小时制
              </button>
            </div>
          </div>
          <p class="hint">选了 12 小时制，时间会显示成「下午 10:40」。</p>

          <div class="row">
            <span class="label">显示周几</span>
            <button
              class="switch"
              :class="{ on: prefs.show_weekday }"
              role="switch"
              :aria-checked="prefs.show_weekday"
              @click="setPref('show_weekday', !prefs.show_weekday)"
            >
              <i />
            </button>
          </div>
          <p class="hint">关掉后时间轴的日期圆点下面只留日号，看起来更清爽。</p>

          <div class="row">
            <span class="label">登录后先进</span>
            <div class="seg">
              <button
                :class="{ on: prefs.home_view === 'timeline' }"
                @click="setPref('home_view', 'timeline')"
              >
                时间轴
              </button>
              <button :class="{ on: prefs.home_view === 'map' }" @click="setPref('home_view', 'map')">
                地图
              </button>
              <button
                :class="{ on: prefs.home_view === 'compose' }"
                @click="setPref('home_view', 'compose')"
              >
                记录
              </button>
            </div>
          </div>
          <p class="hint">只影响登录之后先落到哪一页，随时可以从侧栏切。</p>

          <div class="row">
            <span class="label">地图记住位置</span>
            <div class="seg">
              <button
                :class="{ on: prefs.map_remember_view === 'persistent' }"
                @click="setPref('map_remember_view', 'persistent')"
              >
                一直记住
              </button>
              <button
                :class="{ on: prefs.map_remember_view === 'session' }"
                @click="setPref('map_remember_view', 'session')"
              >
                本次会话
              </button>
              <button
                :class="{ on: prefs.map_remember_view === 'off' }"
                @click="setPref('map_remember_view', 'off')"
              >
                每次都回默认
              </button>
            </div>
          </div>
          <p class="hint">切到时间轴、点开记录再回来，地图都停在你刚看的地方；这里管刷新或重开之后还记不记得。</p>
          </div>
        </section>

        <!-- 报告 -->
        <section id="settings-reports" class="card" :class="{ open: isOpen('reports') }">
          <button
            class="card-head"
            type="button"
            :aria-expanded="isOpen('reports')"
            @click="toggleGroup('reports')"
          >
            <span class="card-title">生活总结</span>
            <span class="card-sum">{{ sumReports }}</span>
            <svg class="chev" :class="{ up: isOpen('reports') }" viewBox="0 0 24 24" aria-hidden="true">
              <path d="M6 9l6 6 6-6" />
            </svg>
          </button>
          <div v-if="isOpen('reports')" class="card-body">
            <div class="row">
              <span class="label">语气</span>
              <div class="seg">
                <button
                  :class="{ on: prefs.report_tone === 'warm' }"
                  @click="setPref('report_tone', 'warm')"
                >
                  像朋友聊
                </button>
                <button
                  :class="{ on: prefs.report_tone === 'plain' }"
                  @click="setPref('report_tone', 'plain')"
                >
                  平实的旁白
                </button>
              </div>
            </div>
            <p class="hint">「像朋友聊」会用「你」来说话、从某一天某件小事切入；「平实的旁白」更收着，不抒情。</p>

            <div class="row">
              <span class="label">篇幅</span>
              <div class="seg">
                <button
                  :class="{ on: prefs.report_length === 'short' }"
                  @click="setPref('report_length', 'short')"
                >
                  短一些
                </button>
                <button
                  :class="{ on: prefs.report_length === 'long' }"
                  @click="setPref('report_length', 'long')"
                >
                  长一些
                </button>
              </div>
            </div>
            <p class="hint">短：日报 300～500 字；长：日报 500～700 字（周月年报按比例加）。</p>

            <div class="row">
              <span class="label">把照片一起给 AI</span>
              <button
                class="switch"
                :class="{ on: prefs.report_include_photos }"
                role="switch"
                :aria-checked="prefs.report_include_photos"
                @click="setPref('report_include_photos', !prefs.report_include_photos)"
              >
                <i />
              </button>
            </div>
            <p class="hint">开着会多花些 tokens、慢一点，但写出来的细节更具体。</p>

            <div class="row">
              <span class="label">结尾留一句话</span>
              <button
                class="switch"
                :class="{ on: prefs.report_advice }"
                role="switch"
                :aria-checked="prefs.report_advice"
                @click="setPref('report_advice', !prefs.report_advice)"
              >
                <i />
              </button>
            </div>
            <p class="hint">关掉后只把这段时间讲完就收，不给任何建议。</p>

            <div class="row">
              <span class="label">到点自动生成</span>
              <button
                class="switch"
                :class="{ on: prefs.report_auto }"
                role="switch"
                :aria-checked="prefs.report_auto"
                @click="setPref('report_auto', !prefs.report_auto)"
              >
                <i />
              </button>
            </div>
            <p class="hint">
              日报次日、周报下周一、月报次月 1 号、年报次年 1 月 1 号自动生成；那天没有记录就跳过，不花钱。
            </p>

            <div v-if="prefs.report_auto" class="row">
              <span class="label">生成时间</span>
              <div class="seg time-seg">
                <select :value="prefs.report_auto_hour" @change="setAutoHour">
                  <option v-for="h in 24" :key="h" :value="h - 1">{{ pad2(h - 1) }}</option>
                </select>
                <b class="colon">:</b>
                <select :value="prefs.report_auto_minute" @change="setAutoMinute">
                  <option v-for="m in 60" :key="m" :value="m - 1">{{ pad2(m - 1) }}</option>
                </select>
              </div>
            </div>
            <p v-if="prefs.report_auto" class="hint">
              默认 00:01（按服务器本地时间）。睡着的时候不方便看手机，可以改成早上 7、8 点。
            </p>
          </div>
        </section>

        <!-- 外观 -->
        <section id="settings-appearance" class="card" :class="{ open: isOpen('appearance') }">
          <button
            class="card-head"
            type="button"
            :aria-expanded="isOpen('appearance')"
            @click="toggleGroup('appearance')"
          >
            <span class="card-title">外观</span>
            <span class="card-sum">{{ sumAppearance }}</span>
            <svg class="chev" :class="{ up: isOpen('appearance') }" viewBox="0 0 24 24" aria-hidden="true">
              <path d="M6 9l6 6 6-6" />
            </svg>
          </button>
          <div v-if="isOpen('appearance')" class="card-body">
            <div class="row">
              <span class="label">主题</span>
              <div class="swatches">
                <button
                  v-for="item in THEMES"
                  :key="item.key"
                  class="swatch"
                  :class="{ on: prefs.theme_accent === item.key }"
                  :title="item.label"
                  @click="setPref('theme_accent', item.key)"
                >
                  <i :style="{ background: item.paper, borderColor: item.accent }">
                    <b :style="{ background: item.accent }" />
                  </i>
                  <span>{{ item.label }}</span>
                </button>
              </div>
            </div>
            <p class="hint">
              每套都是整套配色：纸色、卡片、字色、按钮一起换。<b>暗夜</b>是深色底，晚上用不刺眼；
              其余几套纸色都很浅，照片放上去不会串色。
            </p>

            <div class="row">
              <span class="label">界面缩放</span>
              <div class="seg">
                <button
                  v-for="item in SCALES"
                  :key="item.key"
                  :class="{ on: prefs.ui_scale === item.key }"
                  @click="setPref('ui_scale', item.key)"
                >
                  {{ item.label }}
                </button>
              </div>
            </div>
            <p class="hint">字小看着费劲就选「宽松」，一屏想多看点就选「紧凑」。</p>

            <div class="row">
              <span class="label">减少动效</span>
              <button
                class="switch"
                :class="{ on: prefs.reduce_motion }"
                role="switch"
                :aria-checked="prefs.reduce_motion"
                @click="setPref('reduce_motion', !prefs.reduce_motion)"
              >
                <i />
              </button>
            </div>
            <p class="hint">关掉页面过渡与地图动画，界面切换变成瞬时；晕动敏感或老设备上更稳。</p>
          </div>
        </section>

        <!-- 数据 -->
        <section id="settings-data" class="card" :class="{ open: isOpen('data') }">
          <button
            class="card-head"
            type="button"
            :aria-expanded="isOpen('data')"
            @click="toggleGroup('data')"
          >
            <span class="card-title">我的数据</span>
            <span class="card-sum">{{ sumData }}</span>
            <svg class="chev" :class="{ up: isOpen('data') }" viewBox="0 0 24 24" aria-hidden="true">
              <path d="M6 9l6 6 6-6" />
            </svg>
          </button>
          <div v-if="isOpen('data')" class="card-body">
          <div class="grid">
            <div class="stat">
              <b>{{ stats?.entry_count ?? '—' }}</b>
              <span>条记录</span>
            </div>
            <div class="stat">
              <b>{{ stats?.media_count ?? '—' }}</b>
              <span>张照片</span>
            </div>
            <div class="stat">
              <b>{{ stats ? fmtBytes(stats.storage_bytes) : '—' }}</b>
              <span>占用空间</span>
            </div>
            <div class="stat">
              <b>{{ stats?.report_count ?? '—' }}</b>
              <span>份报告</span>
            </div>
          </div>

          <div class="row">
            <span class="label">时间跨度</span>
            <span class="value">{{ span }}</span>
          </div>
          <div v-if="stats?.hidden_count" class="row">
            <button class="mini" :disabled="hiddenBusy" @click="hiddenPage()">查看已隐藏</button>
            <span class="value">{{ stats.hidden_count }} 条（不显示在时间轴和地图）</span>
          </div>

          <div class="row" v-if="hiddenList.length || hiddenCursor">
            <div>
              <p v-for="e in hiddenList" :key="e.id">{{ e.content.slice(0, 60) || '照片记录' }} · {{ e.media.length }} 张
                <button class="mini" :disabled="hiddenBusy" @click="recover(e.id)">恢复显示</button>
              </p>
              <button class="mini" v-if="hiddenCursor" :disabled="hiddenBusy" @click="hiddenPage(true)">更多</button>
              <button class="mini" @click="hiddenList = []; hiddenCursor = null">收起</button>
            </div>
          </div>
          <div class="row">
            <span class="label">导出</span>
            <div class="field">
              <button class="mini"  :disabled="exporting" @click="exportAll('json')">JSON</button>
              <button class="mini plain"  :disabled="exporting" @click="exportAll('md')">Markdown</button>
              <button v-if="exporting" class="mini" @click="controller?.abort()">取消导出 · {{ fmtBytes(exportBytes) }}</button>
            </div>
          </div>
          <p class="hint">JSON 给程序用；Markdown 直接能读，粘进笔记软件也行。都含文字、时间、坐标、地名与图片签名链接；图片文件本身请用 NAS 备份。</p>

          <div class="divider" />

          <div class="row">
            <span class="label">报告</span>
            <span class="value">
              共 {{ reportStats?.total_runs ?? 0 }} 次生成
              <template v-if="reportStats?.replaced_runs">
                ，其中 {{ reportStats.replaced_runs }} 次是重新生成（旧的那份被覆盖了）
              </template>
            </span>
          </div>
          <div class="row">
            <span class="label">token</span>
            <span class="value">
              {{ reportTokensTotal.toLocaleString('zh-CN') }}
              <template v-if="reportStats">
                （输入 {{ reportStats.tokens_in.toLocaleString('zh-CN') }} / 输出
                {{ reportStats.tokens_out.toLocaleString('zh-CN') }}）
              </template>
            </span>
          </div>
          <div class="kinds">
            <div v-for="item in REPORT_KINDS" :key="item.key" class="kind">
              <b>{{ item.label }}</b>
              <span>{{ kindStat(item.key).runs }} 次<template v-if="kindStat(item.key).failed">（失败 {{ kindStat(item.key).failed }}）</template></span>
              <em>{{ (kindStat(item.key).tokens_in + kindStat(item.key).tokens_out).toLocaleString('zh-CN') }} tokens</em>
            </div>
          </div>
          <p class="hint">
            统计来自生成流水，所以已经被重新生成替换掉的旧报告、以及删掉的报告都算在内。
            token 是模型返回的用量，缓存命中的部分实际扣费会低一些。
          </p>
          </div>
        </section>

        <!-- 系统 -->
        <section id="settings-system" class="card" :class="{ open: isOpen('system') }">
          <button
            class="card-head"
            type="button"
            :aria-expanded="isOpen('system')"
            @click="toggleGroup('system')"
          >
            <span class="card-title">系统</span>
            <span class="card-sum">{{ sumSystem }}</span>
            <svg class="chev" :class="{ up: isOpen('system') }" viewBox="0 0 24 24" aria-hidden="true">
              <path d="M6 9l6 6 6-6" />
            </svg>
          </button>
          <div v-if="isOpen('system')" class="card-body">
            <div class="row">
              <span class="label">应用版本</span>
              <div class="field">
                <span class="value">{{ APP_VERSION }}（开发中）</span>
                <button class="mini plain" @click="openReleases">更新记录</button>
              </div>
            </div>
            <div class="row">
              <span class="label">后端版本</span>
              <span class="value">
                <template v-if="health?.version">
                  {{ health.version }}
                  <template v-if="health.version === APP_VERSION">· 与前端一致</template>
                  <template v-else>· 与前端不一致，重启一下后端</template>
                </template>
                <template v-else>连不上（后端没起来？）</template>
              </span>
            </div>
            <div class="row">
              <span class="label">运行状态</span>
              <span class="value">{{ health?.status === 'ok' ? '正常' : '未知' }}</span>
            </div>
            <div class="row">
              <span class="label">关于</span>
              <span class="value">留光 · 把日子留下来</span>
            </div>
            <router-link class="row link" to="/diag">
              <span class="label">网络诊断</span>
              <span class="value">连不上时点这里 →</span>
            </router-link>
            <p class="hint">
              版本号三段：第三位是完善旧功能、修问题（0.7.1 → 0.7.2），第二位是上新功能或一次改五处以上
              （0.7.2 → 0.8.0），最前面的 0 由你自己决定要不要动。
            </p>
          </div>
        </section>
      </template>
    </main>

    <div v-if="releasesOpen" class="sheet" @click.self="releasesOpen = false">
      <div class="sheet-card" role="dialog" aria-label="更新记录">
        <div class="sheet-head">
          <b>更新记录</b>
          <button class="mini plain" @click="releasesOpen = false">关闭</button>
        </div>
        <ol class="releases">
          <li v-for="rel in shownReleases" :key="rel.version">
            <p class="rel-line">
              <b>v{{ rel.version }}</b>
              <span>{{ rel.date }}</span>
            </p>
            <ul>
              <li v-for="item in rel.items" :key="item">{{ item }}</li>
            </ul>
          </li>
        </ol>
        <div v-if="RELEASES.length > releaseLimit" class="releases-more">
          <button class="mini plain" @click="releaseLimit += RELEASE_STEP">
            加载更多（还有 {{ RELEASES.length - releaseLimit }} 条）
          </button>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.settings {
  /* 百分比跟着外层滚动容器（App.main）的高度走，写成 100dvh 会多出一截可滚的空白 */
  min-height: 100%;
  background: var(--paper);
  padding-bottom: 48px;
}
.page-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 12px;
  max-width: 680px;
  margin: 0 auto;
  padding: 20px 16px 6px;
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
.head-state {
  font-size: 12px;
  white-space: nowrap;
}
.ok {
  color: #3f7d4f;
}
.dim {
  color: var(--faint);
}
.body {
  display: grid;
  gap: 14px;
  max-width: 680px;
  margin: 0 auto;
  padding: 10px 16px 0;
}
.card {
  display: grid;
  gap: 10px;
  padding: 16px;
  border-radius: 16px;
  background: var(--surface);
  box-shadow: 0 1px 2px rgba(61, 44, 30, 0.05);
}
/* 首次进入（还没有缓存）时的骨架：画卡片轮廓而不是印「加载中…」 */
.skeleton {
  display: grid;
  gap: 14px;
}
.skel-card {
  height: 62px;
  border-radius: 16px;
  background: var(--surface);
  box-shadow: inset 0 0 0 1px var(--soft);
  animation: skel 1.1s ease-in-out infinite alternate;
}
@keyframes skel {
  from {
    opacity: 0.55;
  }
  to {
    opacity: 1;
  }
}
.reduce-motion .skel-card,
body.reduce-motion .skel-card {
  animation: none;
}
.card h2 {
  margin: 0 0 2px;
  font-size: 15px;
  font-weight: 600;
}
/* 折叠头：一行放标题 + 当前设置摘要 + 箭头，点整行展开 */
.card-head {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 0;
  border: none;
  background: none;
  font-family: inherit;
  text-align: left;
  cursor: pointer;
}
.card-title {
  flex: 0 0 auto;
  font-size: 15px;
  font-weight: 600;
  color: var(--ink);
}
.card-sum {
  flex: 1;
  min-width: 0;
  font-size: 12px;
  color: var(--faint);
  text-align: right;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.chev {
  flex: 0 0 18px;
  width: 18px;
  height: 18px;
  fill: none;
  stroke: #c0b1a1;
  stroke-width: 2;
  stroke-linecap: round;
  stroke-linejoin: round;
  transition: transform 0.2s ease, stroke 0.2s ease;
}
.chev.up {
  transform: rotate(180deg);
  stroke: #8a7460;
}
.card-body {
  display: grid;
  gap: 10px;
  padding-top: 12px;
  border-top: 1px solid #f6efe7;
  margin-top: 4px;
}
.card:not(.open) {
  padding: 14px 16px;
}
.sub {
  margin: 4px 0 0;
  font-size: 13px;
  color: #8a7b6c;
}
.row {
  display: flex;
  align-items: center;
  gap: 10px;
  min-height: 34px;
}
.row.link {
  text-decoration: none;
  color: inherit;
}
.row.link .value {
  color: var(--accent);
}
.label {
  flex: 0 0 108px;
  font-size: 13px;
  color: #8a7b6c;
}
.value {
  font-size: 14px;
  color: var(--ink);
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
}
.field {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 1;
  min-width: 0;
}
.grow {
  flex: 1;
  min-width: 0;
}
input {
  flex: 1;
  min-width: 0;
  padding: 8px 10px;
  border: 1px solid #eee4d8;
  border-radius: 10px;
  background: var(--paper);
  font-size: 14px;
  color: var(--ink);
  font-family: inherit;
}
input:focus {
  outline: none;
  border-color: #d8c3aa;
  background: var(--surface);
}
.inline {
  flex: 0 1 220px;
}
.mini {
  padding: 7px 12px;
  border: 1px solid var(--line);
  border-radius: 999px;
  background: var(--surface);
  color: var(--muted);
  font-size: 13px;
  cursor: pointer;
  white-space: nowrap;
  font-family: inherit;
}
.mini:hover:not(:disabled) {
  border-color: #d8c3aa;
  color: var(--ink);
}
.mini:disabled {
  opacity: 0.5;
  cursor: default;
}
.mini.plain {
  border-color: transparent;
  background: #f7f1e9;
}
.hint {
  margin: -2px 0 2px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--faint);
}
.error {
  margin: 0;
  color: #c0392b;
  font-size: 13px;
}
.divider {
  height: 1px;
  margin: 6px 0;
  background: var(--soft);
}
.avatar-row {
  align-items: center;
}
.avatar {
  width: 56px;
  height: 56px;
  flex: 0 0 56px;
  display: grid;
  place-items: center;
  padding: 0;
  border: none;
  border-radius: 50%;
  background: #f3e3d1;
  color: #8a6a4a;
  font-size: 20px;
  cursor: pointer;
  overflow: hidden;
}
.avatar img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}
.avatar-actions {
  display: flex;
  gap: 8px;
}
.file {
  display: none;
}
.seg {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.swatches {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.swatch {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px 4px 4px;
  border: 1px solid var(--line);
  border-radius: 999px;
  background: var(--surface);
  color: var(--muted);
  font-size: 12.5px;
  font-family: inherit;
  cursor: pointer;
}
.swatch i {
  width: 18px;
  height: 18px;
  border-radius: 50%;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 1px solid var(--line);
  box-shadow: inset 0 0 0 1px rgba(0, 0, 0, 0.04);
}
.swatch i b {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  display: block;
}
.swatch.on {
  border-color: var(--muted);
  color: var(--ink);
}
.seg button {
  padding: 6px 12px;
  border: 1px solid var(--line);
  border-radius: 999px;
  background: var(--surface);
  color: var(--muted);
  font-size: 13px;
  cursor: pointer;
  font-family: inherit;
}
.seg button.on {
  background: var(--accent, var(--ink));
  border-color: var(--accent, var(--ink));
  color: var(--on-accent);
}
.time-seg {
  align-items: center;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: 999px;
  padding: 2px 8px;
  gap: 2px;
}
.time-seg select {
  border: none;
  background: transparent;
  color: var(--ink);
  font-size: 14px;
  font-variant-numeric: tabular-nums;
  padding: 4px 2px;
  cursor: pointer;
  font-family: inherit;
  outline: none;
  appearance: none;
  text-align: center;
}
.time-seg .colon {
  color: var(--faint);
  font-size: 14px;
  padding-bottom: 2px;
}
.switch {
  position: relative;
  width: 46px;
  height: 26px;
  flex: 0 0 46px;
  border: none;
  border-radius: 999px;
  background: #e8ded2;
  cursor: pointer;
  transition: background 0.18s;
}
.switch i {
  position: absolute;
  top: 3px;
  left: 3px;
  width: 20px;
  height: 20px;
  border-radius: 50%;
  background: var(--surface);
  box-shadow: 0 1px 2px rgba(61, 44, 30, 0.2);
  transition: transform 0.18s;
}
.switch.on {
  background: var(--accent, var(--ink));
}
.switch.on i {
  transform: translateX(20px);
}
.grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 8px;
}
.stat {
  display: grid;
  gap: 2px;
  padding: 10px;
  border-radius: 12px;
  background: #fdf7f0;
  text-align: center;
}
.stat b {
  font-size: 17px;
  font-weight: 600;
  color: var(--ink);
}
.stat span {
  font-size: 11px;
  color: var(--faint);
}

/* 报告统计：四类各一格，次数与 token 上下排 */
.kinds {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 8px;
  margin: 2px 0 4px;
}
.kind {
  display: grid;
  gap: 1px;
  padding: 9px 8px;
  border-radius: 12px;
  background: #fdf7f0;
  text-align: center;
}
.kind b {
  font-size: 12px;
  font-weight: 600;
  color: var(--muted);
}
.kind span {
  font-size: 14px;
  font-weight: 600;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
.kind em {
  font-size: 10.5px;
  font-style: normal;
  color: var(--faint);
  font-variant-numeric: tabular-nums;
}

@media (max-width: 760px) {
  .page-head {
    padding: 14px 12px 4px;
  }
  .body {
    padding: 8px 12px 0;
  }
  .card {
    padding: 14px;
  }
  .label {
    flex-basis: 92px;
  }
  .grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .row {
    flex-wrap: wrap;
  }
}

/* 更新记录浮层 */
.sheet {
  position: fixed;
  inset: 0;
  z-index: 60;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  background: rgba(40, 28, 18, 0.42);
  backdrop-filter: blur(2px);
}
.sheet-card {
  width: min(560px, 100%);
  max-height: 80vh;
  overflow-y: auto;
  background: var(--surface);
  border-radius: 16px;
  box-shadow: 0 24px 60px rgba(56, 38, 22, 0.24);
  padding: 18px 20px 20px;
}
.sheet-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}
.sheet-head b {
  font-size: 15px;
}
.releases {
  list-style: none;
  margin: 0;
  padding: 0;
}
.releases > li {
  padding: 12px 0;
  border-top: 1px solid #f2e9dd;
}
.releases > li:first-child {
  border-top: 0;
  padding-top: 4px;
}
.rel-line {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin: 0 0 6px;
}
.rel-line b {
  font-size: 14px;
}
.rel-line span {
  font-size: 12px;
  color: var(--faint);
}
.releases ul {
  margin: 0;
  padding-left: 18px;
  font-size: 13px;
  line-height: 1.7;
  color: #5c4a38;
}
.releases-more {
  display: flex;
  justify-content: center;
  padding-top: 6px;
}
.jump-links { display: flex; flex-wrap: wrap; gap: 6px; margin-bottom: 12px; }
</style>
