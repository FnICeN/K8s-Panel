<script setup lang="ts">
import { ref, onMounted, h, watch, computed, reactive } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  getNode,
  getNodeAll,
  getNodePods,
  patchNodeAnnotation,
  patchNodeSchedulability,
} from '@/api/clusterController.ts'
import AnnotationEditorDialog from '@/components/AnnotationEditorDialog.vue'
import { Modal, message } from 'ant-design-vue'
import { getNodeDisplayName } from '@/utils/nodeDisplayName.ts'
import {
  InfoCircleOutlined,
  RedoOutlined,
  StopOutlined,
} from '@ant-design/icons-vue'

type PodsRequestError = Error & { code?: number }

const route = useRoute()
const router = useRouter()
const nodeName = ref(route.params.name as string)
const displayName = computed(() => getNodeDisplayName(nodeName.value))
const activeTab = ref('overview')
const loading = ref(true)
const nodeData = ref<API.NodeSpecResponse>({})
const yamlContent = ref('')
const yamlLoading = ref(false)
const schedulabilityBusy = ref(false)
const annotationOpen = ref(false)

const pods = ref<API.PodVO[]>([])
const podsLoading = ref(false)
const podsError = ref('')
const podsPagination = reactive({ current: 1, pageSize: 20, showSizeChanger: false })
// 仅当前页面组件实例内按节点复用成功结果（包括空列表），不跨页面共享。
const podsCache = new Map<string, API.PodVO[]>()
const podsRequests = new Map<string, Promise<void>>()
let nodeDataRequestSeq = 0
let yamlRequestSeq = 0
let cordonOperationSeq = 0
let pendingCordonConfirm: { destroy?: () => void } | null = null

const loadNodeData = async () => {
  const targetNode = nodeName.value
  const requestSeq = ++nodeDataRequestSeq
  try {
    loading.value = true
    const response = await getNode({ node_name: targetNode })
    if (requestSeq !== nodeDataRequestSeq || targetNode !== nodeName.value) return
    if (response.data.data) {
      nodeData.value = response.data.data
    }
  } catch (error) {
    if (requestSeq !== nodeDataRequestSeq || targetNode !== nodeName.value) return
    console.error('Failed to load node data:', error)
  } finally {
    if (requestSeq === nodeDataRequestSeq && targetNode === nodeName.value) {
      loading.value = false
    }
  }
}

onMounted(() => {
  loadNodeData()
})

const toNumericCode = (value: unknown): number | undefined => {
  if (typeof value === 'number' && Number.isFinite(value)) return value
  if (typeof value === 'string' && /^\d+$/.test(value)) return Number(value)
  return undefined
}

const getPodsErrorCode = (error: unknown): number | undefined => {
  if (!error || typeof error !== 'object') return undefined
  const candidate = error as {
    code?: unknown
    response?: { status?: unknown; data?: { code?: unknown } }
  }
  const businessCode = toNumericCode(candidate.response?.data?.code)
  if (businessCode !== undefined && businessCode !== 0) return businessCode
  // Axios 的 code 通常是字符串（如 ERR_BAD_REQUEST），不能覆盖 HTTP 状态。
  if (typeof candidate.code === 'number' && Number.isFinite(candidate.code)) {
    return candidate.code
  }
  if (typeof candidate.response?.status === 'number' && Number.isFinite(candidate.response.status)) {
    return candidate.response.status
  }
  return undefined
}

const isPodsAccessErrorCode = (code: number | undefined) =>
  code === 401 || code === 403 || code === 40100 || code === 40101 || code === 40300

const formatPodsError = (error: unknown) => {
  const code = getPodsErrorCode(error)
  if (code === 40300 || code === 403 || code === 40101) {
    return '无权限查看该节点的 Pods，请确认当前账号拥有 Pod 列表权限'
  }
  if (code === 40100 || code === 401) {
    return '登录状态已失效，请重新登录后重试'
  }
  return '加载节点 Pods 失败，请稍后重试'
}

const applyPodsResult = (targetNode: string, items: API.PodVO[]) => {
  if (nodeName.value !== targetNode) return
  pods.value = items
  podsError.value = ''
  if (
    podsPagination.current > 1 &&
    (podsPagination.current - 1) * podsPagination.pageSize >= items.length
  ) {
    podsPagination.current = 1
  }
}

const loadPods = (force = false): Promise<void> => {
  const targetNode = nodeName.value
  if (!targetNode) return Promise.resolve()

  const existing = podsRequests.get(targetNode)
  if (existing) {
    if (nodeName.value === targetNode) {
      podsLoading.value = true
      podsError.value = ''
      const cached = podsCache.get(targetNode)
      if (cached) pods.value = cached
    }
    return existing
  }

  if (!force && podsCache.has(targetNode)) {
    applyPodsResult(targetNode, podsCache.get(targetNode) as API.PodVO[])
    podsLoading.value = false
    return Promise.resolve()
  }

  if (nodeName.value === targetNode) {
    podsLoading.value = true
    podsError.value = ''
  }

  const request = (async () => {
    try {
      const response = await getNodePods({ node_name: targetNode })
      const body = response.data
      if (body?.code !== undefined && body.code !== 0) {
        const error = new Error(body.msg || '加载节点 Pods 失败') as PodsRequestError
        error.code = body.code
        throw error
      }
      const items = body?.data?.items ?? []
      podsCache.set(targetNode, items)
      applyPodsResult(targetNode, items)
    } catch (error) {
      console.error('Failed to load node pods:', error)
      const code = getPodsErrorCode(error)
      const accessError = isPodsAccessErrorCode(code)
      if (accessError) {
        podsCache.delete(targetNode)
      }
      if (nodeName.value === targetNode) {
        if (accessError) {
          pods.value = []
          podsPagination.current = 1
        }
        podsError.value = formatPodsError(error)
      }
    } finally {
      podsRequests.delete(targetNode)
      if (nodeName.value === targetNode) {
        podsLoading.value = false
      }
    }
  })()
  podsRequests.set(targetNode, request)
  return request
}

const ensurePodsLoaded = () => {
  const targetNode = nodeName.value
  if (!targetNode) return
  if (podsRequests.has(targetNode)) {
    loadPods()
    return
  }
  // 失败后保留错误与重试入口，避免切回标签页自动重复请求。
  if (podsError.value) return
  if (podsCache.has(targetNode)) {
    podsLoading.value = false
    applyPodsResult(targetNode, podsCache.get(targetNode) as API.PodVO[])
    return
  }
  loadPods()
}

const handlePodsTableChange = (pagination: { current?: number }) => {
  podsPagination.current = pagination.current || 1
}

const getPodNamespace = (pod: API.PodVO) => pod.metadata?.namespace || ''
const getPodRowKey = (pod: API.PodVO) =>
  `${pod.metadata?.namespace || ''}/${pod.metadata?.name || ''}`
const getPodPhase = (pod: API.PodVO) => pod.status?.phase
const getPodStatusColor = (pod: API.PodVO) => {
  switch (getPodPhase(pod)) {
    case 'Running':
      return 'green'
    case 'Pending':
      return 'gold'
    case 'Failed':
      return 'red'
    case 'Succeeded':
      return 'blue'
    default:
      return 'default'
  }
}
const getReadyContainers = (pod: API.PodVO) => {
  const containerStatuses = pod.status?.containerStatuses
  const ready = (containerStatuses || []).filter((c) => c?.ready).length
  const total = pod.spec?.containers?.length ?? containerStatuses?.length ?? 0
  return `${ready} / ${total}`
}
const getRestartCount = (pod: API.PodVO) => {
  const containerStatuses = pod.status?.containerStatuses
  if (!containerStatuses) return 0
  return containerStatuses.reduce((sum, c) => sum + (c?.restartCount || 0), 0)
}
const getPodIP = (pod: API.PodVO) => pod.status?.podIP || '-'
const getPodCreatedAt = (pod: API.PodVO) => pod.metadata?.creationTimestamp || '-'
const handlePodClick = (pod: API.PodVO) => {
  const namespace = pod.metadata?.namespace
  const name = pod.metadata?.name
  if (!namespace || !name) return
  router.push(`/pods/${encodeURIComponent(namespace)}/${encodeURIComponent(name)}`)
}

const podsEmptyText = computed(() => {
  if (podsError.value) return '加载失败，请重试'
  if (podsLoading.value) return '加载中...'
  return '该节点暂无 Pod'
})

const invalidateYaml = () => {
  yamlContent.value = ''
  yamlRequestSeq++
  yamlLoading.value = false
}

// 节点变更后的刷新：更新节点信息并失效 YAML，不重查 Pods。
const refreshNodeAfterMutation = () => {
  invalidateYaml()
  loadNodeData()
  if (activeTab.value === 'yaml') loadYamlData()
}

// 操作按钮处理函数
const handleRefresh = () => {
  if (activeTab.value === 'pods') {
    loadPods(true)
    return
  }
  refreshNodeAfterMutation()
}

const handleDescribe = () => {
  console.log('Describe clicked')
}

const closePendingCordonConfirm = () => {
  const modal = pendingCordonConfirm
  pendingCordonConfirm = null
  modal?.destroy?.()
}

const handleCordon = async () => {
  const targetNode = nodeName.value
  const resourceVersion = nodeData.value.metadata?.resourceVersion
  if (!resourceVersion) return
  const unschedulable = !nodeData.value.spec?.unschedulable
  const body = { unschedulable, resourceVersion }
  const operationSeq = ++cordonOperationSeq
  closePendingCordonConfirm()
  try {
    schedulabilityBusy.value = true
    const response = await patchNodeSchedulability(targetNode, body, true)
    if (operationSeq !== cordonOperationSeq || nodeName.value !== targetNode) return
    if (response.data.code !== 0 || !response.data.data) return
    const previewState = response.data.data.spec?.unschedulable ? '已禁入' : '可调度'
    let confirmModal: { destroy?: () => void } | null = null
    confirmModal = Modal.confirm({
      title: unschedulable ? '确认禁入节点' : '确认恢复节点调度',
      content: unschedulable
        ? `服务端试运行通过：${targetNode} 将变为${previewState}。禁入仅阻止常规新 Pod 调度，已有 Pod 不会迁移。`
        : `服务端试运行通过：${targetNode} 将变为${previewState}。确认恢复调度？`,
      onCancel() {
        if (pendingCordonConfirm === confirmModal) pendingCordonConfirm = null
      },
      async onOk() {
        if (pendingCordonConfirm === confirmModal) pendingCordonConfirm = null
        if (operationSeq !== cordonOperationSeq || nodeName.value !== targetNode) return
        try {
          const updated = await patchNodeSchedulability(targetNode, body, false)
          if (operationSeq !== cordonOperationSeq || nodeName.value !== targetNode) return
          if (updated.data.code === 40900) {
            refreshNodeAfterMutation()
            return
          }
          if (updated.data.code !== 0 || !updated.data.data) return
          message.success(unschedulable ? '节点已禁入' : '节点已恢复调度')
          refreshNodeAfterMutation()
        } catch (error) {
          if (operationSeq !== cordonOperationSeq || nodeName.value !== targetNode) return
          console.error('Node schedulability update failed:', error)
          message.error('节点调度状态更新失败')
        }
      },
    })
    pendingCordonConfirm = confirmModal
  } catch (error) {
    if (operationSeq !== cordonOperationSeq || nodeName.value !== targetNode) return
    console.error('Node schedulability preview failed:', error)
    message.error('节点调度状态试运行失败')
  } finally {
    if (operationSeq === cordonOperationSeq) schedulabilityBusy.value = false
  }
}

const getNodeStatus = (node: API.NodeSpecResponse) => {
  const condition = node.status?.conditions?.find((c) => c.type === 'Ready')
  return condition?.status === 'True' ? 'Ready' : 'NotReady'
}

const getNodeStatusColor = (node: API.NodeSpecResponse) => {
  const condition = node.status?.conditions?.find((c) => c.type === 'Ready')
  return condition?.status === 'True' ? 'green' : 'red'
}

const getNodeRole = (node: API.NodeSpecResponse) => {
  const labels = node.metadata?.labels
  if (labels && 'node-role.kubernetes.io/control-plane' in labels) {
    return 'control-plane'
  } else {
    return 'node'
  }
}

const loadYamlData = async () => {
  if (yamlContent.value && !yamlLoading.value) return

  const targetNode = nodeName.value
  const requestSeq = ++yamlRequestSeq
  try {
    yamlLoading.value = true
    const response = await getNodeAll({ node_name: targetNode })
    if (requestSeq !== yamlRequestSeq || targetNode !== nodeName.value) return
    if (response.data.data) {
      yamlContent.value = response.data.data
    }
  } catch (error) {
    if (requestSeq !== yamlRequestSeq || targetNode !== nodeName.value) return
    console.error('Failed to load YAML data:', error)
  } finally {
    if (requestSeq === yamlRequestSeq && targetNode === nodeName.value) {
      yamlLoading.value = false
    }
  }
}

watch(activeTab, (newTab) => {
  if (newTab === 'yaml') {
    loadYamlData()
  }
  if (newTab === 'pods') {
    ensurePodsLoaded()
  }
})

const handleNodeChange = (nextName: string) => {
  if (!nextName || nextName === nodeName.value) return
  cordonOperationSeq++
  closePendingCordonConfirm()
  annotationOpen.value = false
  schedulabilityBusy.value = false
  nodeName.value = nextName
  nodeDataRequestSeq++
  loading.value = true
  nodeData.value = {}
  invalidateYaml()
  pods.value = []
  podsLoading.value = false
  podsError.value = ''
  podsPagination.current = 1
  loadNodeData()
  if (activeTab.value === 'yaml') loadYamlData()
  if (activeTab.value === 'pods') ensurePodsLoaded()
}

watch(
  () => route.params.name,
  (newName) => {
    const nextName = Array.isArray(newName) ? (newName[0] ?? '') : ((newName as string) ?? '')
    handleNodeChange(nextName)
  },
)
</script>

<template>
  <div class="node-spec">
    <div class="node-header">
      <h2>{{ displayName }}</h2>
      <div class="node-actions">
        <a-button @click="handleRefresh" :loading="activeTab === 'pods' ? podsLoading : loading" :icon="h(RedoOutlined)">刷新</a-button>
        <a-button @click="handleDescribe" :icon="h(InfoCircleOutlined)">描述</a-button>
        <a-button @click="handleCordon" :loading="schedulabilityBusy" :disabled="!nodeData.metadata?.resourceVersion" :icon="h(StopOutlined)">
          {{ nodeData.spec?.unschedulable ? '恢复调度' : '禁入' }}
        </a-button>
      </div>
    </div>

    <a-spin :spinning="loading">
      <a-tabs v-model:activeKey="activeTab">
        <a-tab-pane key="overview" tab="总览">
          <div class="overview-content">
            <a-card title="状态总览" class="status-overview">
              <div class="status-item">
                <a-tag :color="getNodeStatusColor(nodeData)">{{ getNodeStatus(nodeData) }}</a-tag>
                <span class="status-label">角色:</span>
                <span class="status-value">{{ getNodeRole(nodeData) }}</span>
                <span class="status-label">调度:</span>
                <a-tag :color="nodeData.spec?.unschedulable ? 'orange' : 'green'">
                  {{ nodeData.spec?.unschedulable ? '已禁入' : '可调度' }}
                </a-tag>
                <span class="status-label">内部IP:</span>
                <span class="status-value">{{
                  nodeData.status?.addresses?.find((a) => a.type === 'InternalIP')?.address
                }}</span>
                <span class="status-label">Pod CIDR:</span>
                <span class="status-value">{{ nodeData.spec?.podCIDR }}</span>
              </div>
            </a-card>

            <a-card title="节点信息" class="node-info">
              <div class="info-grid">
                <div class="info-item">
                  <span class="info-label">创建时间:</span>
                  <span class="info-value">{{ nodeData.metadata?.creationTimestamp }}</span>
                </div>
                <div class="info-item">
                  <span class="info-label">Kubelet 版本:</span>
                  <span class="info-value">{{ nodeData.status?.nodeInfo?.kubeletVersion }}</span>
                </div>
                <div class="info-item">
                  <span class="info-label">名称:</span>
                  <span class="info-value">{{ displayName }}</span>
                </div>
                <div class="info-item">
                  <span class="info-label">主机名:</span>
                  <span class="info-value">{{ nodeName }}</span>
                </div>
                <div class="info-item">
                  <span class="info-label">外部IP:</span>
                  <span class="info-value"></span>
                </div>
                <div class="info-item">
                  <span class="info-label">操作系统:</span>
                  <span class="info-value">{{ nodeData.status?.nodeInfo?.osImage }}</span>
                </div>
                <div class="info-item">
                  <span class="info-label">内核版本:</span>
                  <span class="info-value">{{ nodeData.status?.nodeInfo?.kernelVersion }}</span>
                </div>
                <div class="info-item">
                  <span class="info-label">架构:</span>
                  <span class="info-value">{{ nodeData.status?.nodeInfo?.architecture }}</span>
                </div>
                <div class="info-item">
                  <span class="info-label">容器运行时:</span>
                  <span class="info-value">2.20.6</span>
                </div>
                <div class="info-item">
                  <span class="info-label">Kube Proxy 版本:</span>
                  <span class="info-value">{{ nodeData.status?.nodeInfo?.kubeletVersion }}</span>
                </div>
              </div>

              <div class="labels-annotations">
                <div class="labels">
                  <h4>标签</h4>
                  <div class="label-list">
                    <a-tag v-for="(value, key) in nodeData.metadata?.labels" :key="key">
                      {{ key }}: {{ value }}
                    </a-tag>
                  </div>
                </div>
                <div class="annotations">
                  <div class="annotation-heading">
                    <h4>附注</h4>
                    <button type="button" class="inline-edit-link" :disabled="!nodeData.metadata?.resourceVersion" @click="annotationOpen = true">编辑</button>
                  </div>
                  <div class="annotation-list">
                    <a-tag v-for="(value, key) in nodeData.metadata?.annotations" :key="key">
                      {{ key }}: {{ value }}
                    </a-tag>
                  </div>
                </div>
              </div>
            </a-card>

            <a-card title="资源可用性" class="resource-capacity">
              <div class="resource-grid">
                <div class="resource-item">
                  <h4>CPU & Memory</h4>
                  <div class="resource-detail">
                    <div class="resource-row">
                      <span class="resource-label">CPU:</span>
                      <!--                      <span class="resource-value">8 cores</span>-->
                    </div>
                    <div class="resource-row">
                      <span class="resource-label">上限:</span>
                      <span class="resource-value">{{ nodeData.status?.capacity?.cpu }} cores</span>
                    </div>
                    <div class="resource-row">
                      <span class="resource-label">可分配:</span>
                      <span class="resource-value"
                        >{{ nodeData.status?.allocatable?.cpu }} cores</span
                      >
                    </div>
                    <div class="resource-row">
                      <span class="resource-label">Memory:</span>
                      <!--                      <span class="resource-value">14.95 GiB</span>-->
                    </div>
                    <div class="resource-row">
                      <span class="resource-label">上限:</span>
                      <span class="resource-value">{{ nodeData.status?.capacity?.memory }}</span>
                    </div>
                    <div class="resource-row">
                      <span class="resource-label">可分配:</span>
                      <span class="resource-value">{{ nodeData.status?.allocatable?.memory }}</span>
                    </div>
                  </div>
                </div>
                <div class="resource-item">
                  <h4>Pods & Storage</h4>
                  <div class="resource-detail">
                    <div class="resource-row">
                      <span class="resource-label">Pods:</span>
                      <!--                      <span class="resource-value">110</span>-->
                    </div>
                    <div class="resource-row">
                      <span class="resource-label">上限:</span>
                      <span class="resource-value">{{ nodeData.status?.capacity?.pods }}</span>
                    </div>
                    <div class="resource-row">
                      <span class="resource-label">可分配:</span>
                      <span class="resource-value">{{ nodeData.status?.allocatable?.pods }}</span>
                    </div>
                    <div class="resource-row">
                      <span class="resource-label">Storage:</span>
                      <!--                      <span class="resource-value">823.3 GiB</span>-->
                    </div>
                    <div class="resource-row">
                      <span class="resource-label">上限:</span>
                      <span class="resource-value">{{
                        nodeData.status?.capacity?.['ephemeral-storage']
                      }}</span>
                    </div>
                    <div class="resource-row">
                      <span class="resource-label">可分配:</span>
                      <span class="resource-value">{{
                        nodeData.status?.allocatable?.['ephemeral-storage']
                      }}</span>
                    </div>
                  </div>
                </div>
              </div>
            </a-card>
          </div>
        </a-tab-pane>
        <a-tab-pane key="yaml" tab="YAML">
          <div class="yaml-container">
            <a-spin :spinning="yamlLoading">
              <a-textarea
                :value="yamlContent"
                :auto-size="{ minRows: 20, maxRows: 50 }"
                placeholder="YAML 内容加载中..."
                readOnly
                class="yaml-textarea"
              />
            </a-spin>
          </div>
        </a-tab-pane>
        <a-tab-pane key="pods" tab="Pods">
          <div class="pods-panel">
            <div v-if="podsError" class="pods-error-banner">
              <span class="pods-error-message">{{ podsError }}</span>
              <a-button size="small" :loading="podsLoading" @click="loadPods(true)">重试</a-button>
            </div>
            <a-table
              :data-source="pods"
              :row-key="getPodRowKey"
              :loading="podsLoading"
              :pagination="podsPagination"
              @change="handlePodsTableChange"
            >
              <template #emptyText>
                <div class="tab-placeholder">{{ podsEmptyText }}</div>
              </template>
              <a-table-column title="命名空间" key="namespace">
                <template #default="{ record }">
                  {{ getPodNamespace(record) || '-' }}
                </template>
              </a-table-column>
              <a-table-column title="名称" key="name">
                <template #default="{ record }">
                  <a
                    v-if="record.metadata?.namespace && record.metadata?.name"
                    @click="handlePodClick(record)"
                  >
                    {{ record.metadata.name }}
                  </a>
                  <span v-else>{{ record.metadata?.name || '-' }}</span>
                </template>
              </a-table-column>
              <a-table-column title="状态" key="status">
                <template #default="{ record }">
                  <a-tag :color="getPodStatusColor(record)">
                    {{ getPodPhase(record) || '-' }}
                  </a-tag>
                </template>
              </a-table-column>
              <a-table-column title="就绪" key="ready">
                <template #default="{ record }">
                  {{ getReadyContainers(record) }}
                </template>
              </a-table-column>
              <a-table-column title="重启" key="restarts">
                <template #default="{ record }">
                  {{ getRestartCount(record) }}
                </template>
              </a-table-column>
              <a-table-column title="IP" key="ip">
                <template #default="{ record }">
                  {{ getPodIP(record) }}
                </template>
              </a-table-column>
              <a-table-column title="创建时间" key="created">
                <template #default="{ record }">
                  {{ getPodCreatedAt(record) }}
                </template>
              </a-table-column>
            </a-table>
          </div>
        </a-tab-pane>
        <a-tab-pane key="events" tab="事件">
          <div class="tab-placeholder">事件列表将在此处显示</div>
        </a-tab-pane>
      </a-tabs>
    </a-spin>
    <AnnotationEditorDialog
      v-model:open="annotationOpen"
      :annotations="nodeData.metadata?.annotations"
      :resource-version="nodeData.metadata?.resourceVersion"
      :patch="(body, dryRun) => patchNodeAnnotation(nodeName, body, dryRun)"
      @updated="refreshNodeAfterMutation"
    />
  </div>
</template>

<style scoped>
.node-spec {
  padding: 0 24px;
}

.node-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 16px;
}

.node-header h2 {
  margin: 0;
  font-size: 26px;
  font-weight: 600;
}

.node-actions {
  display: flex;
  gap: 8px;
}

.overview-content {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.status-overview {
  margin-bottom: 16px;
}

.status-item {
  display: flex;
  align-items: center;
  gap: 16px;
}

.status-label {
  font-weight: 500;
  margin-left: 16px;
}

.status-value {
  margin-left: 8px;
}

.node-info {
  margin-bottom: 16px;
}

.info-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 16px;
  margin-bottom: 24px;
}

.info-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.info-label {
  font-size: 17px;
  color: var(--app-text-secondary);
}

.info-value {
  font-size: 17px;
  font-weight: 500;
}

.labels-annotations {
  display: flex;
  gap: 24px;
}

.labels,
.annotations {
  flex: 1;
}

.labels h4,
.annotations h4 {
  margin-bottom: 12px;
  font-size: 17px;
  font-weight: 600;
}

.annotation-heading {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin-bottom: 12px;
}

.annotation-heading h4 {
  margin-bottom: 0;
}

.inline-edit-link {
  padding: 0;
  border: 0;
  background: transparent;
  color: #1677ff;
  font-size: 13px;
  line-height: 1;
  cursor: pointer;
}

.inline-edit-link:hover:not(:disabled) {
  color: #4096ff;
}

.inline-edit-link:focus-visible {
  outline: 2px solid #1677ff;
  outline-offset: 3px;
}

.inline-edit-link:disabled {
  color: var(--app-text-muted);
  cursor: not-allowed;
}

.label-list,
.annotation-list {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.resource-capacity {
  margin-bottom: 16px;
}

.resource-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 24px;
}

.resource-item h4 {
  margin-bottom: 12px;
  font-size: 17px;
  font-weight: 600;
}

.resource-detail {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.resource-row {
  display: flex;
  justify-content: space-between;
}

.resource-label {
  font-size: 17px;
  color: var(--app-text-secondary);
}

.resource-value {
  font-size: 17px;
  font-weight: 500;
}

.tab-placeholder {
  padding: 48px 0;
  text-align: center;
  color: var(--app-text-muted);
  font-size: 19px;
}

.pods-panel {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.pods-error-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 16px;
  border: 1px solid #ffccc7;
  border-radius: 6px;
  background: #fff2f0;
  color: #cf1322;
}

.pods-error-message {
  font-size: 14px;
}

.yaml-container {
  width: 100%;
}

.yaml-textarea {
  font-family: 'Courier New', Courier, monospace;
  line-height: 1.5;
  color: var(--app-text);
}
</style>
