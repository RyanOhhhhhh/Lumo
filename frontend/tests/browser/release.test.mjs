// 只运行本次构建的 dist。所有 API 响应均来自用例，不访问真实账号和服务器。
import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { chromium } from 'playwright-core'

let browser
before(async () => { browser = await chromium.launch({ channel: 'chrome', headless: true }) })
after(async () => { await browser?.close() })

async function openPage(t, path, handle) {
  const page = await browser.newPage({ viewport: { width: 390, height: 844 } })
  const errors = []
  page.on('pageerror', err => errors.push(err.message))
  t.after(async () => { await page.close(); assert.deepEqual(errors, []) })
  page.setDefaultTimeout(7000)
  await page.addInitScript(() => {
    if (location.pathname === '/new' && !localStorage.getItem('liuguang.token')) {
      localStorage.setItem('liuguang.token', 'fixture')
    }
    if (location.pathname.startsWith('/admin')) localStorage.setItem('liuguang.admin.token', 'fixture')
  })
  await page.route('**/*', async route => {
    const request = route.request()
    const url = new URL(request.url())
    if (url.hostname !== 'localhost') return route.abort()
    if (url.pathname.startsWith('/api/')) {
      const custom = handle(url.pathname, request)
      if (custom) return route.fulfill(custom)
      const id = request.headers().authorization === 'Bearer other' ? 2 : 1
      const mock = {
        '/api/auth/me': { id, role: 'admin', username: 'fixture' },
        '/api/settings': { compose_after_save: 'stay', compose_use_photo_exif: false },
        '/api/health': { version: 'test' }
      }
      return route.fulfill({ json: mock[url.pathname] ?? {} })
    }
    const file = /^\/assets\/[\w.-]+$/.test(url.pathname) ? url.pathname : '/index.html'
    return route.fulfill({ path: fileURLToPath(new URL('../../dist' + file, import.meta.url)) })
  })
  await page.goto('http://localhost' + path)
  return page
}

test('照片上传中断后刷新、换号、再切回，只补传中断的一张', async t => {
  let creates = 0
  const keys = []
  const page = await openPage(t, '/new', (path, req) => {
    if (path === '/api/entries') {
      creates++
      return { status: 201, json: { id: 19 } }
    }
    if (path === '/api/entries/19/media') {
      keys.push(req.headers()['idempotency-key'])
      return keys.length === 2 ? { status: 503, json: { detail: '连接中断' } } : { status: 201, json: { id: 1 } }
    }
  })
  await page.locator('textarea').fill('仅账号一可见')
  const buffer = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64')
  await page.locator('input[type=file][multiple]').setInputFiles(['1.png', '2.png'].map(name => ({
    name, mimeType: 'image/png', buffer
  })))
  await page.locator('button.primary').click()
  await page.getByText(/连接中断/).waitFor()
  await page.evaluate(() => localStorage.setItem('liuguang.token', 'other'))
  await page.reload()
  assert.equal(await page.locator('textarea').inputValue(), '')
  assert.equal(await page.locator('.thumb').count(), 0)
  await page.evaluate(() => localStorage.setItem('liuguang.token', 'fixture'))
  await page.reload()
  await page.getByText(/照片 1\/2/).waitFor()
  assert.equal(await page.locator('textarea').inputValue(), '仅账号一可见')
  assert.equal(await page.locator('.thumb').count(), 2)
  await page.getByRole('button', { name: '继续上传' }).click()
  await page.getByText(/已发布/).waitFor()
  await page.reload()
  assert.equal(await page.locator('textarea').inputValue(), '')
  assert.equal(creates, 1)
  assert.equal(keys.length, 3)
  assert.ok(keys[1] && keys[0] !== keys[1] && keys[1] === keys[2])
})

test('关闭自助注册时，登录页只提供登录', async t => {
  const page = await openPage(t, '/login', path =>
    path === '/api/auth/registration' && { json: { enabled: false } })
  await page.getByText('新账号请联系管理员创建').waitFor()
  assert.equal(await page.getByRole('tab', { name: '注册' }).count(), 0)
})

test('选择本机快照会自动填入当前媒体目录，并显示来源提示', async t => {
  const page = await openPage(t, '/admin/restore', path => {
    if (path === '/api/admin/checks') return { json: { warnings: [] } }
    if (path === '/api/admin/restore/sources') return { json: {
      files: [{ name: 'fixture.db', path: '/data/.nas-sync/fixture.db', media_dir: '/data/media',
                local_snapshot: true, bytes: 15000 }]
    } }
  })
  await page.getByRole('button', { name: /fixture.db/ }).click()
  await page.getByText(/照片取自当前媒体目录/).waitFor()
  assert.equal(await page.locator('.rst-form input').nth(1).inputValue(), '/data/media')
})
