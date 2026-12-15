// Node 24: node --test tests/account-isolation.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'

async function setup(t) {
  const values = new Map([['liuguang.admin.token', 'admin']])
  const storage = {
    getItem: key => values.get(key) ?? null,
    setItem: (key, value) => values.set(key, value),
    removeItem: key => values.delete(key)
  }
  const events = new EventTarget()
  const calls = []
  const globals = {
    localStorage: storage,
    window: events,
    fetch: async (path, { headers }) => {
      const id = headers.get('Authorization') === 'Bearer b' ? 2 : 1
      calls.push([id, path])
      return Response.json({ id })
    }
  }
  for (const [name, value] of Object.entries(globals)) {
    const old = Object.getOwnPropertyDescriptor(globalThis, name)
    Object.defineProperty(globalThis, name, { value, writable: true, configurable: true })
    t.after(() => old ? Object.defineProperty(globalThis, name, old) : delete globalThis[name])
  }
  const client = await import(`../src/api.ts?test=${encodeURIComponent(t.name)}`)
  return { ...client, storage, events, calls }
}

test('编辑使时间轴、地图、摘要和图库失效，编辑前发出的请求不能写回缓存', async t => {
  const { api, token, calls, onCacheInvalidated } = await setup(t)
  token.set('a')
  let resets = 0
  onCacheInvalidated(() => resets++)
  const read = () => Promise.all([api.timeline(), api.mapPoints(), api.summary()])
  await read()
  const normal = globalThis.fetch
  let resolve
  globalThis.fetch = () => new Promise(done => { resolve = done })
  const late = api.timeline(null, 42)
  globalThis.fetch = normal
  await api.updateEntry(1, { content: '更新' })
  resolve(Response.json({ id: 99 }))
  await assert.rejects(late, /记录有变化/)
  assert.equal(resets, 1)
  await read()
  assert.equal(calls.length, 7)
  assert.equal((await api.timeline(null, 42)).id, 1)
})

test('多图发布重试复用请求标识，已经成功的照片不再发送', async t => {
  const { api, token } = await setup(t)
  const { publish, startPublication } = await import('../src/publication.ts')
  token.set('a')
  const state = startPublication({}, [new File(['a'], 'a.jpg'), new File(['b'], 'b.jpg')])
  const keys = []
  let created = 0
  globalThis.fetch = async (path, { headers }) => {
    keys.push(headers.get('Idempotency-Key'))
    if (keys.length === 1 || keys.length === 4) throw new Error('断网')
    return Response.json({ id: 8 })
  }
  const retry = () => publish(state, api, () => created++)
  await assert.rejects(retry, /断网/)
  assert.equal(created, 0)
  await assert.rejects(retry, /断网/)
  assert.equal(state.uploaded, 1)
  assert.equal(state.entryId, 8)
  await retry()
  assert.equal(created, 1)
  assert.equal(state.uploaded, 2)
  assert.deepEqual(keys, [state.key, state.key, state.photos[0].key, state.photos[1].key, state.photos[1].key])
  assert.equal(new Set(keys).size, 3)
})

test('同一账号可复用缓存，换号后时间轴、摘要和地图重新加载', async t => {
  const { api, token, calls, storage } = await setup(t)
  const read = async () => (await Promise.all([api.timeline(), api.summary(), api.mapPoints()])).map(r => r.id)
  token.set('a')
  assert.deepEqual(await read(), [1, 1, 1])
  await read()
  assert.equal(calls.length, 3)
  token.clear()
  token.set('b')
  assert.deepEqual(await read(), [2, 2, 2])
  assert.equal(storage.getItem('liuguang.admin.token'), 'admin')
})

test('草稿、地图、报告照片选择和折叠状态只属于已确认的账号', async t => {
  const { api, token, userKey, storage } = await setup(t)
  const keys = ['compose.draft', 'mapView', 'report.photos', 'timeline.open', 'timeline.years', 'settings.open']
  storage.setItem('liuguang.compose.draft', 'legacy')
  for (const account of ['a', 'b', 'a']) {
    token.set(account)
    assert.throws(() => userKey('compose.draft'))
    await api.me()
    for (const name of keys) {
      const key = userKey(name)
      assert.equal(storage.getItem(key), account === 'a' && storage.getItem('saved') ? 'a' : null)
      storage.setItem(key, account)
    }
    storage.setItem('saved', '1')
    token.clear()
  }
  assert.equal(storage.getItem('liuguang.compose.draft'), 'legacy')
})

test('迟到的成功响应和 401 都不能影响新账号', async t => {
  const { api, token } = await setup(t)
  const normal = globalThis.fetch
  const pending = []
  globalThis.fetch = () => new Promise(resolve => pending.push(resolve))
  token.set('a')
  const old = [api.summary(), api.me()].map(p => assert.rejects(p, /账号已切换/))
  token.clear()
  token.set('b')
  globalThis.fetch = normal
  assert.equal((await api.summary()).id, 2)
  pending[0](Response.json({ id: 1 }))
  pending[1](new Response(null, { status: 401 }))
  await Promise.all(old)
  assert.equal(token.get(), 'b')
  assert.equal((await api.summary()).id, 2)
})

test('当前账号过期时结束会话，错误密码导致的 401 不刷新登录页', async t => {
  const { api, token, watchSession, storage } = await setup(t)
  let ended = 0
  watchSession(() => ended++)
  globalThis.fetch = async () => Response.json({ detail: '拒绝' }, { status: 401 })
  await assert.rejects(api.login('wrong', 'wrong'))
  assert.equal(ended, 0)
  token.set('a')
  await assert.rejects(api.me())
  assert.equal(ended, 1)
  assert.equal(storage.getItem('liuguang.token'), null)
})

for (const event of ['storage', 'pageshow']) {
  test(`${event} 检测跨标签换号，旧页面不能再读取缓存或使用新账号发布`, async t => {
    const { api, token, watchSession, events, storage, calls } = await setup(t)
    let ended = 0
    watchSession(() => ended++)
    token.set('a')
    await api.summary()
    events.dispatchEvent(new Event(event))
    assert.equal(ended, 0)
    storage.setItem('liuguang.token', 'b')
    await assert.rejects(api.summary(), /账号已切换/)
    await assert.rejects(api.createEntry({ content: '未发送' }), /账号已切换/)
    assert.equal(calls.length, 1)
    events.dispatchEvent(new Event(event))
    assert.equal(ended, 1)
    assert.equal(storage.getItem('liuguang.token'), 'b')
  })
}
