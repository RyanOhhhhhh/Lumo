<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import qrcode from 'qrcode-generator'

/**
 * 下载页：给「还没装 App 的人」一个能看清楚的落地页。
 * 安装包地址固定（发版时覆盖服务器上同名文件），版本/大小/日期都在打开时现读，
 * 不写死在页面里——否则每次出包都得改前端再发一次版。
 */
const APK_URL = '/download/liuguang-latest.apk'

/** 版本号读服务器上的 版本记录.txt（publish-apk.mjs 每次出包追加一行）；读不到才用这个兜底 */
const FALLBACK_APP_VERSION = '0.1.0'
/** 和 publish-apk.mjs 写进 版本记录.txt 的目录/格式对应；文件不在时静默跳过 */
const VERSION_LOG = `/download/${encodeURIComponent('版本记录.txt')}`

const inApp = computed(
  () => (window as unknown as { Capacitor?: { isNativePlatform?: () => boolean } }).Capacitor?.isNativePlatform?.() === true,
)

const version = ref(FALLBACK_APP_VERSION)
const size = ref('')
const updated = ref('')
const qrSvg = ref('')

const metaParts = computed(() => [`App v${version.value}`, size.value, updated.value && `更新于 ${updated.value}`].filter(Boolean))

function pad2(n: number) {
  return String(n).padStart(2, '0')
}

async function loadReleaseInfo() {
  // 大小与上传时间直接从安装包响应头取，服务器上换了包就自动变
  try {
    const res = await fetch(APK_URL, { method: 'HEAD', cache: 'no-store' })
    if (res.ok) {
      const bytes = Number(res.headers.get('content-length') || 0)
      if (bytes > 0) size.value = `${(bytes / 1024 / 1024).toFixed(1)} MB`
      const lastModified = res.headers.get('last-modified')
      const date = lastModified ? new Date(lastModified) : null
      if (date && !Number.isNaN(date.getTime())) {
        updated.value = `${date.getFullYear()}/${pad2(date.getMonth() + 1)}/${pad2(date.getDate())}`
      }
    }
  } catch {
    // 本地 dev 没有这个静态文件；线上偶发失败也不该让整页空着，留空即可
  }

  // App 版本独立于项目版本，只认 版本记录.txt（最后一行就是最新一次出包）
  try {
    const res = await fetch(VERSION_LOG, { cache: 'no-store' })
    if (res.ok) {
      const lines = (await res.text())
        .trim()
        .split(/\r?\n/)
        .reverse()
      for (const line of lines) {
        const found = /App\s+v?([0-9][0-9A-Za-z.+-]*)/.exec(line)
        if (found) {
          version.value = found[1]
          break
        }
      }
    }
  } catch {
    // 同上看不到就保留兜底版本号
  }

  buildQr()
}

/** 电脑上打开时给一枚二维码，手机上扫码直接进这一页；手机自己打开就不画了 */
function buildQr() {
  const finePointer = window.matchMedia?.('(pointer: fine)').matches ?? false
  const wide = window.matchMedia?.('(min-width: 720px)').matches ?? false
  if (!finePointer || !wide) return

  const qr = qrcode(0, 'M')
  qr.addData(`${window.location.origin}/download`)
  qr.make()
  const count = qr.getModuleCount()
  const margin = 3
  const span = count + margin * 2
  let path = ''
  for (let row = 0; row < count; row++) {
    for (let col = 0; col < count; col++) {
      if (qr.isDark(row, col)) path += `M${col + margin} ${row + margin}h1v1h-1z`
    }
  }
  // 二维码必须深色码点 + 白底才扫得动，所以这里不跟主题走
  qrSvg.value =
    `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${span} ${span}" role="img" aria-label="下载页二维码">` +
    `<rect width="${span}" height="${span}" fill="#ffffff"/>` +
    `<path d="${path}" fill="#2c2018"/></svg>`
}

onMounted(loadReleaseInfo)
</script>

<template>
  <div class="dl-page">
    <main class="dl-card">
      <header class="head">
        <div class="brand-line">
          <img src="/mark.svg" alt="" width="44" height="44" />
          <h1 class="brand">留光</h1>
          <span class="tag">安卓版</span>
        </div>
        <p class="slogan">把日子留下来</p>
      </header>

      <p class="lead">
        在手机上随手记下此刻——照片和文字都留在自己家里。
        <br class="br-wide" />和网页版同一个账号、同一份数据。
      </p>

      <template v-if="inApp">
        <p class="inapp">你已经在留光 App 里了，不用再下载。</p>
        <router-link class="dl-btn" :to="{ name: 'timeline' }">打开时间轴</router-link>
      </template>

      <template v-else>
        <section class="dl-box">
          <p class="meta">
            <span v-for="part in metaParts" :key="part">{{ part }}</span>
          </p>
          <a class="dl-btn" :href="APK_URL" download>
            <span class="dl-icon" aria-hidden="true">↓</span>
            <span>下载安装包</span>
          </a>
          <p class="dl-note">测试版 · 支持 Android 7.0 及以上</p>
        </section>

        <section class="steps">
          <h2>怎么装</h2>
          <ol>
            <li>点上面的按钮，把安装包下载到手机</li>
            <li>打开下载好的文件；系统问「是否允许安装未知应用」时允许一次</li>
            <li>用留光的账号密码登录，看到的就是网页版里那些记录</li>
          </ol>
        </section>

        <section v-if="qrSvg" class="qr-box">
          <div class="qr" v-html="qrSvg"></div>
          <div class="qr-text">
            <strong>手机扫码</strong>
            <span>在手机上打开这一页，再点「下载安装包」</span>
          </div>
        </section>
      </template>

      <p class="privacy">照片存在你自己家的 NAS 上，只有你能看到。iPhone 暂不支持。</p>

      <p class="foot">
        <router-link :to="{ name: 'login' }">返回网页版 →</router-link>
      </p>
    </main>
  </div>
</template>

<style scoped>
.dl-page {
  /* 裸页（不套 App 外壳）：用扣掉安全区后的高度，App 里不会顶到状态栏 */
  min-height: var(--app-h, 100dvh);
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 28px 18px;
  /* 和登录页同一套纸色 + 强调色晕染，换主题时整页跟着换 */
  background: radial-gradient(
      1000px 520px at 15% -10%,
      color-mix(in srgb, var(--accent, #3d2c1e) 12%, var(--paper, #fdfbf8)) 0%,
      transparent 60%
    ),
    radial-gradient(
      760px 440px at 105% 8%,
      color-mix(in srgb, var(--accent, #3d2c1e) 8%, var(--paper, #fdfbf8)) 0%,
      transparent 55%
    ),
    var(--paper, #fdfbf8);
}
.dl-card {
  width: 100%;
  max-width: 560px;
  padding: 34px 34px 24px;
  border-radius: 24px;
  background: var(--surface, #fff);
  background: color-mix(in srgb, var(--surface, #fff) 90%, transparent);
  border: 1px solid color-mix(in srgb, var(--line, #eadfd2) 70%, transparent);
  box-shadow: 0 24px 60px rgba(60, 40, 20, 0.12);
  backdrop-filter: blur(8px);
}
.head {
  text-align: center;
}
.brand-line {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
}
.brand {
  margin: 0;
  font-size: 38px;
  font-weight: 600;
  letter-spacing: 7px;
  color: var(--ink);
}
.tag {
  padding: 2px 9px;
  border-radius: 999px;
  border: 1px solid var(--line);
  color: var(--faint);
  font-size: 11px;
  letter-spacing: 1px;
}
.slogan {
  margin: 6px 0 0;
  color: #9a8a7b;
  font-size: 13px;
  letter-spacing: 1px;
}
.lead {
  margin: 22px 0 20px;
  color: var(--muted);
  font-size: 14px;
  line-height: 1.8;
  text-align: center;
}

.dl-box {
  padding: 18px 18px 14px;
  border-radius: 18px;
  background: var(--soft);
  background: color-mix(in srgb, var(--soft, #f7f1e7) 80%, transparent);
  border: 1px solid color-mix(in srgb, var(--line, #eadfd2) 65%, transparent);
}
.meta {
  display: flex;
  justify-content: center;
  flex-wrap: wrap;
  gap: 4px 14px;
  margin: 0 0 12px;
  color: var(--faint);
  font-size: 12px;
  letter-spacing: 0.2px;
}
.dl-btn {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 14px 18px;
  border-radius: 14px;
  background: var(--accent, #3d2c1e);
  color: var(--on-accent, #fff7ee);
  font-size: 16px;
  font-weight: 600;
  letter-spacing: 1px;
  box-shadow: 0 8px 20px rgba(61, 44, 30, 0.18);
  transition: transform 0.15s, box-shadow 0.15s, opacity 0.15s;
}
.dl-btn:hover {
  transform: translateY(-1px);
  box-shadow: 0 12px 26px rgba(61, 44, 30, 0.22);
}
.dl-icon {
  font-size: 17px;
  line-height: 1;
}
.dl-note {
  margin: 10px 0 0;
  text-align: center;
  color: var(--faint);
  font-size: 12px;
}

.steps {
  margin-top: 22px;
}
.steps h2 {
  margin: 0 0 10px;
  color: var(--muted);
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 2px;
}
.steps ol {
  margin: 0;
  padding: 0;
  list-style: none;
  counter-reset: step;
  display: grid;
  gap: 9px;
}
.steps li {
  counter-increment: step;
  display: grid;
  grid-template-columns: 22px 1fr;
  gap: 10px;
  align-items: start;
  color: var(--muted);
  font-size: 13px;
  line-height: 1.7;
}
.steps li::before {
  content: counter(step);
  display: grid;
  place-items: center;
  width: 22px;
  height: 22px;
  margin-top: 1px;
  border-radius: 50%;
  border: 1px solid var(--line);
  color: var(--faint);
  font-size: 11px;
}

.qr-box {
  display: flex;
  align-items: center;
  gap: 16px;
  margin-top: 20px;
  padding: 14px 16px;
  border: 1px dashed var(--line);
  border-radius: 16px;
}
.qr {
  flex: none;
  width: 96px;
  height: 96px;
  padding: 6px;
  border-radius: 10px;
  background: #fff;
}
.qr :deep(svg) {
  display: block;
  width: 100%;
  height: 100%;
}
.qr-text {
  display: grid;
  gap: 4px;
}
.qr-text strong {
  color: var(--ink);
  font-size: 13px;
  font-weight: 600;
}
.qr-text span {
  color: var(--faint);
  font-size: 12px;
  line-height: 1.6;
}

.inapp {
  margin: 0 0 14px;
  padding: 12px 14px;
  border-radius: 12px;
  background: var(--accent-soft);
  color: var(--muted);
  font-size: 13px;
  text-align: center;
}

.privacy {
  margin: 22px 0 0;
  color: var(--faint);
  font-size: 12px;
  line-height: 1.7;
  text-align: center;
}
.foot {
  margin: 16px 0 0;
  padding-top: 14px;
  border-top: 1px dashed var(--line);
  text-align: center;
  font-size: 12px;
}
.foot a {
  color: var(--faint);
  letter-spacing: 0.5px;
}
.foot a:hover {
  color: var(--muted);
}

.br-wide {
  display: none;
}
@media (min-width: 560px) {
  .br-wide {
    display: inline;
  }
}
@media (max-width: 480px) {
  .dl-card {
    padding: 26px 20px 20px;
    border-radius: 20px;
  }
  .brand {
    font-size: 32px;
  }
  .lead {
    margin-top: 18px;
  }
}
</style>
