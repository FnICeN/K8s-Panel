// Run from panel-frontend with node --test tests/auditLive.test.mjs
import assert from 'node:assert/strict'
import { resolve } from 'node:path'
import { after, before, test } from 'node:test'
import { setImmediate, setTimeout } from 'node:timers/promises'
import { createServer } from 'vite'
import vue from '@vitejs/plugin-vue'
import { createPinia } from 'pinia'
import { createRenderer, effectScope, nextTick, ssrContextKey } from 'vue'
import { routeLocationKey, routerKey } from 'vue-router'
import { notification } from 'ant-design-vue'

let vite, component, layout, request, useAuditStore, useAuthStore
const originalSource = globalThis.EventSource
const connections = []

class FakeSource extends EventTarget {
  constructor() {
    super()
    connections.push(this)
  }
  send(alert) {
    this.dispatchEvent(new MessageEvent('audit', { data: JSON.stringify(alert) }))
  }
  acknowledge(boundary = Date.now()) {
    this.dispatchEvent(new MessageEvent('connected', { data: String(boundary) }))
  }
  close() {
    this.closed = true
  }
}

before(async () => {
  // 复用项目的 Vue 编译器，在内存里运行真实页面、Pinia 和 API，拦截网络边界。
  vite = await createServer({
    configFile: false,
    plugins: [vue()],
    resolve: { alias: { '@': resolve('src') } },
    server: { middlewareMode: true, watch: null, hmr: false },
    optimizeDeps: { noDiscovery: true },
  })
  component = (await vite.ssrLoadModule('/src/pages/AuditAlerts.vue')).default
  layout = (await vite.ssrLoadModule('/src/layouts/BasicLayout.vue')).default
  request = (await vite.ssrLoadModule('/src/request.ts')).default
  useAuditStore = (await vite.ssrLoadModule('/src/stores/audit.ts')).useAuditStore
  useAuthStore = (await vite.ssrLoadModule('/src/stores/auth.ts')).useAuthStore
  globalThis.EventSource = FakeSource
})

after(async () => {
  globalThis.EventSource = originalSource
  await vite.close()
})

function mount(t, acknowledge = true) {
  const queries = []
  request.defaults.adapter = (config) =>
    new Promise((resolve) => {
      queries.push({
        params: config.params,
        reply: (data) => resolve({ config, data: { code: 0, data } }),
      })
    })
  connections.length = 0
  // 运行布局的登录监听和挂载/卸载钩子，无需创建真实 DOM。
  const renderer = createRenderer({ createComment: () => ({}), insert() {}, remove() {} })
  const app = renderer
    .createApp({ setup: layout.setup, render: () => null })
    .use(createPinia())
    .provide(ssrContextKey, {})
    .provide(routeLocationKey, { path: '/audit-alerts' })
    .provide(routerKey, {})
  const scope = effectScope()
  const store = useAuditStore()
  const auth = useAuthStore()
  auth.setLoggedIn(true)
  app.mount({})
  const page = app.runWithContext(() => scope.run(() => component.setup({}, { expose() {} })))
  const stream = connections[0]
  if (acknowledge) stream.acknowledge()
  t.after(() => {
    scope.stop()
    app.unmount()
  })
  return { store, auth, stream, scope, page, queries }
}

const empty = { items: [], total: 0, redCount: 0, orangeCount: 0, blueCount: 0 }
const alert = (uuid, timeMs, priority = 'Notice') => ({ uuid, timeMs, priority, rule: 'Read' })

test('慢握手时仅在收到服务端边界后查询一次，快照和增量恰好衔接', async (t) => {
  const { stream, store, page, queries } = mount(t, false)
  store.connect()
  await setImmediate()
  assert.equal(connections.length, 1)
  assert.equal(queries.length, 0)
  const boundary = Date.now() + 5000
  stream.acknowledge(boundary)
  await setImmediate()
  assert.equal(queries.length, 1)
  assert.equal(Date.parse(queries[0].params.end), boundary)
  const during = alert('during-handshake', boundary - 1)
  queries[0].reply({ ...empty, total: 1, blueCount: 1, items: [during] })
  stream.send(during)
  stream.send(alert('at-boundary', boundary))
  await setTimeout(250)
  assert.equal(store.count, 2)
  assert.equal(page.results.value.total, 2)
  assert.deepEqual(
    page.results.value.items.map((row) => row.uuid),
    ['at-boundary', 'during-handshake'],
  )
  assert.equal(queries.length, 1)
})

test('重新登录清空旧筛选，忽略上次会话迟到的响应和推送', async (t) => {
  const { auth, stream, page, store, queries } = mount(t)
  await setImmediate()
  page.filters.value = { rule: 'old', namespace: 'old', priority: 'Warning' }
  page.timeRange.value = ['2026-01-01T00:00:00Z', '2026-01-02T00:00:00Z']
  page.searchAlerts()
  await setImmediate()
  auth.setLoggedIn(false)
  await nextTick()
  assert.ok(stream.closed)
  assert.equal(page.timeRange.value, undefined)
  assert.deepEqual(page.filters.value, { rule: '', namespace: '', priority: undefined })
  auth.setLoggedIn(true)
  await nextTick()
  assert.equal(connections.length, 2)
  connections[1].acknowledge()
  await setImmediate()
  assert.equal(queries.length, 3)
  queries[2].reply(empty)
  for (const query of queries.slice(0, 2)) query.reply({ ...empty, total: 50 })
  stream.send(alert('old', Date.now()))
  connections[1].send(alert('new', Date.now()))
  await setTimeout(250)
  assert.equal(store.count, 1)
  assert.equal(page.results.value.total, 1)
  assert.equal(page.latestAlert.value.uuid, 'new')
})

test('首次连接失败仍能查历史，自动重连不重复查询并保留同步提示', async (t) => {
  const { stream, page, queries } = mount(t, false)
  stream.onerror()
  stream.onerror()
  await setImmediate()
  assert.equal(queries.length, 1)
  queries[0].reply(empty)
  assert.equal(page.interrupted.value, true)
  stream.acknowledge()
  await setImmediate()
  assert.equal(page.streamStatus.value, '待同步')
  assert.equal(queries.length, 1)
})

test('突发 200 条只更新一次，慢响应不覆盖增量，重复事件不计数，不触发回查', async (t) => {
  const popup = t.mock.method(notification, 'error', () => {})
  const { store, stream, page, queries } = mount(t)
  await setImmediate()
  assert.equal(connections.length, 1)
  assert.equal(queries.length, 1)
  const end = Date.parse(queries[0].params.end)
  const events = Array.from({ length: 200 }, (_, i) =>
    alert(String(i), end + i, i < 60 ? 'Error' : i < 140 ? 'Warning' : 'Notice'),
  )
  let batches = 0
  store.onBatch(() => batches++)
  for (const item of events) stream.send(item)
  stream.send(events[0])
  queries[0].reply({ ...empty, items: [alert('old', end - 1)], total: 1, blueCount: 1 })
  await setTimeout(250)
  assert.equal(queries.length, 1)
  assert.equal(batches, 1)
  assert.equal(popup.mock.callCount(), 1)
  assert.equal(store.alerts.length, 50)
  assert.equal(store.count, 201)
  assert.deepEqual(page.results.value, {
    items: events.slice(-10).reverse(),
    total: 201,
    redCount: 60,
    orangeCount: 80,
    blueCount: 61,
  })
  assert.equal(page.latestAlert.value.uuid, '199')
})

test('遵守已提交的规则、级别和 OPA 命名空间，固定时段不接收增量', async (t) => {
  const { stream, page, queries } = mount(t)
  await setImmediate()
  queries[0].reply(empty)
  page.filters.value = { rule: '  Read  ', namespace: 'app', priority: 'Notice' }
  page.searchAlerts()
  await setImmediate()
  queries[1].reply(empty)
  const end = Date.parse(queries[1].params.end)
  page.filters.value.rule = 'unsaved'
  const example = { ...alert('opa', end), source: 'opa', outputFields: { 'opa.target': 'app/foo' } }
  stream.send({ ...example, uuid: 'old', timeMs: end - 1 })
  stream.send({ ...example, uuid: 'other', outputFields: { 'opa.target': 'app2/foo' } })
  stream.send({ ...example, uuid: 'debug', priority: 'Debug' })
  stream.send({ ...example, uuid: 'unrelated', rule: 'write' })
  stream.send({ ...example, rule: '', ruleCn: 'READ' })
  await setTimeout(250)
  assert.equal(page.results.value.total, 1)
  assert.equal(page.latestAlert.value.uuid, 'opa')
  page.timeRange.value = ['2026-01-01T00:00:00Z', '2026-01-02T00:00:00Z']
  page.searchAlerts()
  await setImmediate()
  queries[2].reply(empty)
  stream.send({ ...example, uuid: 'fixed', rule: 'unsaved' })
  await setTimeout(250)
  assert.equal(page.results.value.total, 0)
  assert.equal(queries.length, 3)
})

test('翻页固定边界，断线提示手动同步，离开页面和退出登录后释放订阅', async (t) => {
  const { stream, page, store, scope, queries } = mount(t)
  await setImmediate()
  queries[0].reply({ ...empty, total: 12, blueCount: 12 })
  const end = Date.parse(queries[0].params.end)
  stream.send(alert('first', end))
  await setTimeout(250)
  const paging = page.changeAlertPage(2)
  await setImmediate()
  assert.equal(Date.parse(queries[1].params.end), end + 1)
  assert.equal(queries[1].params.includeSummary, false)
  stream.send(alert('second', end + 1))
  await setTimeout(250)
  queries[1].reply({ items: [alert('history', end - 1)] })
  await paging
  assert.equal(page.pendingCount.value, 1)
  assert.equal(page.results.value.total, 13)
  assert.equal(page.latestAlert.value.uuid, 'history')
  stream.onerror()
  await nextTick()
  stream.dispatchEvent(new Event('connected'))
  await nextTick()
  assert.equal(page.interrupted.value, true)
  assert.equal(queries.length, 2)
  page.showLatest()
  await setImmediate()
  assert.equal(queries[2].params.start, queries[0].params.start)
  queries[2].reply(empty)
  await setImmediate()
  assert.equal(page.currentPage.value, 1)
  assert.equal(page.pendingCount.value, 0)
  assert.equal(page.interrupted.value, false)
  scope.stop()
  stream.send(alert('after', Date.now()))
  await setTimeout(250)
  assert.equal(page.results.value.total, 0)
  assert.equal(store.count, 15)
  stream.send(alert('cancel', Date.now()))
  store.disconnect()
  await setTimeout(250)
  assert.equal(store.count, 0)
  assert.ok(stream.closed)
})
