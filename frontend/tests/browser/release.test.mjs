// 只运行本次构建的 dist。所有 API 响应均来自用例，不访问真实账号和服务器。
import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { chromium } from 'playwright-core'

let browser
before(async () => { browser = await chromium.launch({ channel: 'chrome', headless: true }) })
after(async () => { await browser?.close() })

async function openPage(t, path, handle, context) {
  const page = context ? await context.newPage() : await browser.newPage({ viewport: { width: 390, height: 844 } })
  const errors = []
  page.on('pageerror', err => errors.push(err.message))
  t.after(async () => { await page.close(); assert.deepEqual(errors, []) })
  page.setDefaultTimeout(7000)
  await page.addInitScript(() => {
    if (['/new', '/reports', '/map', '/entry/3', '/review', '/gallery', '/settings'].includes(location.pathname) && !localStorage.getItem('liuguang.token')) {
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
    const file = ['/evening.svg', '/mark.svg'].includes(url.pathname) || /^\/assets\/[\w.-]+$/.test(url.pathname) ? url.pathname : '/index.html'
    return route.fulfill({ path: fileURLToPath(new URL('../../dist' + file, import.meta.url)) })
  })
  await page.goto('http://localhost' + path)
  return page
}

test('网页登录页分别进入两个公开下载页，各自读取版本并指向对应 APK', async t => {
  const page = await openPage(t, '/login', () => undefined)
  await page.route('**/download/*', route => {
    const path = decodeURIComponent(new URL(route.request().url()).pathname)
    if (path === '/download/native-version.txt') return route.fulfill({ body: '0.2.3\n' })
    if (path === '/download/版本记录.txt') return route.fulfill({ body: 'App 0.1.14\nApp 0.1.15' })
    return route.fulfill({ headers: { 'content-length': '1048576' } })
  })
  await page.setViewportSize({ width: 320, height: 680 })
  assert.equal(await page.locator('.app-download a').count(), 2)
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  await page.setViewportSize({ width: 1024, height: 800 })
  let previousQr
  for (const [path, version, file, android] of [
    ['/download-native', '0.2.3', 'liuguang-native-0.2.3-debug.apk', '8.0'],
    ['/download', '0.1.15', 'liuguang-latest.apk', '7.0']
  ]) {
    await page.locator(`.app-download a[href="${path}"]`).click()
    await page.getByText('App v' + version).waitFor()
    assert.equal(new URL(page.url()).pathname, path)
    assert.equal(await page.locator('a[download]').getAttribute('href'), '/download/' + file)
    assert.ok((await page.locator('.dl-note').textContent()).includes('Android ' + android))
    const qr = await page.locator('.qr svg path').getAttribute('d')
    assert.ok(qr && qr !== previousQr)
    previousQr = qr
    await page.locator('.foot a').click()
  }
  await page.addInitScript(() => { window.Capacitor = { isNativePlatform: () => true } })
  await page.goto('http://localhost/login')
  await page.locator('.login-card').waitFor()
  assert.equal(await page.locator('.app-download').count(), 0)
})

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

test('跨设备更新按需刷新，回顾按当地日期和完整标签筛选', async t => {
  let cursor = 'a'.repeat(32)
  let reads = 0
  const page = await openPage(t, '/review', path => {
    if (path === '/api/entries/delta') return { json: { full: true, cursor } }
    if (path === '/api/entries/organize') return { json: { items: [
      { id: 1, tags: ['旅行'] }, { id: 2, tags: ['旅行日记'] }
    ] } }
    if (path === '/api/entries') {
      reads++
      const base = { happened_at: '2026-12-01T16:30:00', media: [] }
      return { json: { items: [
        { ...base, id: 1, content: reads === 1 ? '夜行' : '晨间', happened_tz_offset: 480 },
        { ...base, id: 2, content: '山城', happened_tz_offset: 0 }
      ], next_cursor: null } }
    }
  })
  await page.getByText('夜行').waitFor()
  await page.getByText('日期范围与标签').click()
  await page.getByLabel('标签筛选').selectOption('旅行')
  assert.equal(await page.locator('article').count(), 1)
  await page.getByLabel('结束日期').fill('2026-12-01')
  await page.getByText('找到 0 条记录').waitFor()
  await page.getByText('清除筛选').click()
  cursor = 'b'.repeat(32)
  await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')))
  await page.getByText('加载最新记录').waitFor()
  assert.equal(reads, 1)
  await page.getByText('加载最新记录').click()
  await page.getByText('晨间').waitFor()
  assert.equal(reads, 2)
})

test('回顾进入详情再返回时保留搜索和日期，不写入地址栏', async t => {
  const item = { id: 7, content: '回家的路', happened_at: '2026-12-20T10:00:00', happened_tz_offset: 480, media: [] }
  const page = await openPage(t, '/review', path => {
    if (path === '/api/entries/organize') return { json: { items: [] } }
    if (path === '/api/entries') return { json: { items: [item], next_cursor: null } }
    if (path === '/api/entries/7') return { json: item }
  })
  await page.getByLabel('搜索记录').fill('回家')
  await page.getByText('日期范围与标签').click()
  await page.getByLabel('开始日期').fill('2026-12-01')
  await page.getByText('回家的路').click()
  await page.waitForURL('**/entry/7')
  await page.goBack()
  await page.getByText('回家的路').waitFor()
  assert.equal(await page.getByLabel('搜索记录').inputValue(), '回家')
  assert.equal(await page.getByLabel('开始日期').inputValue(), '2026-12-01')
  assert.equal(page.url(), 'http://localhost/review')
})

test('旧总结独立查看，未恢复来源前不可更新或分享', async t => {
  const page = await openPage(t, '/reports', (path, req) => {
    if (path !== '/api/reports') return
    const archived = new URL(req.url()).searchParams.get('scope') === 'archive'
    return { json: archived ? [{ id: 42, kind: 'daily', status: 'done', stale: true,
      period_start: '2026-11-01T16:00:00Z', period_end: '2026-11-02T16:00:00Z',
      created_at: '2026-11-03T00:00:00Z', content_md: '以前的记忆', source_entry_count: 2, visible_entry_count: 0 }] : [] }
  })
  await page.getByText('还没有日报').waitFor()
  await page.getByText('查看已无可见记录的总结').click()
  await page.getByText('以前的记忆').waitFor()
  assert.equal(await page.getByText('生成海报').count(), 0)
  assert.equal(await page.getByText('更新', { exact: true }).count(), 0)
  await page.getByText('返回生活总结', { exact: false }).click()
  await page.getByText('还没有日报').waitFor()
  assert.equal(await page.getByText('以前的记忆').count(), 0)
})

test('总结默认一篇，往期按需加载、逐篇展开，切换周期和删除后重置', async t => {
  const requests = []
  const days = Array.from({ length: 11 }, (_, i) => ({
    id: 20 - i, kind: 'daily', status: 'done', content_md: '记录第' + (20 - i) + '天',
    period_start: new Date(Date.UTC(2026, 11, 19 - i, 16)).toISOString(),
    period_end: new Date(Date.UTC(2026, 11, 20 - i, 16)).toISOString(),
    created_at: '2026-12-20T06:00:00Z', source_entry_count: 3
  }))
  const page = await openPage(t, '/reports', (path, req) => {
    if (path === '/api/reports/20' && req.method() === 'DELETE') {
      days.shift()
      return { status: 204 }
    }
    if (path !== '/api/reports') return
    const q = new URL(req.url()).searchParams
    requests.push(q.toString())
    const list = q.get('kind') === 'daily' ? days : []
    return { json: list.filter(r => !q.has('before_id') || r.id < Number(q.get('before_id'))).slice(0, Number(q.get('limit'))) }
  })
  await page.getByText('记录第20天').waitFor()
  assert.deepEqual(requests, ['kind=daily&limit=1&scope=current'])
  await page.getByText('往期日报').click()
  await page.locator('.past').first().waitFor()
  assert.equal(await page.locator('.past').count(), 8)
  assert.equal(await page.locator('.md').count(), 1)
  await page.locator('.past button').first().click()
  await page.getByText('记录第19天').waitFor()
  await page.getByText('查看更早的日报').click()
  await page.locator('.past').nth(9).waitFor()
  await page.getByText('往期日报').click()
  assert.equal(await page.locator('.md').count(), 1)
  await page.getByText('周报', { exact: true }).click()
  await page.getByText('还没有周报').waitFor()
  await page.getByText('日报', { exact: true }).click()
  page.on('dialog', dialog => dialog.accept())
  await page.getByText('删除', { exact: true }).click()
  await page.getByText('记录第19天').waitFor()
  assert.equal(await page.locator('.past').count(), 0)
})

test('隐私锁刷新后仍遮挡，密码错误保留原会话', async t => {
  const page = await openPage(t, '/new', (path, req) => {
    if (path === '/api/auth/login') return req.postDataJSON().password === 'ok'
      ? { json: { user: { id: 1 } } } : { status: 401, json: {} }
  })
  await page.evaluate(() => localStorage.setItem('liuguang.user.1.privacy.lock', '1'))
  await page.reload()
  const dialog = page.getByRole('dialog', { name: '隐私锁' })
  await dialog.waitFor()
  await page.keyboard.press('Escape')
  await dialog.waitFor()
  assert.equal(await page.locator('textarea').isVisible(), false)
  await dialog.locator('input').fill('wrong')
  await dialog.getByText('解锁', { exact: true }).click()
  await dialog.getByRole('alert').waitFor()
  await dialog.locator('input').fill('ok')
  await dialog.getByText('解锁', { exact: true }).click()
  await page.locator('textarea').waitFor()
  assert.equal(await page.evaluate(() => localStorage.getItem('liuguang.token')), 'fixture')
})

test('待发照片中断不阻塞下一条，刷新换号后只续传失败照片', async t => {
  const sent = [], uploads = []
  const page = await openPage(t, '/new', (path, request) => {
    if (path === '/api/entries') {
      sent.push(request.postDataJSON().content)
      return { status: 201, json: { id: sent.length } }
    }
    if (path === '/api/entries/1/media') {
      uploads.push(request.headers()['idempotency-key'])
      return uploads.length === 2 ? { status: 503, json: {} } : { status: 201, json: { id: 3 } }
    }
  })
  const buffer = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64')
  await page.locator('input[type=file][multiple]').setInputFiles(['a.png','b.png'].map(name => ({ name, mimeType: 'image/png', buffer })))
  for (const text of ['晨光', '暮色']) {
    await page.locator('textarea').fill(text)
    await page.getByRole('button', { name: /加入本机待发/ }).click()
    await page.waitForFunction(() => document.querySelector('textarea').value === '')
  }
  await page.locator('.outbox summary').click()
  await page.getByText('全部发送').click()
  await page.getByText(/本机待发 1 条 · 有记录需要重试/).waitFor()
  assert.deepEqual(sent, ['晨光', '暮色'])
  await page.evaluate(() => localStorage.setItem('liuguang.token', 'other'))
  await page.reload()
  await page.locator('textarea').waitFor()
  assert.equal(await page.locator('.outbox').count(), 0)
  await page.evaluate(() => localStorage.setItem('liuguang.token', 'fixture'))
  await page.reload()
  await page.locator('.outbox summary').click()
  await page.getByText(/照片 1\/2/).waitFor()
  await page.locator('.outbox').getByText('预览').click()
  await page.locator('.preview').getByText('晨光').waitFor()
  assert.equal(await page.locator('.preview img').count(), 2)
  await page.getByText('重试这条').click()
  await page.locator('.outbox').waitFor({ state: 'detached' })
  assert.equal(sent.length, 2)
  assert.equal(uploads.length, 3)
  assert.ok(uploads[1] && uploads[0] !== uploads[1] && uploads[1] === uploads[2])
})

test('同账号双标签同时联网时只发送一次', async t => {
  const context = await browser.newContext()
  let count = 0
  const handle = path => {
    if (path === '/api/entries') return { status: 201, json: { id: ++count } }
  }
  const a = await openPage(t, '/new', handle, context)
  const b = await openPage(t, '/new', handle, context)
  await b.locator('textarea').waitFor()
  await a.locator('textarea').fill('桥边')
  await a.getByRole('button', { name: /加入本机待发/ }).click()
  await b.locator('.outbox').waitFor()
  await Promise.all([a,b].map(p => p.evaluate(() => window.dispatchEvent(new Event('online')))))
  for (const p of [a,b]) await p.locator('.outbox').waitFor({ state: 'detached' })
  assert.equal(count, 1)
  await context.close()
})

test('离线待发在重新打开后继续，主动暂存保持等待', async t => {
  const sent = []
  const page = await openPage(t, '/new', (path, request) => {
    if (path === '/api/entries') {
      sent.push(request.postDataJSON().content)
      return { status: 201, json: { id: 5 } }
    }
  })
  await page.locator('textarea').fill('断网记录')
  await page.evaluate(() => Object.defineProperty(navigator, 'onLine', { value: false }))
  await page.locator('button.primary').click()
  await page.locator('.outbox').waitFor()
  await page.reload()
  await page.locator('textarea').waitFor()
  await page.waitForFunction(() => !document.querySelector('.outbox') && !document.querySelector('textarea').value)
  await page.locator('textarea').fill('主动暂存')
  await page.getByRole('button', { name: /加入本机待发/ }).click()
  await page.locator('.outbox').waitFor()
  await page.reload()
  await page.getByText(/本机待发 1 条/).waitFor()
  assert.deepEqual(sent, ['断网记录'])
})

test('锁屏后收到联网事件需解锁才可发送，手动移除不发布', async t => {
  const sent = []
  const page = await openPage(t, '/new', (path, req) => {
    if (path === '/api/auth/login') return { json: { user: { id: 1 } } }
    if (path === '/api/entries') {
      sent.push(req.postDataJSON().content)
      return { status: 201, json: { id: 9 } }
    }
  })
  for (const text of ['草稿一', '草稿二']) {
    await page.locator('textarea').fill(text)
    await page.getByRole('button', { name: /加入本机待发/ }).click()
    await page.waitForFunction(() => document.querySelector('textarea').value === '')
  }
  await page.locator('.outbox summary').click()
  page.once('dialog', d => d.accept())
  await page.locator('.outbox article').first().getByText('移除').click()
  await page.getByText(/本机待发 1 条/).waitFor()
  await page.evaluate(() => localStorage.setItem('liuguang.user.1.privacy.lock', '1'))
  await page.reload()
  const dialog = page.getByRole('dialog', { name: '隐私锁' })
  await dialog.waitFor()
  await page.evaluate(() => window.dispatchEvent(new Event('online')))
  await dialog.locator('input').fill('ok')
  assert.deepEqual(sent, [])
  await dialog.getByText('解锁', { exact: true }).click()
  await page.locator('textarea').waitFor()
  await page.locator('.outbox').waitFor({ state: 'detached' })
  assert.deepEqual(sent, ['草稿二'])
})

test('多条待发刷新保留，恢复联网逐条发送', async t => {
  const sent = []
  const page = await openPage(t, '/new', (path, req) => {
    if (path === '/api/entries') {
      sent.push(req.postDataJSON().content)
      return { status: 201, json: { id: sent.length } }
    }
  })
  for (const text of ['早安', '晚安']) {
    await page.locator('textarea').fill(text)
    await page.getByRole('button', { name: /加入本机待发/ }).click()
    await page.waitForFunction(() => document.querySelector('textarea').value === '')
  }
  await page.reload()
  await page.getByText(/本机待发 2 条/).waitFor()
  await page.evaluate(() => window.dispatchEvent(new Event('online')))
  await page.locator('.outbox').waitFor({ state: 'detached' })
  assert.deepEqual(sent, ['早安', '晚安'])
})

test('按当地年月回顾，检索并同步置顶、收藏、标签', async t => {
  let org = { id: 7, tags: [], pinned: false, starred: false }
  const page = await openPage(t, '/review', (path, req) => {
    if (path === '/api/entries/organize') {
      Object.assign(org, req.postDataJSON().changes[0])
      return { json: { items: [org] } }
    }
    if (path === '/api/entries') return { json: { items: [
      { id: 7, content: '日出', place_name: '湖边', happened_at: '2025-12-31T17:00:00', happened_tz_offset: 480,
        media: [{ id: 8, thumb_url: '/mark.svg', display_url: '/mark.svg', original_url: '/mark.svg' }] }
    ], next_cursor: null } }
  })
  await page.getByLabel('年份').selectOption('2026')
  await page.getByText('1 月 · 1').click()
  await page.locator('.calendar button:enabled').click()
  await page.getByText('生成海报').first().click()
  await page.getByRole('dialog').locator('img').waitFor()
  await page.getByRole('dialog').getByText('关闭').click()
  await page.getByText('照片故事', { exact: true }).click()
  const story = page.getByRole('dialog', { name: '照片故事' })
  await story.locator('figure img').waitFor()
  await story.getByText('照片目录').click()
  await story.locator('button img').click()
  await story.getByText('关闭').click()
  await page.getByLabel('搜索记录').fill('湖边')
  const row = page.locator('article')
  await row.getByText('收藏').click()
  await row.getByText('已收藏').waitFor()
  await row.getByText('置顶').click()
  await row.getByText('已置顶').waitFor()
  page.once('dialog', d => d.accept('风景，日常'))
  await row.getByText('标签').click()
  await row.getByText('#风景').waitFor()
  assert.deepEqual(org, { id: 7, tags: ['风景', '日常'], starred: true, pinned: true })
})

test('图库收藏与相册按记录和照片组合键同步，普通照片有实况提示', async t => {
  const items = []
  const page = await openPage(t, '/gallery', (path, req) => {
    if (path === '/api/media') return { json: { items: [{
      id: 8, entry_id: 7, entry_happened_at: '2026-03-01T00:00:00', entry_tz_offset: 480,
      display_url: '/mark.svg', original_url: '/mark.svg', thumb_url: '/mark.svg'
    }], total: 1, next_cursor: null } }
    if (path === '/api/media/favorites') {
      const [c] = req.postDataJSON().changes
      if (c) items.push(c)
      return { json: { favorites: items.length ? ['7-8'] : [] } }
    }
    if (path === '/api/media/albums') {
      const [c] = req.postDataJSON().changes
      if (c) items.push(c)
      return { json: { items: items.filter(x => x.action === 'add') } }
    }
  })
  await page.locator('#photo-8').click()
  await page.getByText('检测实况').click()
  await page.getByText('未检测到实况片段').waitFor()
  await page.getByText('收藏照片').click()
  await page.getByText('取消收藏').waitFor()
  page.once('dialog', d => d.accept('山河'))
  await page.getByText('加入相册').click()
  await page.getByText('移出相册').waitFor()
  assert.deepEqual(items, [{ entry: 7, photo: 8, saved: true }, { action: 'add', name: '山河', key: '7-8' }])
  await page.keyboard.press('Escape')
  await page.getByLabel('相册', { exact: true }).selectOption('山河')
  await page.locator('#photo-8').waitFor()
})

test('地图翻页合并重叠地点，刷新后替换旧标记', async t => {
  const pin = { lat: 30, lng: 114, happened_tz_offset: 480, thumb_url: '/mark.svg',
    happened_at: '2026-12-12T03:00:00', media_count: 1 }
  let initial = true
  const page = await openPage(t, '/map', (path, req) => {
    if (path !== '/api/entries/map') return
    const cursor = new URL(req.url()).searchParams.get('cursor')
    const id = cursor ? 1 : 2
    return { json: { items: [{ ...pin, id }], total: 1, next_cursor: initial && !cursor ? 'more' : null } }
  })
  await page.locator('.lg-badge').waitFor()
  await page.getByLabel('每日轨迹').selectOption('2026-12-12')
  await page.getByText('当天行程').click()
  await page.locator('dialog').getByText('关闭').click()
  await page.getByText('重置', { exact: true }).click()
  await page.locator('.lg-badge').click()
  assert.equal(await page.locator('dialog[open] img').count(), 2)
  await page.locator('dialog').getByText('关闭').click()
  initial = false
  await page.getByText('刷新', { exact: true }).click()
  await page.locator('.lg-badge').waitFor({ state: 'detached' })
  assert.equal(await page.locator('.lg-photo img').count(), 1)
})

test('同地点的纯文字不遮挡照片，也不计入地图聚合', async t => {
  const base = { lat: 30, lng: 114, happened_tz_offset: 480, place_name: '湖边' }
  const photo = { ...base, id: 2, happened_at: '2026-12-12T03:00:00', thumb_url: '/mark.svg', media_count: 1 }
  const text = { ...base, id: 3, happened_at: '2026-12-13T03:00:00', thumb_url: null, media_count: 0 }
  const page = await openPage(t, '/map', path => {
    if (path === '/api/entries/map') return { json: { items: [text, photo], total: 2 } }
    if (path === '/api/entries/2') return { json: { ...photo, media: [{ id: 9, thumb_url: '/mark.svg', display_url: '/mark.svg' }] } }
    if (path === '/api/entries/3') return { json: { ...text, media: [], content: '散步' } }
  })
  await page.locator('.lg-photo img').waitFor()
  assert.equal(await page.locator('.count').innerText(), '1 条记录')
  assert.equal(await page.locator('.lg-badge, .lg-pin').count(), 0)
  await page.locator('.lg-photo img').click()
  await page.locator('.detail .lg-photo img').waitFor()
  await page.goto('http://localhost/entry/3')
  await page.getByText('湖边').waitFor()
  assert.equal(await page.locator('.detail .map-wrap').count(), 0)
})
