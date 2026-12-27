<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { adminApi, formatBytes, formatUptime, type AdminSystem, type AdminChecks } from '../../admin'

const data = ref<AdminSystem | null>(null)
const loading = ref(true)
const error = ref('')
const checks = ref<AdminChecks | null>(null)
const changing = ref(false)
const policyError = ref('')

function formatDate(stamp?: number | null) {
  return stamp ? new Date(stamp * 1000).toLocaleString('zh-CN', { hour12: false }) : '未确认'
}

async function changeRegistration() {
  if (changing.value || !checks.value || checks.value.registration_locked) return
  const enable = !checks.value.registration_open
  if (!window.confirm(enable ? '允许任何能访问网站的人自助注册？' : '关闭后仅管理员可创建账号，已有账号仍可登录。确定关闭？')) return
  changing.value = true
  policyError.value = ''
  try {
    const result = await adminApi.setRegistration(enable)
    checks.value.registration_open = result.enabled
  } catch (err) {
    policyError.value = err instanceof Error ? err.message : '修改失败'
  } finally {
    changing.value = false
  }
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    const [system, status] = await Promise.all([adminApi.system(), adminApi.checks()])
    data.value = system
    checks.value = status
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
      <p>检查备份、磁盘和证书，管理新账号注册。</p>
    </div>
    <button class="adm-btn" :disabled="changing || loading" type="button" @click="load">刷新</button>
  </header>

  <p v-if="error" class="adm-error">{{ error }}</p>
  <p v-else-if="loading" class="adm-empty">加载中…</p>

  <template v-else-if="data">
    <section v-if="checks?.runtime" class="adm-panel" style="margin-bottom: 16px">
      <h2>后端运行情况</h2>
      <p>自 {{ formatDate(checks.runtime.started) }} 启动以来 · 重启后重新计数</p>
      <dl class="adm-kv">
        <dt>请求总量</dt><dd>{{ checks.runtime.requests }} 次</dd>
        <dt>服务错误</dt><dd>{{ checks.runtime.failures }} 次</dd>
        <dt>耗时 ≥ 2 秒的请求</dt><dd>{{ checks.runtime.slow_requests }} 次</dd>
        <dt>数据库执行</dt><dd>{{ checks.runtime.queries }} 次</dd>
        <dt>耗时 ≥ 200 毫秒的查询</dt><dd>{{ checks.runtime.slow_queries }} 次</dd>
        <dt>数据库错误</dt><dd>{{ checks.runtime.db_errors }} 次</dd>
      </dl>
    </section>
    <section v-if="checks" class="adm-panel" style="margin-bottom: 16px">
      <div class="adm-panel-head">
        <span>主机巡检</span><span>{{ formatDate(checks.host?.checked_at) }}</span>
      </div>
      <p v-for="warning in checks.warnings" :key="warning" class="adm-error">{{ warning }}</p>
      <dl class="adm-kv">
        <dt>NAS 同步完成</dt><dd>{{ formatDate(checks.host?.last_sync) }}</dd>
        <dt>30 天回收脚本</dt><dd>{{ checks.host?.recycle_installed ? '已核对版本' : '未确认' }}</dd>
        <dt>HTTPS 证书到期</dt><dd>{{ formatDate(checks.host?.cert_end) }}</dd>
        <dt v-if="checks.host?.last_outage">最近入口异常</dt>
        <dd v-if="checks.host?.last_outage">{{ formatDate(checks.host.last_outage) }}</dd>
        <dt>数据盘可用</dt><dd>{{ formatBytes(checks.disk_free) }} / {{ formatBytes(checks.disk_total) }}</dd>
        <dt>自助注册</dt>
        <dd>
          {{ checks.registration_open ? '开放注册' : '仅管理员建号' }}
          <button v-if="!checks.registration_locked" type="button" class="adm-btn"
            :disabled="changing" @click="changeRegistration">
            {{ checks.registration_open ? '关闭注册' : '开放注册' }}
          </button>
          <span v-else>（由部署配置关闭）</span>
        </dd>
      </dl>
      <p v-if="policyError" class="adm-error">{{ policyError }}</p>
      <p class="adm-note">同步时间来自主机任务日志。恢复前请在「备份恢复」中扫描原图是否齐全。</p>
    </section>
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
