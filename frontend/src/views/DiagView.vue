<script setup lang="ts">
import { onMounted, ref } from 'vue'

// 网络诊断页：给「App 里连不上、浏览器却正常」这类问题留一只眼睛。
// 只做只读探测，不改任何数据；结果可以一键复制发给开发者。
const TIMEOUT_MS = 12_000

type Status = 'pending' | 'ok' | 'fail' | 'timeout'
interface Probe {
  name: string
  hint: string
  status: Status
  ms: number
  detail: string
}

const env = ref<Array<[string, string]>>([])
const probes = ref<Probe[]>([])
const copied = ref(false)

const SERVER = (window as unknown as { __LUMO_SERVER__?: string }).__LUMO_SERVER__ || ''
// 服务器当前的 IPv6 地址（域名只有 AAAA 记录）。跳过 DNS 直连它，用来区分
// 「域名解析/SNI 被拦」和「IPv6 这条路本身不通」。
const SERVER_IPV6 = '240e:370:6d33:9bf0:e65e:37ff:feaf:69d2'

// 用 race 而不是只靠 abort：有些探测（如 XHR）abort 后 promise 不一定收尾，
// 那样后面的探测会被永久挂住，页面上就只剩「等待中…」。
function withTimeout<T>(task: (signal: AbortSignal) => Promise<T>): Promise<T> {
  const ctrl = new AbortController()
  let timer: number | undefined
  const timeout = new Promise<never>((_, reject) => {
    timer = window.setTimeout(() => {
      ctrl.abort()
      reject(Object.assign(new Error(`超过 ${TIMEOUT_MS / 1000} 秒没有回应`), { name: 'AbortError' }))
    }, TIMEOUT_MS)
  })
  return Promise.race([task(ctrl.signal), timeout]).finally(() => {
    if (timer !== undefined) clearTimeout(timer)
  }) as Promise<T>
}

function describeError(err: unknown): string {
  if (!err) return '未知错误'
  const e = err as { name?: string; message?: string }
  if (e.name === 'AbortError') return `超过 ${TIMEOUT_MS / 1000} 秒没有回应`
  return [e.name, e.message].filter(Boolean).join(': ')
}

async function readBody(res: Response): Promise<string> {
  try {
    const text = await res.text()
    return `${res.status} ${text.slice(0, 80).replace(/\s+/g, ' ')}`
  } catch {
    return `${res.status}（响应体读不出来）`
  }
}

async function runProbe(probe: Probe, task: (signal: AbortSignal) => Promise<string>) {
  const started = performance.now()
  try {
    probe.detail = await withTimeout(task)
    probe.status = 'ok'
  } catch (err) {
    const message = describeError(err)
    probe.status = message.startsWith('超过') ? 'timeout' : 'fail'
    probe.detail = message
  } finally {
    probe.ms = Math.round(performance.now() - started)
  }
}

function token(): string {
  try {
    return localStorage.getItem('liuguang.token') || ''
  } catch {
    return ''
  }
}

onMounted(async () => {
  const nav = navigator as Navigator & { connection?: { effectiveType?: string; type?: string } }
  const cap = (window as unknown as { Capacitor?: { getPlatform?: () => string; Plugins?: Record<string, unknown> } }).Capacitor

  env.value = [
    ['页面 origin', location.origin],
    ['服务器地址', SERVER || '（未注入，走相对路径）'],
    ['CapacitorWebFetch', typeof (window as unknown as { CapacitorWebFetch?: unknown }).CapacitorWebFetch],
    ['注入的 fetch 是否被换过', String(window.fetch.name || '(anonymous)')],
    ['平台', cap?.getPlatform ? cap.getPlatform() : 'web'],
    ['插件', cap?.Plugins ? Object.keys(cap.Plugins).join(', ') || '（空）' : '（没有 Capacitor）'],
    ['网络', navigator.onLine ? '在线' : '离线'],
    ['网络类型', nav.connection?.effectiveType || nav.connection?.type || '未知'],
    ['UA', navigator.userAgent.slice(0, 96)]
  ]

  const list: Probe[] = [
    {
      name: '相对路径 /api/health',
      hint: 'App 里真实走的那条：壳改写地址 + WebView 栈',
      status: 'pending',
      ms: 0,
      detail: '等待中…'
    },
    {
      name: '绝对地址 /api/health',
      hint: '绕过壳的改写，直接请求服务器',
      status: 'pending',
      ms: 0,
      detail: '等待中…'
    },
    {
      name: 'CapacitorWebFetch 直连',
      hint: 'WebView 自己的网络栈（和手机浏览器同一条）',
      status: 'pending',
      ms: 0,
      detail: '等待中…'
    },
    {
      name: 'XMLHttpRequest 直连',
      hint: '老接口走的那条路，看看有没有差别',
      status: 'pending',
      ms: 0,
      detail: '等待中…'
    },
    {
      name: '带鉴权取记录（大响应）',
      hint: '时间轴/图库真正要的那份 JSON',
      status: 'pending',
      ms: 0,
      detail: '等待中…'
    },
    {
      name: '强制 CORS 预检',
      hint: '带一个自定义头，逼浏览器先发 OPTIONS',
      status: 'pending',
      ms: 0,
      detail: '等待中…'
    },
    {
      name: '静态文件 HEAD',
      hint: '不经过后端的下载目录',
      status: 'pending',
      ms: 0,
      detail: '等待中…'
    },
    {
      name: 'no-cors 直连',
      hint: '不让浏览器检查跨域，只验证 TCP/TLS 能不能通',
      status: 'pending',
      ms: 0,
      detail: '等待中…'
    },
    {
      name: 'img 加载（另一种请求方式）',
      hint: '不经过 fetch，看看是不是只有 fetch 有问题',
      status: 'pending',
      ms: 0,
      detail: '等待中…'
    },
    {
      name: '外部站点（对照组）',
      hint: '随便取一个公网站点，判断手机本身有没有网',
      status: 'pending',
      ms: 0,
      detail: '等待中…'
    },
    {
      name: 'IPv6 地址直连（跳过域名）',
      hint: '直接用 240e: 开头那个地址连，证书不匹配属正常；几秒内就失败＝TCP 通',
      status: 'pending',
      ms: 0,
      detail: '等待中…'
    }
  ]
  probes.value = list

  // 注意：要从 ref 里取（拿到的是 reactive 代理），直接改 list 里的裸对象不会触发重渲染
  const [rel, abs, direct, xhr, authed, preflight, staticFile, noCors, imgProbe, external, ipv6Literal] =
    probes.value
  const t = token()
  // 每次跑都换一个随机参数：避免拿浏览器缓存里的旧响应冒充「连通」
  const nonce = `${Date.now().toString(36)}${Math.random().toString(36).slice(2, 6)}`

  await runProbe(rel, async (signal) => {
    const res = await fetch(`/api/health?rel=${nonce}`, { signal, cache: 'no-store' })
    return readBody(res)
  })
  await runProbe(abs, async (signal) => {
    const res = await fetch(`${SERVER}/api/health?abs=${nonce}`, { signal, cache: 'no-store' })
    return readBody(res)
  })
  await runProbe(direct, async (signal) => {
    const raw = (window as unknown as { CapacitorWebFetch?: typeof fetch }).CapacitorWebFetch
    if (typeof raw !== 'function') return '这个环境没有 CapacitorWebFetch（网页端就是这样）'
    const res = await raw(`${SERVER}/api/health?direct=${nonce}`, { signal, cache: 'no-store' })
    return readBody(res)
  })
  await runProbe(
    xhr,
    (signal) =>
      new Promise<string>((resolve, reject) => {
        const req = new XMLHttpRequest()
        req.open('GET', `${SERVER}/api/health?xhr=${nonce}`)
        req.timeout = TIMEOUT_MS
        signal.addEventListener('abort', () => req.abort())
        req.onload = () => resolve(`${req.status} ${String(req.responseText).slice(0, 60)}`)
        req.onerror = () => reject(new TypeError('XHR network error'))
        req.onabort = () => reject(Object.assign(new Error('XHR aborted'), { name: 'AbortError' }))
        req.ontimeout = () => reject(Object.assign(new Error('XHR timeout'), { name: 'AbortError' }))
        req.send()
      })
  )
  await runProbe(authed, async (signal) => {
    const res = await fetch(`/api/entries?limit=12&n=${nonce}`, {
      signal,
      cache: 'no-store',
      headers: t ? { Authorization: `Bearer ${t}` } : {}
    })
    const text = await res.text()
    return `${res.status} ${text.length} 字节 ${text.slice(0, 40).replace(/\s+/g, ' ')}`
  })
  await runProbe(preflight, async (signal) => {
    const res = await fetch(`${SERVER}/api/health?preflight=${nonce}`, {
      signal,
      cache: 'no-store',
      headers: { 'X-Probe': '1' }
    })
    return `${res.status} allow-origin=${res.headers.get('access-control-allow-origin') || '(没有)'}`
  })
  await runProbe(staticFile, async (signal) => {
    const res = await fetch(`${SERVER}/download/?n=${nonce}`, { signal, method: 'HEAD', cache: 'no-store' })
    return `${res.status} ${res.headers.get('content-type') || ''}`
  })
  await runProbe(noCors, async (signal) => {
    const res = await fetch(`${SERVER}/api/health?nocors=${nonce}`, {
      signal,
      mode: 'no-cors',
      cache: 'no-store'
    })
    return `连上了 type=${res.type}${res.type === 'opaque' ? '（不透明响应，说明 TCP/TLS 通了）' : ''}`
  })
  await runProbe(
    imgProbe,
    (signal) =>
      new Promise<string>((resolve, reject) => {
        const img = new Image()
        const done = (text: string) => {
          img.onload = null
          img.onerror = null
          resolve(text)
        }
        signal.addEventListener('abort', () => {
          img.src = ''
          reject(Object.assign(new Error('img aborted'), { name: 'AbortError' }))
        })
        img.onload = () => done('下载目录的响应解码成图片失败，但连接是通的')
        img.onerror = () => done('连接到了服务器（解码失败属正常，这个地址返回的不是图片）')
        img.src = `${SERVER}/download/?img=${nonce}`
      })
  )
  await runProbe(external, async (signal) => {
    const res = await fetch('https://www.baidu.com/favicon.ico', {
      signal,
      mode: 'no-cors',
      cache: 'no-store'
    })
    return `连上了 type=${res.type}（手机本身有网）`
  })
  // 跳过 DNS，直接用服务器的 IPv6 地址连：证书必然对不上，所以「快失败」＝ TCP/TLS 是通的
  await runProbe(ipv6Literal, async (signal) => {
    const started = performance.now()
    try {
      const res = await fetch(`https://[${SERVER_IPV6}]/api/health?ip6=${nonce}`, {
        signal,
        mode: 'no-cors',
        cache: 'no-store'
      })
      return `连上了 type=${res.type}`
    } catch {
      const spent = Math.round(performance.now() - started)
      return spent < 4000
        ? `连接通了（${spent}ms 就失败，证书不匹配属正常）→ IPv6 这条路能走`
        : `没有连上（卡了 ${spent}ms）→ IPv6 这条路走不通`
    }
  })
})

async function copyAll() {
  const lines = [
    '【留光 网络诊断】',
    ...env.value.map(([k, v]) => `${k}: ${v}`),
    '',
    ...probes.value.map((p) => `${p.status.toUpperCase()} ${p.ms}ms  ${p.name} — ${p.detail}`)
  ]
  const text = lines.join('\n')
  try {
    await navigator.clipboard.writeText(text)
    copied.value = true
    setTimeout(() => (copied.value = false), 2000)
  } catch {
    copied.value = false
  }
}
</script>

<template>
  <div class="diag">
    <header class="head">
      <h1>网络诊断</h1>
      <p>只在手机连不上时用：跑一组只读请求，看是哪一环断了。不会改动任何记录。</p>
    </header>

    <section class="block">
      <h2>环境</h2>
      <dl class="env">
        <template v-for="[key, value] in env" :key="key">
          <dt>{{ key }}</dt>
          <dd>{{ value }}</dd>
        </template>
      </dl>
    </section>

    <section class="block">
      <h2>请求</h2>
      <ul class="probes">
        <li v-for="probe in probes" :key="probe.name">
          <div class="row">
            <span class="name">{{ probe.name }}</span>
            <span class="chip" :class="probe.status">{{ probe.status === 'pending' ? '…' : `${probe.ms}ms` }}</span>
          </div>
          <p class="hint">{{ probe.hint }}</p>
          <p class="detail">{{ probe.detail }}</p>
        </li>
      </ul>
      <button class="copy" type="button" @click="copyAll">{{ copied ? '已复制' : '复制全部结果' }}</button>
    </section>

    <p class="back"><router-link to="/settings">返回设置</router-link></p>
  </div>
</template>

<style scoped>
.diag {
  max-width: 640px;
  margin: 0 auto;
  padding: 24px 20px 48px;
  color: var(--ink);
}

.head h1 {
  margin: 0 0 6px;
  font-size: 24px;
}

.head p {
  margin: 0 0 20px;
  color: var(--muted);
  font-size: 13px;
  line-height: 1.6;
}

.block {
  margin-bottom: 20px;
  padding: 14px 16px;
  border: 1px solid var(--line);
  border-radius: 14px;
  background: var(--surface);
}

.block h2 {
  margin: 0 0 10px;
  font-size: 13px;
  font-weight: 600;
  letter-spacing: 0.04em;
  color: var(--muted);
}

.env {
  display: grid;
  grid-template-columns: minmax(96px, auto) 1fr;
  gap: 6px 12px;
  margin: 0;
  font-size: 12.5px;
}

.env dt {
  color: var(--faint);
}

.env dd {
  margin: 0;
  word-break: break-all;
}

.probes {
  margin: 0;
  padding: 0;
  list-style: none;
}

.probes li + li {
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px dashed var(--line);
}

.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.name {
  font-size: 14px;
  font-weight: 600;
}

.chip {
  flex: 0 0 auto;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11.5px;
  background: var(--soft);
  color: var(--muted);
}

.chip.ok {
  background: #e7f2e4;
  color: #3f6b39;
}

.chip.fail,
.chip.timeout {
  background: #f8e3df;
  color: #a14334;
}

.hint {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--faint);
}

.detail {
  margin: 4px 0 0;
  font-size: 12.5px;
  color: var(--muted);
  word-break: break-all;
}

.copy {
  margin-top: 14px;
  padding: 8px 14px;
  border: 1px solid var(--line);
  border-radius: 999px;
  background: var(--paper);
  color: var(--ink);
  font-size: 13px;
  cursor: pointer;
}

.back {
  text-align: center;
  font-size: 13px;
}

.back a {
  color: var(--muted);
}
</style>
