import assert from 'node:assert/strict'
import { resolve } from 'node:path'
import { after, before, test } from 'node:test'
import { createServer } from 'vite'
import { createPinia, setActivePinia } from 'pinia'
import { message, Modal } from 'ant-design-vue'

let vite, request, logoutWithKeycloak, useAuthStore

before(async () => {
  vite = await createServer({
    configFile: false,
    resolve: { alias: { '@': resolve('src') } },
    server: { middlewareMode: true, watch: null, hmr: false },
    optimizeDeps: { noDiscovery: true },
  })
  request = (await vite.ssrLoadModule('/src/request.ts')).default
  useAuthStore = (await vite.ssrLoadModule('/src/stores/auth.ts')).useAuthStore
  logoutWithKeycloak = (await vite.ssrLoadModule('/src/composables/useAuth.ts')).logoutWithKeycloak
})

after(async () => {
  await vite.close()
})

function setup(t, response, blocked = false) {
  setActivePinia(createPinia())
  const auth = useAuthStore()
  auth.setLoggedIn(true)
  const tab = { location: { replace: t.mock.fn() }, close: t.mock.fn() }
  globalThis.window = { open: () => blocked ? null : tab, location: { origin: 'https://panel.test' } }
  t.after(() => { delete globalThis.window })
  for (const method of ['info', 'warning', 'error']) t.mock.method(message, method, () => {})
  const modal = t.mock.method(Modal, 'info', () => {})
  request.defaults.adapter = async (config) => {
    if (response instanceof Error) throw response
    return { config, request: { responseURL: '/api/auth/logout' }, data: response }
  }
  return { auth, tab, modal }
}

for (const code of [0, 40100]) {
  test(`本地退出返回 ${code} 时仍由浏览器导航到 Keycloak`, async (t) => {
    const { auth, tab } = setup(t, { code, data: code === 0 })
    await logoutWithKeycloak()
    assert.equal(auth.isLoggedIn, false)
    assert.equal(message.warning.mock.callCount(), 0)
    assert.equal(tab.opener, null)
    assert.deepEqual(tab.location.replace.mock.calls[0].arguments, ['https://panel.test/api/auth/keycloak-logout'])
  })
}

test('新标签页被拦截时保留手动注销链接', async (t) => {
  const { modal } = setup(t, { code: 0, data: true }, true)
  await logoutWithKeycloak()
  assert.equal(modal.mock.calls[0].arguments[0].content.props.href, '/api/auth/keycloak-logout')
})

test('退出请求失败时关闭空白页并保留重试入口', async (t) => {
  const { auth, tab } = setup(t, new Error('offline'))
  await logoutWithKeycloak()
  assert.equal(auth.isLoggedIn, true)
  assert.equal(tab.close.mock.callCount(), 1)
  assert.equal(tab.location.replace.mock.callCount(), 0)
})
