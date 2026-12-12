<script setup lang="ts">
/**
 * 备份恢复（灾备用，不是日常功能）。
 *
 * 场景：服务器崩了/重装，当前库是空的或旧的，但 NAS 上有备份的
 * `liuguang-*.db` + 照片文件夹。这里输入两个路径 → 先「复现」看一遍
 * （谁的数据、多少条、照片齐不齐、抽 12 条预览）→ 再决定导入。
 *
 * 安全边界都在后端：快照库只读打开、照片重新生成三份、合并去重、
 * 替换模式要输入「全部替换」且非空库要额外勾 force。
 */
import { computed, onBeforeUnmount, ref } from 'vue'
import {
  adminApi,
  adminPreviewBlob,
  formatBytes,
  type RestoreImportResult,
  type RestoreSnapshot,
  type RestoreSources,
  type RestoreSummary
} from '../../admin'

const sources = ref<RestoreSources | null>(null)
const dbPath = ref('')
const mediaDir = ref('')
const summary = ref<RestoreSummary | null>(null)
const result = ref<RestoreImportResult | null>(null)
const mode = ref<'merge' | 'replace'>('merge')
const confirmText = ref('')
const force = ref(false)
const scanning = ref(false)
const importing = ref(false)
const error = ref('')
const notice = ref('')

// 预览图：id -> blob URL；卸载时统一 revoke，避免泄漏
const thumbs = ref<Record<number, string>>({})

const canImport = computed(() => {
  if (!summary.value) return false
  if (mode.value === 'merge') return true
  return confirmText.value.trim() === '全部替换' && force.value
})

const dbSize = computed(() => {
  const path = typeof dbPath.value === 'string' ? dbPath.value.trim() : ''
  if (!path) return ''
  return path
})

/** 从库路径猜照片目录：`…/留光/数据库/x.db` → `…/留光/照片` */
function guessMediaDir(db: string) {
  const dir = db.replace(/[\\/][^\\/]+$/, '')
  const parent = dir.replace(/[\\/][^\\/]+$/, '')
  if (!parent) return dir
  const guess = `${parent}/照片`
  const roots = sources.value?.roots ?? []
  const sameDir = `${dir}/media`
  if (roots.includes(sameDir)) return sameDir
  return guess
}

function pickFile(file: RestoreSnapshot) {
  if (!file || typeof file.path !== 'string' || !file.path) return
  dbPath.value = file.path
  if (!mediaDir.value.trim()) mediaDir.value = file.media_dir || guessMediaDir(file.path)
}

async function loadSources() {
  try {
    sources.value = await adminApi.restoreSources()
    const first = sources.value.files[0]
    if (first && !dbPath.value.trim()) pickFile(first)
  } catch (err) {
    // 没配 RESTORE_DIRS 时这里也会失败，不打扰用户，手填路径即可
    sources.value = null
    void err
  }
}

function clearThumbs() {
  for (const url of Object.values(thumbs.value)) URL.revokeObjectURL(url)
  thumbs.value = {}
}

async function fillThumbs() {
  const rows = summary.value?.preview ?? []
  const session = summary.value?.session_id
  if (!session) return
  for (const row of rows) {
    const first = row.media.find((m) => m.exists)
    if (!first) continue
    try {
      thumbs.value[row.id] = await adminPreviewBlob(session, first.id)
    } catch {
      /* 单张预览失败不影响整体 */
    }
  }
}

async function scan() {
  error.value = ''
  notice.value = ''
  result.value = null
  if (!dbPath.value.trim() || !mediaDir.value.trim()) {
    error.value = '数据库路径和照片文件夹都要填'
    return
  }
  scanning.value = true
  try {
    summary.value = await adminApi.restoreScan(dbPath.value.trim(), mediaDir.value.trim())
    clearThumbs()
    notice.value = `读取完成：${summary.value.counts.entries} 条记录、${summary.value.counts.media} 张照片（用时 ${summary.value.elapsed_ms}ms）`
    await fillThumbs()
  } catch (err) {
    summary.value = null
    error.value = err instanceof Error ? err.message : '读取失败'
  } finally {
    scanning.value = false
  }
}

async function runImport() {
  if (!summary.value || !canImport.value) return
  const total = summary.value.counts.entries
  const tip =
    mode.value === 'replace'
      ? `替换模式：当前后端所有记录、照片、报告都会被清掉（账号保留），换成备份里的 ${total} 条。确定？`
      : `合并模式：把备份里的 ${total} 条记录并进当前后端（重复的会跳过）。确定？`
  if (!window.confirm(tip)) return

  importing.value = true
  error.value = ''
  notice.value = ''
  try {
    result.value = await adminApi.restoreImport({
      db_path: dbPath.value.trim(),
      media_dir: mediaDir.value.trim(),
      mode: mode.value,
      force: mode.value === 'replace' ? force.value : undefined,
      confirm: mode.value === 'replace' ? confirmText.value.trim() : undefined
    })
    notice.value = '导入完成'
  } catch (err) {
    error.value = err instanceof Error ? err.message : '导入失败'
  } finally {
    importing.value = false
  }
}

function dayText(iso: string | null) {
  if (!iso) return '—'
  return iso.slice(0, 10)
}

loadSources()
onBeforeUnmount(clearThumbs)
</script>

<template>
  <header class="adm-head">
    <div>
      <h1>备份恢复</h1>
      <p>
        从 NAS 上的备份（数据库快照 + 照片文件夹）恢复数据。先「复现」看一眼，
        确认无误再导入；整个过程对当前库是只读的，点了导入才会写。
      </p>
    </div>
    <button class="adm-btn" type="button" :disabled="scanning" @click="scan">
      {{ scanning ? '读取中…' : '复现 / 扫描' }}
    </button>
  </header>

  <p v-if="error" class="adm-error">{{ error }}</p>
  <p v-if="notice" class="adm-note" style="border: 0; padding: 0 0 12px">{{ notice }}</p>

  <div class="adm-panel">
    <div class="adm-panel-head">
      <span>① 备份在哪</span>
      <span style="font-size: 12px; color: var(--faint)">
        路径是<b>服务器上</b>的绝对路径，不是浏览器的
      </span>
    </div>

    <div class="rst-form">
      <label class="rst-row">
        <span>数据库快照</span>
        <input
          v-model="dbPath"
          type="text"
          spellcheck="false"
          placeholder="/home/lumo/nas/.../留光/数据库/liuguang-2026-12-10.db"
        />
      </label>
      <label class="rst-row">
        <span>照片文件夹</span>
        <input
          v-model="mediaDir"
          type="text"
          spellcheck="false"
          placeholder="/home/lumo/nas/.../留光/照片"
        />
      </label>
    </div>

    <p v-if="dbSize" class="rst-hint">
      当前在用的库：<code>{{ sources?.current_db }}</code>；媒体目录：<code>{{ sources?.current_media }}</code>
    </p>

    <div v-if="sources?.files.length" class="rst-suggest">
      <span>服务端扫到的快照：</span>
      <button
        v-for="file in sources.files"
        :key="file.path"
        type="button"
        class="rst-chip"
        :title="`${file.path}（${Math.round(file.bytes / 1024)} KB）`"
        @click="pickFile(file)"
      >
        {{ file.name }}
      </button>
    </div>
    <p v-else-if="sources" class="rst-hint">
      没在 <code>RESTORE_DIRS</code> 里扫到快照；直接手填路径也行。
    </p>
  </div>

  <div v-if="summary" class="adm-panel">
    <div class="adm-panel-head">
      <span>② 备份里有什么</span>
      <span style="font-size: 12px; color: var(--faint)">用时 {{ summary.elapsed_ms }}ms</span>
    </div>

    <div class="rst-stats">
      <div><b>{{ summary.counts.users }}</b><span>个用户</span></div>
      <div><b>{{ summary.counts.entries }}</b><span>条记录</span></div>
      <div><b>{{ summary.counts.media }}</b><span>张照片记录</span></div>
      <div><b>{{ summary.counts.reports }}</b><span>份报告</span></div>
      <div :class="{ warn: summary.media_files.missing > 0 }">
        <b>{{ summary.media_files.found }}</b><span>张图在文件夹里</span>
      </div>
      <div v-if="summary.media_files.missing > 0" class="warn">
        <b>{{ summary.media_files.missing }}</b><span>张缺原图（只导入记录）</span>
      </div>
    </div>

    <table class="adm-table">
      <thead>
        <tr>
          <th>用户</th>
          <th>记录数</th>
          <th>最早</th>
          <th>最近</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="user in summary.users" :key="user.id">
          <td>{{ user.nickname }} <span class="rst-dim">@{{ user.username }}</span></td>
          <td>{{ user.entry_count }}</td>
          <td>{{ dayText(user.first_at) }}</td>
          <td>{{ dayText(user.last_at) }}</td>
        </tr>
      </tbody>
    </table>

    <div class="rst-preview">
      <figure v-for="row in summary.preview" :key="row.id">
        <img v-if="thumbs[row.id]" :src="thumbs[row.id]" alt="" />
        <div v-else class="rst-noimg">{{ row.media.length ? '无原图' : '纯文字' }}</div>
        <figcaption>
          <em>{{ dayText(row.happened_at) }}</em>
          <span>{{ row.content || '（只有图）' }}</span>
        </figcaption>
      </figure>
    </div>
    <p class="rst-hint">只抽前 {{ summary.preview.length }} 条看，导入的是全部。</p>
  </div>

  <div v-if="summary" class="adm-panel">
    <div class="adm-panel-head">
      <span>③ 要不要导入当前后端</span>
      <span style="font-size: 12px; color: var(--faint)">导入前建议先备份当前库</span>
    </div>

    <div class="rst-modes">
      <label :class="{ on: mode === 'merge' }">
        <input v-model="mode" type="radio" value="merge" />
        <b>合并</b>
        <span>并进现有数据，重复的（同一用户、同一时间、同一内容）跳过。适合换机器、补数据。</span>
      </label>
      <label :class="{ on: mode === 'replace' }">
        <input v-model="mode" type="radio" value="replace" />
        <b>替换</b>
        <span>清空当前所有记录/照片/报告（账号保留），换成备份里的。只适合重装后恢复。</span>
      </label>
    </div>

    <template v-if="mode === 'replace'">
      <p class="rst-warn">
        替换会删掉现在库里的 {{ summary.counts.entries }} 条以外的全部内容，且不可撤销。
        确认请在下面输入 <b>全部替换</b>。
      </p>
      <div class="rst-form">
        <label class="rst-row">
          <span>确认文字</span>
          <input v-model="confirmText" type="text" placeholder="全部替换" spellcheck="false" />
        </label>
      </div>
      <label class="rst-force">
        <input v-model="force" type="checkbox" />
        当前库不是空的，我确认要覆盖
      </label>
    </template>

    <div class="rst-actions">
      <button class="adm-btn" type="button" :disabled="!canImport || importing" @click="runImport">
        {{ importing ? '导入中…（照片多会慢）' : mode === 'merge' ? '合并导入' : '替换导入' }}
      </button>
    </div>

    <div v-if="result" class="rst-result">
      <p>
        完成：新建用户 {{ result.created_users }}，并入已有用户 {{ result.merged_users }}，
        导入记录 {{ result.imported_entries }}（跳过 {{ result.skipped_entries }}），
        写入照片 {{ result.copied_media }} 张<template v-if="result.missing_media">
          ，缺原图 {{ result.missing_media }} 张</template
        >，报告 {{ result.imported_reports }} 份。用时 {{ result.elapsed_ms }}ms。
      </p>
      <p v-if="result.failed_media.length" class="rst-warn">
        {{ result.failed_media.length }} 张图处理失败：{{ result.failed_media.join('、') }}
      </p>
    </div>
  </div>
</template>

<style scoped>
.rst-form {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 4px 0 8px;
}

.rst-row {
  display: flex;
  align-items: center;
  gap: 12px;
}

.rst-row > span {
  width: 96px;
  flex: none;
  font-size: 13px;
  color: var(--faint, #a2948a);
}

.rst-row input {
  flex: 1;
  min-width: 0;
  font: inherit;
  font-size: 13px;
  padding: 9px 12px;
  border-radius: 10px;
  border: 1px solid var(--line, #efe4d8);
  background: var(--surface, #fffdf9);
  color: inherit;
}

.rst-hint {
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--faint, #a2948a);
}

.rst-hint code {
  font-size: 11.5px;
  background: #f4ece2;
  padding: 1px 5px;
  border-radius: 5px;
  word-break: break-all;
}

.rst-suggest {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-top: 10px;
  font-size: 12px;
  color: var(--faint, #a2948a);
}

.rst-chip {
  font: inherit;
  font-size: 12px;
  padding: 4px 10px;
  border-radius: 999px;
  border: 1px solid var(--line, #efe4d8);
  background: #fff;
  cursor: pointer;
}

.rst-chip:hover {
  border-color: #c9a06a;
}

.rst-stats {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(120px, 1fr));
  gap: 10px;
  padding: 4px 0 12px;
}

.rst-stats > div {
  background: #fdf8f2;
  border-radius: 12px;
  padding: 10px 12px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.rst-stats b {
  font-size: 20px;
}

.rst-stats span {
  font-size: 12px;
  color: var(--faint, #a2948a);
}

.rst-stats .warn {
  background: #fdf0e6;
  color: #a4562a;
}

.rst-dim {
  color: var(--faint, #a2948a);
  font-size: 12px;
}

.rst-preview {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(132px, 1fr));
  gap: 10px;
  margin-top: 12px;
}

.rst-preview figure {
  margin: 0;
  border: 1px solid var(--line, #efe4d8);
  border-radius: 12px;
  overflow: hidden;
  background: #fff;
}

.rst-preview img,
.rst-noimg {
  display: block;
  width: 100%;
  aspect-ratio: 4 / 3;
  object-fit: cover;
  background: #f4ece2;
  color: var(--faint, #a2948a);
  font-size: 12px;
}

.rst-noimg {
  display: flex;
  align-items: center;
  justify-content: center;
}

.rst-preview figcaption {
  padding: 6px 8px 8px;
  font-size: 11.5px;
  line-height: 1.5;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.rst-preview figcaption em {
  font-style: normal;
  color: var(--faint, #a2948a);
}

.rst-preview figcaption span {
  overflow: hidden;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}

.rst-modes {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: 10px;
  padding: 4px 0 12px;
}

.rst-modes label {
  display: grid;
  grid-template-columns: auto 1fr;
  gap: 2px 8px;
  padding: 12px 14px;
  border: 1px solid var(--line, #efe4d8);
  border-radius: 12px;
  cursor: pointer;
  font-size: 12.5px;
  line-height: 1.6;
}

.rst-modes label.on {
  border-color: #c9a06a;
  background: #fdf8f2;
}

.rst-modes input {
  margin-top: 4px;
}

.rst-modes span {
  grid-column: 2;
  color: var(--faint, #a2948a);
}

.rst-warn {
  margin: 0 0 10px;
  font-size: 12.5px;
  color: #a4562a;
}

.rst-force {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
  padding-bottom: 10px;
}

.rst-actions {
  padding-top: 4px;
}

.rst-result p {
  margin: 12px 0 0;
  font-size: 13px;
  line-height: 1.7;
  background: #f4f8ef;
  border-radius: 10px;
  padding: 10px 12px;
}

@media (max-width: 560px) {
  .rst-row {
    flex-direction: column;
    align-items: stretch;
    gap: 4px;
  }

  .rst-row > span {
    width: auto;
  }

  .rst-preview {
    grid-template-columns: repeat(auto-fill, minmax(104px, 1fr));
    gap: 8px;
  }

  .rst-stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
