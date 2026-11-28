#!/usr/bin/env node
/*
 * 把 boot-shim.js 注入到 `cap copy android` 生成的 web 资源里。
 *
 * 背景：frontend/ 是总任务的目录，不能为了 App 去改；而壳里的页面 origin 是
 * https://localhost，相对路径 /api/... 会打到壳自己的资源上。所以注入放在构建
 * 流程里：cap copy（从 frontend/dist 拷进 assets/public）→ 本脚本改写 index.html。
 *
 * 用法：
 *   node android/scripts/inject-assets.mjs                    # 指向生产服务器
 *   node android/scripts/inject-assets.mjs --server http://192.168.1.10:8000
 *   LUMO_SERVER=http://192.168.1.10:8000 node android/scripts/inject-assets.mjs
 *
 * 注意：assets/public 不入库（.gitignore），所以每次 cap copy 之后都要跑这个脚本，
 * 直接跑 `npm run apk:debug` 会自动串起来。
 */
import { readFile, writeFile } from 'node:fs/promises'
import { existsSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const HERE = dirname(fileURLToPath(import.meta.url))
const ROOT = resolve(HERE, '..', '..')
const ASSETS_DIR = join(ROOT, 'android', 'app', 'src', 'main', 'assets', 'public')
const INDEX = join(ASSETS_DIR, 'index.html')
const SHIM_SRC = join(HERE, 'boot-shim.js')
const SHIM_OUT = join(ASSETS_DIR, 'liuguang-boot.js')
const SHIM_TAG = '<script data-luiguang-shim src="./liuguang-boot.js"></script>'
const DEFAULT_SERVER = 'https://n100.tiantianyaoheshui.cn'

function serverFromArgs() {
  const i = process.argv.indexOf('--server')
  if (i > -1 && process.argv[i + 1]) return process.argv[i + 1]
  const eq = process.argv.find((a) => a.startsWith('--server='))
  if (eq) return eq.slice('--server='.length)
  return process.env.LUMO_SERVER || DEFAULT_SERVER
}

const server = serverFromArgs().replace(/\/+$/, '')
if (!/^https?:\/\//.test(server)) {
  console.error(`[liuguang] 服务器地址不合法：${server}`)
  process.exit(1)
}

if (!existsSync(INDEX)) {
  console.error(`[liuguang] 找不到 ${INDEX}`)
  console.error('[liuguang] 先跑 `npx cap copy android`（或 `npm run apk:debug`），它会把 frontend/dist 拷进来')
  process.exit(1)
}

const shim = (await readFile(SHIM_SRC, 'utf8')).replace('__LUMO_SERVER__', server)
await writeFile(SHIM_OUT, shim, 'utf8')

let html = await readFile(INDEX, 'utf8')
// 去掉上一次注入的标签，保证重复执行只有一个
html = html.replace(/\s*<script[^>]*data-luiguang-shim[^>]*><\/script>/g, '')

if (/<head[^>]*>/i.test(html)) {
  html = html.replace(/<head[^>]*>/i, (m) => `${m}\n    ${SHIM_TAG}`)
} else {
  // 理论上 vite 产物都有 head，兜底插到文档最前面
  html = SHIM_TAG + '\n' + html
}
await writeFile(INDEX, html, 'utf8')

console.log(`[liuguang] 启动垫片已注入：${SHIM_OUT}`)
console.log(`[liuguang] 接口服务器：${server}`)
