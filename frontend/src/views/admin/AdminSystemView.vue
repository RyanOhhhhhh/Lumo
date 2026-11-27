<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { adminApi, formatBytes, formatUptime, type AdminSystem } from '../../admin'

const data = ref<AdminSystem | null>(null)
const loading = ref(true)
const error = ref('')

async function load() {
  loading.value = true
  error.value = ''
  try {
    data.value = await adminApi.system()
  } catch (err) {
    error.value = err instanceof Error ? err.message : '加载失败'
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<template>
  <header class="adm-head">
    <div>
      <h1>系统</h1>
      <p>跑的是哪一版、库和图片占多大、各表多少行。</p>
    </div>
    <button class="adm-btn" type="button" @click="load">刷新</button>
  </header>

  <p v-if="error" class="adm-error">{{ error }}</p>
  <p v-else-if="loading" class="adm-empty">加载中…</p>

  <template v-else-if="data">
    <div class="adm-cards">
      <div class="adm-card">
        <b>{{ data.app_version }}</b>
        <span>后端版本</span>
      </div>
      <div class="adm-card">
        <b>{{ formatUptime(data.uptime_seconds) }}</b>
        <span>这次已运行</span>
      </div>
      <div class="adm-card">
        <b>{{ formatBytes(data.db_bytes) }}</b>
        <span>数据库文件</span>
      </div>
      <div class="adm-card">
        <b>{{ formatBytes(data.media_bytes) }}</b>
        <span>{{ data.media_files }} 个图片文件</span>
      </div>
    </div>

    <div class="adm-panel" style="margin-bottom: 16px">
      <div class="adm-panel-head"><span>运行环境</span></div>
      <dl class="adm-kv">
        <dt>Python</dt>
        <dd>{{ data.python }}</dd>
        <dt>系统</dt>
        <dd>{{ data.platform }}</dd>
        <dt>数据库</dt>
        <dd>{{ data.db_path }}</dd>
        <dt>图片目录</dt>
        <dd>{{ data.media_dir }}</dd>
        <dt>报告功能</dt>
        <dd>{{ data.report_enabled ? '已开启' : '已关闭' }} · 自动生成 {{ data.scheduler_enabled ? '已开启' : '已关闭' }}</dd>
        <dt>本次启动</dt>
        <dd>{{ data.started_at ? data.started_at.replace('T', ' ').slice(0, 19) + ' UTC' : '—' }}</dd>
      </dl>
    </div>

    <div class="adm-panel">
      <div class="adm-panel-head"><span>表行数</span><span>直接查的 COUNT(*)</span></div>
      <table class="adm-table">
        <thead>
          <tr><th>表</th><th>行数</th></tr>
        </thead>
        <tbody>
          <tr v-for="row in data.tables" :key="row.name">
            <td>{{ row.name }}</td>
            <td class="num">{{ row.rows.toLocaleString() }}</td>
          </tr>
        </tbody>
      </table>
      <p class="adm-note">
        后台只读不写库结构；真要改表结构还是走代码 + 重启（`db._ensure_columns` 会自动补列）。
      </p>
    </div>
  </template>
</template>
