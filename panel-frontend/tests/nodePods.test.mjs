// Run from panel-frontend with node --test tests/nodePods.test.mjs
import assert from 'node:assert/strict'
import { resolve } from 'node:path'
import { after, before, test } from 'node:test'
import { setImmediate } from 'node:timers/promises'
import { createServer } from 'vite'
import vue from '@vitejs/plugin-vue'
import { createPinia } from 'pinia'
import { createRenderer, reactive, ssrContextKey } from 'vue'
import { routeLocationKey, routerKey } from 'vue-router'
import { Modal, message } from 'ant-design-vue'

let vite, component, request, originalAdapter, hadWindow, originalWindow

before(async () => {
  vite = await createServer({
    configFile: false,
    plugins: [vue()],
    resolve: { alias: { '@': resolve('src') } },
    server: { middlewareMode: true, watch: null, hmr: false },
    optimizeDeps: { noDiscovery: true },
  })
  component = (await vite.ssrLoadModule('/src/pages/cluster/NodeSpec.vue')).default
  request = (await vite.ssrLoadModule('/src/request.ts')).default
  originalAdapter = request.defaults.adapter
  hadWindow = Object.prototype.hasOwnProperty.call(globalThis, 'window')
  originalWindow = globalThis.window
  if (!hadWindow) {
    globalThis.window = { location: { pathname: '/user/login' } }
  }
})

after(async () => {
  if (hadWindow) globalThis.window = originalWindow
  else delete globalThis.window
  await vite.close()
})

const flush = async () => {
  await setImmediate()
  await setImmediate()
}

function mountPage(t, initialNode = 'node-a') {
  const route = reactive({ params: { name: initialNode } })
  const pushed = []
  const router = { push: (path) => pushed.push(path) }
  const queries = []
  request.defaults.adapter = (config) =>
    new Promise((resolveQuery, rejectQuery) => {
      queries.push({
        url: config.url,
        method: config.method,
        params: config.params,
        reply: (data) =>
          resolveQuery({
            config,
            data,
            status: 200,
            statusText: 'OK',
            headers: {},
            request: { responseURL: '' },
          }),
        fail: (error) => rejectQuery(error),
      })
    })
  const renderer = createRenderer({
    createComment: () => ({}),
    insert() {},
    remove() {},
  })
  let page
  const app = renderer
    .createApp({
      setup() {
        page = component.setup({}, { expose() {} })
        return () => null
      },
    })
    .use(createPinia())
    .provide(ssrContextKey, {})
    .provide(routeLocationKey, route)
    .provide(routerKey, router)
  app.mount({})
  t.after(() => {
    app.unmount()
    request.defaults.adapter = originalAdapter
  })
  return { page, route, pushed, queries }
}

const queryPaths = (queries, suffix) => queries.filter((query) => query.url.endsWith(suffix))
const queryUrl = (queries, url) => queries.filter((query) => query.url === url)
const pod = (namespace, name, overrides = {}) => ({
  metadata: { namespace, name, creationTimestamp: '2026-01-02T03:04:05Z' },
  status: {
    phase: 'Running',
    podIP: '10.0.0.8',
    containerStatuses: [
      { ready: true, restartCount: 1 },
      { ready: false, restartCount: 2 },
    ],
  },
  ...overrides,
})

test('仅首次打开 Pods 时加载，按节点复用成功结果（含空列表）并防并发重复', async (t) => {
  const { page, route, queries } = mountPage(t)
  await flush()
  assert.equal(queryUrl(queries, '/cluster/nodes/node-a').length, 1)
  assert.equal(queryPaths(queries, '/nodes/node-a/pods').length, 0)
  queries[0].reply({ code: 0, data: { kind: 'Node', metadata: { name: 'node-a' } } })
  await flush()

  page.activeTab.value = 'pods'
  await flush()
  const podsQueries = queryPaths(queries, '/nodes/node-a/pods')
  assert.equal(podsQueries.length, 1)
  assert.equal(podsQueries[0].method, 'get')
  assert.deepEqual(podsQueries[0].params, {})
  // 重复触发（手动刷新/并发）不应发出第二个相同节点的请求。
  page.loadPods(true)
  page.ensurePodsLoaded()
  assert.equal(queryPaths(queries, '/nodes/node-a/pods').length, 1)

  podsQueries[0].reply({ code: 0, data: { kind: 'PodList', items: [] } })
  await flush()
  assert.deepEqual(page.pods.value, [])
  assert.equal(page.podsError.value, '')
  assert.equal(page.podsLoading.value, false)

  // 切走再切回，空列表成功结果也复用，不再请求。
  page.activeTab.value = 'overview'
  await flush()
  page.activeTab.value = 'pods'
  await flush()
  assert.equal(queryPaths(queries, '/nodes/node-a/pods').length, 1)

  // 路由切到节点 B 后清理旧视图并按 B 加载，切回 A 复用 A 的缓存。
  route.params.name = 'node-b'
  await flush()
  assert.equal(queryUrl(queries, '/cluster/nodes/node-b').length, 1)
  assert.equal(queryPaths(queries, '/nodes/node-b/pods').length, 1)
  assert.deepEqual(page.pods.value, [])
  route.params.name = 'node-a'
  await flush()
  assert.equal(queryPaths(queries, '/nodes/node-a/pods').length, 1)
})

test('Pods 页手动刷新只查 Pods，其它页保留原有刷新逻辑', async (t) => {
  const { page, pushed, queries } = mountPage(t)
  await flush()
  queryUrl(queries, '/cluster/nodes/node-a')[0].reply({
    code: 0,
    data: { metadata: { name: 'node-a' } },
  })
  await flush()
  page.activeTab.value = 'pods'
  await flush()
  const firstPods = queryPaths(queries, '/nodes/node-a/pods')[0]
  firstPods.reply({
    code: 0,
    data: {
      items: [
        pod('ns-a', 'web', { spec: { containers: [{ name: 'a' }, { name: 'b' }, { name: 'c' }] } }),
        pod('ns-b', 'web'),
      ],
    },
  })
  await flush()

  // 跨命名空间同名 Pod 行键不同，列数据计算与详情跳转正确。
  assert.equal(page.getPodRowKey(page.pods.value[0]), 'ns-a/web')
  assert.equal(page.getPodRowKey(page.pods.value[1]), 'ns-b/web')
  assert.notEqual(page.getPodRowKey(page.pods.value[0]), page.getPodRowKey(page.pods.value[1]))
  assert.equal(page.getReadyContainers(page.pods.value[0]), '1 / 3')
  assert.equal(page.getReadyContainers(page.pods.value[1]), '1 / 2')
  assert.equal(
    page.getReadyContainers({
      metadata: { namespace: 'ns-c', name: 'pending' },
      spec: { containers: [{ name: 'x' }, { name: 'y' }] },
      status: { phase: 'Pending' },
    }),
    '0 / 2',
  )
  assert.equal(page.getRestartCount(page.pods.value[0]), 3)
  assert.equal(page.getPodStatusColor(page.pods.value[0]), 'green')
  assert.equal(page.podsPagination.pageSize, 20)
  page.handlePodClick(page.pods.value[0])
  assert.deepEqual(pushed, ['/pods/ns-a/web'])
  page.handlePodsTableChange({ current: 2 })
  assert.equal(page.podsPagination.current, 2)

  const nodeQueriesBefore = queryUrl(queries, '/cluster/nodes/node-a').length
  const podsQueriesBefore = queryPaths(queries, '/nodes/node-a/pods').length
  page.handleRefresh()
  await flush()
  assert.equal(queryUrl(queries, '/cluster/nodes/node-a').length, nodeQueriesBefore)
  assert.equal(queryPaths(queries, '/nodes/node-a/pods').length, podsQueriesBefore + 1)
  // 刷新中再次点击不重复请求。
  page.handleRefresh()
  assert.equal(queryPaths(queries, '/nodes/node-a/pods').length, podsQueriesBefore + 1)
  queryPaths(queries, '/nodes/node-a/pods')[podsQueriesBefore].reply({
    code: 0,
    data: { items: [pod('ns-a', 'web')] },
  })
  await flush()
  assert.equal(page.pods.value.length, 1)
  assert.equal(page.podsPagination.current, 1)

  page.activeTab.value = 'yaml'
  await flush()
  assert.equal(queryPaths(queries, '/nodes/node-a/all').length, 1)
  queryPaths(queries, '/nodes/node-a/all')[0].reply({ code: 0, data: 'kind: Node' })
  await flush()
  const nodeCountBefore = queryUrl(queries, '/cluster/nodes/node-a').length
  page.handleRefresh()
  await flush()
  assert.equal(queryUrl(queries, '/cluster/nodes/node-a').length, nodeCountBefore + 1)
  assert.equal(queryPaths(queries, '/nodes/node-a/all').length, 2)
  assert.equal(queryPaths(queries, '/nodes/node-a/pods').length, podsQueriesBefore + 1)
})

test('Pods 权限失败展示错误与重试，不触及其他节点或列表回退请求', async (t) => {
  t.mock.method(console, 'error', () => {})
  const { page, pushed, queries } = mountPage(t)
  await flush()
  queryUrl(queries, '/cluster/nodes/node-a')[0].reply({
    code: 0,
    data: { metadata: { name: 'node-a' } },
  })
  await flush()
  page.activeTab.value = 'pods'
  await flush()
  const podsQueries = queryPaths(queries, '/nodes/node-a/pods')
  assert.equal(podsQueries.length, 1)
  podsQueries[0].fail(
    Object.assign(new Error('No permission to access Kubernetes resource'), {
      response: { status: 403, data: { code: 40300 } },
    }),
  )
  await flush()
  assert.match(page.podsError.value, /无权限/)
  assert.equal(page.podsLoading.value, false)
  assert.deepEqual(page.pods.value, [])
  const allPathCount = queries.length
  await flush()
  assert.equal(queries.length, allPathCount)
  assert.ok(queries.every((query) => query.url.startsWith('/cluster/nodes/node-a')))
  assert.equal(queryPaths(queries, '/nodes/node-a/pods').length, 1)
  assert.deepEqual(pushed, [])

  // 失败状态切走再切回不会自动重复请求，重试按钮才发起第二次请求。
  page.activeTab.value = 'overview'
  await flush()
  page.activeTab.value = 'pods'
  await flush()
  assert.equal(queryPaths(queries, '/nodes/node-a/pods').length, 1)
  page.loadPods(true)
  await flush()
  const retryQuery = queryPaths(queries, '/nodes/node-a/pods')[1]
  assert.ok(retryQuery)
  retryQuery.reply({ code: 0, data: { items: [pod('ns-a', 'web')] } })
  await flush()
  assert.equal(page.podsError.value, '')
  assert.equal(page.pods.value.length, 1)
})

test('路由切节点清理旧状态，迟到的旧响应不覆盖新节点', async (t) => {
  const { page, route, queries } = mountPage(t)
  await flush()
  const nodeAQuery = queryUrl(queries, '/cluster/nodes/node-a')[0]
  page.activeTab.value = 'pods'
  await flush()
  const podsAQuery = queryPaths(queries, '/nodes/node-a/pods')[0]
  assert.ok(nodeAQuery)
  assert.ok(podsAQuery)
  page.podsPagination.current = 2

  route.params.name = 'node-b'
  await flush()
  assert.equal(page.nodeName.value, 'node-b')
  assert.equal(page.podsPagination.current, 1)
  assert.deepEqual(page.pods.value, [])

  const nodeBQuery = queryUrl(queries, '/cluster/nodes/node-b')[0]
  const podsBQuery = queryPaths(queries, '/nodes/node-b/pods')[0]
  assert.ok(nodeBQuery)
  assert.ok(podsBQuery)

  // B 先返回，随后 A 的旧响应才到达：不得覆盖 B 的节点信息与 Pods 状态。
  nodeBQuery.reply({ code: 0, data: { metadata: { name: 'node-b' } } })
  podsBQuery.reply({ code: 0, data: { items: [pod('ns-b', 'api')] } })
  await flush()
  assert.equal(page.nodeData.value.metadata?.name, 'node-b')
  assert.deepEqual(
    page.pods.value.map((item) => item.metadata?.name),
    ['api'],
  )
  assert.equal(page.podsLoading.value, false)

  nodeAQuery.reply({ code: 0, data: { metadata: { name: 'node-a' } } })
  podsAQuery.reply({ code: 0, data: { items: [pod('ns-a', 'old')] } })
  await flush()
  assert.equal(page.nodeData.value.metadata?.name, 'node-b')
  assert.deepEqual(
    page.pods.value.map((item) => item.metadata?.name),
    ['api'],
  )
  assert.equal(page.podsError.value, '')

  // 切回 A：使用 A 已成功返回的缓存，不再重复发出 Pods 请求。
  route.params.name = 'node-a'
  await flush()
  assert.deepEqual(
    page.pods.value.map((item) => item.metadata?.name),
    ['old'],
  )
  assert.equal(queryPaths(queries, '/nodes/node-a/pods').length, 1)
})

test('旧节点 Pods 请求在切节点后失败也不污染新节点', async (t) => {
  t.mock.method(console, 'error', () => {})
  const { page, route, queries } = mountPage(t)
  await flush()
  queryUrl(queries, '/cluster/nodes/node-a')[0].reply({
    code: 0,
    data: { metadata: { name: 'node-a' } },
  })
  await flush()
  page.activeTab.value = 'pods'
  await flush()
  const podsAQuery = queryPaths(queries, '/nodes/node-a/pods')[0]
  route.params.name = 'node-b'
  await flush()
  const nodeBQuery = queryUrl(queries, '/cluster/nodes/node-b')[0]
  const podsBQuery = queryPaths(queries, '/nodes/node-b/pods')[0]
  podsAQuery.fail(Object.assign(new Error('forbidden'), { response: { status: 403 } }))
  nodeBQuery.reply({ code: 0, data: { metadata: { name: 'node-b' } } })
  await flush()
  assert.equal(page.podsError.value, '')
  assert.equal(page.podsLoading.value, true)
  podsBQuery.reply({ code: 0, data: { items: [pod('ns-b', 'api')] } })
  await flush()
  assert.equal(page.podsError.value, '')
  assert.equal(page.pods.value.length, 1)
  assert.equal(page.podsLoading.value, false)
})

test('节点变更刷新只更新节点并失效 YAML，不重查 Pods', async (t) => {
  t.mock.method(console, 'error', () => {})
  t.mock.method(message, 'success', () => {})
  t.mock.method(message, 'error', () => {})
  t.mock.method(message, 'warning', () => {})
  const confirmCalls = []
  t.mock.method(Modal, 'confirm', (config) => {
    const modal = { destroy: () => {}, config }
    confirmCalls.push(modal)
    return modal
  })
  const { page, queries } = mountPage(t)
  await flush()
  queryUrl(queries, '/cluster/nodes/node-a')[0].reply({
    code: 0,
    data: { metadata: { resourceVersion: 'rv1' }, spec: { unschedulable: false } },
  })
  await flush()

  page.activeTab.value = 'yaml'
  await flush()
  queryUrl(queries, '/cluster/nodes/node-a/all')[0].reply({ code: 0, data: 'kind: Node rv1' })
  await flush()
  page.activeTab.value = 'pods'
  await flush()
  queryPaths(queries, '/nodes/node-a/pods')[0].reply({
    code: 0,
    data: { items: [pod('ns-a', 'web')] },
  })
  await flush()
  assert.equal(page.pods.value.length, 1)
  assert.equal(page.yamlContent.value, 'kind: Node rv1')

  const nodeGetsBefore = queryUrl(queries, '/cluster/nodes/node-a').length
  const podsCountBefore = queryPaths(queries, '/nodes/node-a/pods').length
  const yamlCountBefore = queryPaths(queries, '/nodes/node-a/all').length

  // 禁入成功：刷新节点数据、失效 YAML，不额外请求 Pods。
  const previewPromise = page.handleCordon()
  await flush()
  const schedQueries = queryPaths(queries, '/nodes/node-a/schedulability')
  assert.equal(schedQueries.length, 1)
  assert.deepEqual(schedQueries[0].params, { dryRun: true })
  schedQueries[0].reply({
    code: 0,
    data: { metadata: { resourceVersion: 'rv1' }, spec: { unschedulable: true } },
  })
  await previewPromise
  await flush()
  assert.equal(confirmCalls.length, 1)
  const onOkPromise = confirmCalls[0].config.onOk()
  await flush()
  assert.equal(queryPaths(queries, '/nodes/node-a/schedulability').length, 2)
  assert.deepEqual(queryPaths(queries, '/nodes/node-a/schedulability')[1].params, { dryRun: false })
  queryPaths(queries, '/nodes/node-a/schedulability')[1].reply({
    code: 0,
    data: { metadata: { resourceVersion: 'rv2' }, spec: { unschedulable: true } },
  })
  await onOkPromise
  await flush()
  assert.equal(queryUrl(queries, '/cluster/nodes/node-a').length, nodeGetsBefore + 1)
  assert.equal(queryPaths(queries, '/nodes/node-a/pods').length, podsCountBefore)
  assert.equal(queryPaths(queries, '/nodes/node-a/all').length, yamlCountBefore)
  assert.equal(page.yamlContent.value, '')
  queryUrl(queries, '/cluster/nodes/node-a')[nodeGetsBefore].reply({
    code: 0,
    data: { metadata: { resourceVersion: 'rv2' }, spec: { unschedulable: true } },
  })
  await flush()
  assert.equal(page.nodeData.value.metadata?.resourceVersion, 'rv2')

  // 40900 冲突同样刷新节点、不查 Pods。
  const conflictPreview = page.handleCordon()
  await flush()
  queryPaths(queries, '/nodes/node-a/schedulability')[2].reply({
    code: 0,
    data: { metadata: { resourceVersion: 'rv2' }, spec: { unschedulable: false } },
  })
  await conflictPreview
  await flush()
  assert.equal(confirmCalls.length, 2)
  const conflictOk = confirmCalls[1].config.onOk()
  await flush()
  assert.equal(queryPaths(queries, '/nodes/node-a/schedulability').length, 4)
  queryPaths(queries, '/nodes/node-a/schedulability')[3].reply({ code: 40900, msg: 'conflict' })
  await conflictOk
  await flush()
  assert.equal(queryUrl(queries, '/cluster/nodes/node-a').length, nodeGetsBefore + 2)
  assert.equal(queryPaths(queries, '/nodes/node-a/pods').length, podsCountBefore)
  assert.equal(page.yamlContent.value, '')

  // 注解 updated 使用同一节点变更刷新逻辑：更新节点、失效 YAML、不查 Pods。
  page.yamlContent.value = 'stale-yaml'
  page.refreshNodeAfterMutation()
  await flush()
  assert.equal(queryUrl(queries, '/cluster/nodes/node-a').length, nodeGetsBefore + 3)
  assert.equal(queryPaths(queries, '/nodes/node-a/pods').length, podsCountBefore)
  assert.equal(page.yamlContent.value, '')
})

test('路由切节点关闭旧确认弹窗与注解编辑，旧操作不会提交到新节点', async (t) => {
  t.mock.method(console, 'error', () => {})
  t.mock.method(message, 'success', () => {})
  t.mock.method(message, 'error', () => {})
  let destroyCalls = 0
  const confirmCalls = []
  t.mock.method(Modal, 'confirm', (config) => {
    const modal = {
      destroy: () => {
        destroyCalls++
      },
      config,
    }
    confirmCalls.push(modal)
    return modal
  })
  const { page, route, queries } = mountPage(t)
  await flush()
  queryUrl(queries, '/cluster/nodes/node-a')[0].reply({
    code: 0,
    data: { metadata: { resourceVersion: 'rv1' }, spec: { unschedulable: false } },
  })
  await flush()

  page.annotationOpen.value = true
  const previewPromise = page.handleCordon()
  await flush()
  queryPaths(queries, '/nodes/node-a/schedulability')[0].reply({
    code: 0,
    data: { metadata: { resourceVersion: 'rv1' }, spec: { unschedulable: true } },
  })
  await previewPromise
  await flush()
  assert.equal(confirmCalls.length, 1)
  assert.equal(destroyCalls, 0)

  route.params.name = 'node-b'
  await flush()
  assert.equal(page.nodeName.value, 'node-b')
  assert.equal(page.annotationOpen.value, false)
  assert.equal(page.schedulabilityBusy.value, false)
  assert.equal(destroyCalls, 1)
  const queryCountBeforeOk = queries.length
  await confirmCalls[0].config.onOk()
  await flush()
  assert.equal(queries.length, queryCountBeforeOk)
  assert.equal(
    queries.filter((query) => query.url === '/cluster/nodes/node-b/schedulability').length,
    0,
  )
})

test('路由切节点后迟到的禁入试运行响应不再弹确认框', async (t) => {
  t.mock.method(console, 'error', () => {})
  let confirmCalls = 0
  t.mock.method(Modal, 'confirm', () => {
    confirmCalls++
    return { destroy: () => {} }
  })
  const { page, route, queries } = mountPage(t)
  await flush()
  queryUrl(queries, '/cluster/nodes/node-a')[0].reply({
    code: 0,
    data: { metadata: { resourceVersion: 'rv1' }, spec: { unschedulable: false } },
  })
  await flush()

  const previewPromise = page.handleCordon()
  await flush()
  const oldPreview = queryPaths(queries, '/nodes/node-a/schedulability')[0]
  assert.ok(oldPreview)
  route.params.name = 'node-b'
  await flush()
  oldPreview.reply({
    code: 0,
    data: { metadata: { resourceVersion: 'rv1' }, spec: { unschedulable: true } },
  })
  await previewPromise
  await flush()
  assert.equal(confirmCalls, 0)
  assert.equal(page.schedulabilityBusy.value, false)
  assert.equal(page.nodeName.value, 'node-b')
  assert.equal(
    queries.filter((query) => query.params?.dryRun === false).length,
    0,
  )
})

test('Pods 刷新失权清除已显示数据与缓存，Axios 字符串 code 不覆盖 HTTP 状态', async (t) => {
  t.mock.method(console, 'error', () => {})
  t.mock.method(message, 'warning', () => {})
  const cases = [
    { label: 'HTTP 401', fail: { status: 401 }, expected: /登录/ },
    {
      label: 'HTTP 403 + Axios 字符串 code',
      fail: { status: 403, axiosCode: 'ERR_BAD_REQUEST' },
      expected: /无权限/,
    },
    {
      label: '业务码 40100',
      reply: { code: 40100, msg: 'login expired' },
      expected: /登录/,
    },
    {
      label: '业务码 40101',
      reply: { code: 40101, msg: 'no auth' },
      expected: /无权限/,
    },
    {
      label: '业务码 40300',
      reply: { code: 40300, msg: 'forbidden' },
      expected: /无权限/,
    },
  ]
  for (const item of cases) {
    await t.test(item.label, async (t) => {
      const { page, route, queries } = mountPage(t)
      await flush()
      queryUrl(queries, '/cluster/nodes/node-a')[0].reply({
        code: 0,
        data: { metadata: { resourceVersion: 'rv1' } },
      })
      await flush()
      page.activeTab.value = 'pods'
      await flush()
      let podsQueries = queryPaths(queries, '/nodes/node-a/pods')
      assert.equal(podsQueries.length, 1)
      podsQueries[0].reply({ code: 0, data: { items: [pod('ns-a', 'stale')] } })
      await flush()
      assert.equal(page.pods.value.length, 1)
      assert.equal(page.podsCache.has('node-a'), true)

      page.handleRefresh()
      await flush()
      podsQueries = queryPaths(queries, '/nodes/node-a/pods')
      assert.equal(podsQueries.length, 2)
      if (item.reply) {
        podsQueries[1].reply(item.reply)
      } else {
        podsQueries[1].fail({
          message: 'Request failed',
          code: item.fail.axiosCode,
          response: { status: item.fail.status },
        })
      }
      await flush()
      assert.match(page.podsError.value, item.expected)
      assert.equal(page.podsLoading.value, false)
      assert.deepEqual(page.pods.value, [])
      assert.equal(page.podsCache.has('node-a'), false)

      // 切走再切回：失权前的数据不能复现，需要重新请求。
      route.params.name = 'node-b'
      await flush()
      route.params.name = 'node-a'
      await flush()
      assert.deepEqual(page.pods.value, [])
      const afterSwitch = queryPaths(queries, '/nodes/node-a/pods')
      assert.equal(afterSwitch.length, 3)
      afterSwitch[2].reply({ code: 0, data: { items: [pod('ns-a', 'fresh')] } })
      await flush()
      assert.deepEqual(
        page.pods.value.map((entry) => entry.metadata?.name),
        ['fresh'],
      )
    })
  }
})
