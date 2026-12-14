import type { AuditAlert, AuditAlertPage, AuditAlertSearchParams } from '@/api/auditController'
import { getPriorityColor } from './audit'

const BATCH_DELAY_MS = 200
const MAX_BATCH = 200
const MAX_RECENT_IDS = 1024

export function recentWindow(end = Date.now()) {
  return {
    start: new Date(end - 24 * 60 * 60 * 1000).toISOString(),
    end: new Date(end).toISOString(),
  }
}

/** 与 searchAlerts 的 [start, end) 快照衔接，只统计快照之后的推送。 */
export function liveFilter(query: AuditAlertSearchParams) {
  const cutoff = Date.parse(query.end)
  const rule = query.rule?.trim().toLowerCase()
  const namespace = query.namespace?.trim() ? query.namespace : undefined
  return (alert: AuditAlert) => {
    if (alert.timeMs < cutoff) return false
    if (query.priority && alert.priority !== query.priority) return false
    if (namespace && alert.namespace !== namespace) {
      const target = alert.source === 'opa' && alert.outputFields?.['opa.target']
      if (typeof target !== 'string' || !target.startsWith(namespace + '/')) return false
    }
    return (
      !rule ||
      !!(alert.rule?.toLowerCase().includes(rule) || alert.ruleCn?.toLowerCase().includes(rule))
    )
  }
}

export function emptyAlertPage(): AuditAlertPage {
  return { items: [], total: 0, redCount: 0, orangeCount: 0, blueCount: 0 }
}

/** 全量累加统计，内存只保留首页。也用于合并请求尚未返回时收到的增量。 */
export function mergeAlertPages(
  page: AuditAlertPage,
  delta: AuditAlertPage,
  limit: number,
): AuditAlertPage {
  return {
    items: delta.items.concat(page.items).slice(0, limit),
    total: (page.total ?? 0) + (delta.total ?? 0),
    redCount: (page.redCount ?? 0) + (delta.redCount ?? 0),
    orangeCount: (page.orangeCount ?? 0) + (delta.orangeCount ?? 0),
    blueCount: (page.blueCount ?? 0) + (delta.blueCount ?? 0),
  }
}

export function summarizeAlerts(items: AuditAlert[]): AuditAlertPage {
  let redCount = 0
  let orangeCount = 0
  for (const alert of items) {
    const color = getPriorityColor(alert.priority)
    if (color === 'red') redCount++
    if (color === 'orange') orangeCount++
  }
  // SSE 按 (time, uuid) 升序到达。直接反转，保留数据库的纳秒精度和 UUID 排序。
  return {
    items: items.slice().reverse(),
    total: items.length,
    redCount,
    orangeCount,
    blueCount: items.length - redCount - orangeCount,
  }
}

/** 首条消息启动一次性计时器。达到后端单批上限时立即提交，后台标签页也不会无限积压。 */
export function createAuditBatcher(deliver: (items: AuditAlert[]) => void) {
  const recentIds = new Set<string>()
  let pending: AuditAlert[] = []
  let timer: ReturnType<typeof setTimeout> | undefined

  function flush() {
    clearTimeout(timer)
    timer = undefined
    const batch = pending
    pending = []
    deliver(batch)
  }

  function push(alert: AuditAlert) {
    if (!alert?.uuid || !Number.isFinite(alert.timeMs) || recentIds.has(alert.uuid)) return
    recentIds.add(alert.uuid)
    if (recentIds.size > MAX_RECENT_IDS) recentIds.delete(recentIds.values().next().value!)
    pending.push(alert)
    if (pending.length === MAX_BATCH) flush()
    else if (timer === undefined) timer = setTimeout(flush, BATCH_DELAY_MS)
  }

  function reset() {
    clearTimeout(timer)
    timer = undefined
    pending = []
    recentIds.clear()
  }

  return { push, reset }
}
