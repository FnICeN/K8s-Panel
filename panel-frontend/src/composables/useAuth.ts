import { h, ref } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { getDeviceCode, logout, pollToken } from '@/api/authController'
import { useAuthStore } from '@/stores/auth'

const loading = ref(false)
const error = ref<string | null>(null)

const keycloakLogoutUrl = '/api/auth/keycloak-logout'

export async function logoutWithKeycloak() {
  const authStore = useAuthStore()
  // 在点击事件中预先打开标签页，等本地退出成功再导航，避免异步请求后被拦截。
  const tab = window.open('about:blank', '_blank')
  if (tab) tab.opener = null
  try {
    const { data } = await logout()
    // 本地会话可能已经过期，此时浏览器仍然需要注销 Keycloak。
    if (data.code !== 40100 && !(data.code === 0 && data.data === true)) {
      tab?.close()
      return
    }
  } catch {
    tab?.close()
    message.error('集控台退出失败，请重试')
    return
  }
  authStore.setLoggedIn(false)
  if (tab && !tab.closed) {
    tab.location.replace(new URL(keycloakLogoutUrl, window.location.origin).href)
    message.info('已退出集控台，请在 Keycloak 页面确认注销')
  } else {
    Modal.info({
      title: '已退出集控台，请继续注销 Keycloak',
      content: h(
        'a',
        { href: keycloakLogoutUrl, target: '_blank', rel: 'noopener noreferrer' },
        '打开 Keycloak 注销页',
      ),
    })
  }
}

export function useAuth() {
  const startDeviceFlow = async () => {
    loading.value = true
    error.value = null
    try {
      const response = await getDeviceCode()
      if (response.data?.data) {
        return response.data.data
      } else {
        error.value = response.data?.msg || '获取认证信息失败'
        return null
      }
    } catch (err: unknown) {
      error.value = (err as Error).message || '网络错误'
      return null
    } finally {
      loading.value = false
    }
  }

  const pollForToken = async (_interval: number = 5) => {
    loading.value = true
    error.value = null
    try {
      const response = await pollToken()
      if (response.data?.data?.access_token) {
        return true
      } else if (response.data?.code === 0) {
        error.value = '认证失败或已过期'
        return false
      }
      return false
    } catch (err: unknown) {
      error.value = (err as Error).message || '网络错误'
      return false
    } finally {
      loading.value = false
    }
  }

  return {
    loading,
    error,
    startDeviceFlow,
    pollForToken,
  }
}
