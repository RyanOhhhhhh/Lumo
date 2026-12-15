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
import { computed, ref, watch } from 'vue'
import {
  adminApi,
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

// 导入只能使用刚统计过的路径，换路径后重新确认。
watch([dbPath, mediaDir], () => {
  summary.value = null
  confirmText.value = ''
  force.value = false
  result.value = null
  notice.value = ''
})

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

/** 切换来源时一并更新照片目录，避免沿用上一份快照的路径。 */
function pickFile(file: RestoreSnapshot) {
  if (!file || typeof file.path !== 'string' || !file.path) return
  dbPath.value = file.path
  mediaDir.value = file.media_dir || ''
}

async function loadSources() {
  try {
    sources.value = await adminApi.restoreSources()
  } catch (err) {
    // 没配 RESTORE_DIRS 时这里也会失败，不打扰用户，手填路径即可
    sources.value = null
    void err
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
    const db = dbPath.value.trim()
    const media = mediaDir.value.trim()
    const scanned = await adminApi.restoreScan(db, media)
    if (db !== dbPath.value.trim() || media !== mediaDir.value.trim()) return
    summary.value = scanned
    notice.value = `统计完成：${summary.value.counts.entries} 条记录、${summary.value.counts.media} 张照片（用时 ${summary.value.elapsed_ms}ms）`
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
      ? `将用快照中的 ${total} 条记录替换当前库的记录、照片关联和报告，账号保留。确定继续？`
      : `合并模式：把备份里的 ${total} 条记录并进当前后端（重复的会跳过）。确定？`
  if (!window.confirm(tip)) return

  importing.value = true
  error.value = ''
  notice.value = ''
  try {
    result.value = await adminApi.restoreImport({
      session_id: summary.value.session_id,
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
</script>

<template>
  <header class="adm-head">
    <div>
      <h1>备份恢复</h1>
      <p>
        从备份（数据库快照 + 照片文件夹）恢复数据。先「扫描」统计出备份里有多少条记录、多少张照片，
        确认无误再导入；整个过程对当前库是只读的，点了导入才会写。
      </p>
    </div>
    <button class="adm-btn" type="button" :disabled="scanning || importing" @click="scan">
      {{ scanning ? '读取中…' : '扫描 / 统计' }}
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
          :disabled="importing"
          type="text"
          spellcheck="false"
          placeholder="/home/lumo/nas/.../留光/数据库/liuguang-2026-12-10.db"
        />
      </label>
      <label class="rst-row">
        <span>照片文件夹</span>
        <input
          v-model="mediaDir"
          :disabled="importing"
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
        :disabled="importing"
        :title="`${file.path}（${Math.round(file.bytes / 1024)} KB）`"
        @click="pickFile(file)"
      >
        {{ file.local_snapshot ? '本机 · ' : '' }}{{ file.name }}
      </button>
    </div>
    <p v-else-if="sources" class="rst-hint">
      没在 <code>RESTORE_DIRS</code> 里扫到快照；直接手填路径也行。
    </p>
    <p v-if="sources?.files.some(f => f.local_snapshot && f.path === dbPath)" class="rst-hint">
      这是同步到 NAS 前留在本机的数据库快照，照片取自当前媒体目录。已从本机删除的原图需要从 NAS 或回收站找回。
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
        <span>用备份替换当前记录、照片关联和报告，保留账号。只适合重装后恢复。</span>
      </label>
    </div>

    <template v-if="mode === 'replace'">
      <p class="rst-warn">
        替换会覆盖当前库，请先备份。使用当前照片目录时保留原文件。
        从独立目录恢复时，照片全部导入且数据库提交成功后才清理旧照片。
        缺图仍会跳过，保留旧文件不代表能从新库找回旧记录。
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

  .rst-stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
