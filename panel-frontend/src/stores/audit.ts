import { computed, ref, shallowRef } from 'vue'
import { defineStore } from 'pinia'
import { notification } from 'ant-design-vue'
import { getAuditStreamUrl, searchAuditAlerts, type AuditAlert } from '@/api/auditController'
import { formatAuditTime, getPriorityColor, isHighRisk } from '@/utils/audit'
import {
  createAuditBatcher,
  emptyAlertPage,
  mergeAlertPages,
  recentWindow,
  summarizeAlerts,
} from '@/utils/auditLive'

/** 铃铛下拉/预览保留的最大条数 */
const MAX_PREVIEW = 50
const HANDSHAKE_TIMEOUT_MS = 10_000

export const useAuditStore = defineStore('audit', () => {
  const preview = shallowRef(emptyAlertPage())
  const alerts = computed(() => preview.value.items)
  const count = computed(() => preview.value.total ?? 0)
  const connected = ref(false)
  const snapshotStarted = ref(false)
  let eventSource: EventSource | null = null
  let handshakeTimer: ReturnType<typeof setTimeout> | undefined
  let snapshotEnd = 0
  let initial: {
    range: ReturnType<typeof recentWindow>
    response: ReturnType<typeof searchAuditAlerts>
  } | null = null

  // 直接打开告警页时复用布局正在加载的首页，不再重复查询列表和汇总。
  const pendingSnapshot = () => initial && { ...initial, delta: preview.value }

  // 同一次登录仅初始化一次。断线重连时不重复查询 ClickHouse。
  const init = async (boundaryMs = Date.now()) => {
    if (snapshotStarted.value) return
    clearTimeout(handshakeTimer)
    snapshotEnd = boundaryMs
    const range = recentWindow(snapshotEnd)
    const request = { range, response: searchAuditAlerts({ ...range, limit: MAX_PREVIEW }) }
    initial = request
    snapshotStarted.value = true
    try {
      const { data } = await request.response
      if (initial === request && data.code === 0) {
        preview.value = mergeAlertPages(data.data, preview.value, MAX_PREVIEW)
      }
    } catch (error) {
      console.error('加载审计告警失败:', error)
    } finally {
      if (initial === request) initial = null
    }
  }

  const listeners = new Set<(items: AuditAlert[]) => void>()
  function onBatch(listener: (items: AuditAlert[]) => void) {
    listeners.add(listener)
    return () => listeners.delete(listener)
  }

  const batcher = createAuditBatcher((items) => {
    const fresh = items.filter((item) => item.timeMs >= snapshotEnd)
    if (!fresh.length) return
    const delta = summarizeAlerts(fresh)
    preview.value = mergeAlertPages(preview.value, delta, MAX_PREVIEW)
    for (const listener of listeners) listener(fresh)

    // 同批告警只弹一次，优先展示高危事件，避免突发时创建大量通知组件。
    const red = fresh.find((item) => isHighRisk(item.priority))
    const alert = red ?? fresh.find((item) => getPriorityColor(item.priority) === 'orange')
    if (!alert) return
    const title = alert.ruleCn || alert.rule
    const risks = (delta.redCount ?? 0) + (delta.orangeCount ?? 0)
    const message = risks > 1 ? `${title} 等 ${risks} 条红色或橙色告警` : title
    if (red) {
      notification.error({
        message,
        description: `${alert.namespace || '-'} · ${alert.subjectName || '-'}\n${alert.output}`,
        duration: 6,
      })
    } else {
      notification.warning({
        message,
        description:
          alert.source === 'opa'
            ? `${formatAuditTime(alert.timeMs, alert.time)}\n${alert.output}`
            : formatAuditTime(alert.timeMs, alert.time),
        duration: 4,
      })
    }
  })

  /** 建立 SSE 连接（幂等） */
  const connect = () => {
    if (eventSource || snapshotStarted.value) return
    try {
      const source = new EventSource(getAuditStreamUrl(), { withCredentials: true })
      eventSource = source
      // 等后端确认订阅再取快照。流不可用时仍允许用户查询，并在页面提示同步。
      handshakeTimer = setTimeout(() => void init(), HANDSHAKE_TIMEOUT_MS)
      source.addEventListener('connected', (event) => {
        if (source !== eventSource) return
        connected.value = true
        const boundary = Number((event as MessageEvent).data)
        // 兼容旧版本后端的 connected: ok。
        void init(Number.isSafeInteger(boundary) && boundary > 0 ? boundary : Date.now())
      })
      source.addEventListener('audit', (event) => {
        if (source !== eventSource) return
        try {
          const alert = JSON.parse((event as MessageEvent).data) as AuditAlert
          batcher.push(alert)
        } catch (error) {
          console.error('解析审计推送失败:', error)
        }
      })
      source.onerror = () => {
        if (source !== eventSource) return
        connected.value = false
        void init()
      }
    } catch (error) {
      console.error('建立审计告警 SSE 连接失败:', error)
      void init()
    }
  }

  /** 关闭 SSE 连接 */
  const disconnect = () => {
    clearTimeout(handshakeTimer)
    if (eventSource) {
      eventSource.close()
      eventSource = null
    }
    initial = null
    snapshotStarted.value = false
    batcher.reset()
    preview.value = emptyAlertPage()
    connected.value = false
  }

  return {
    alerts,
    count,
    connected,
    snapshotStarted,
    pendingSnapshot,
    onBatch,
    connect,
    disconnect,
  }
})
