<script setup lang="ts">
import { ref, onMounted, h, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { deletePod, forceDeletePod, getPod, getPodAll, getPodLog, patchPodEphemeralContainers } from '@/api/clusterController.ts'
import { getNodeDisplayName } from '@/utils/nodeDisplayName.ts'
import { getPodDisplayStatus, getPodDisplayStatusColor } from '@/utils/podDisplayStatus.ts'
import { DeleteOutlined, RedoOutlined } from '@ant-design/icons-vue'
import { message, Modal } from 'ant-design-vue'

const route = useRoute()
const router = useRouter()
const namespace = ref(route.params.namespace as string)
const podName = ref(route.params.name as string)
const activeTab = ref('overview')
const loading = ref(true)
const podData = ref<API.PodSpecResponse>({})
const yamlContent = ref('')
const yamlLoading = ref(false)
const logsLoading = ref(false)
const logs = ref('')
const selectedContainer = ref<string>()
const deleting = ref(false)
const forceDeleting = ref(false)
const forceDeleteOpen = ref(false)
const confirmedOldPodStopped = ref(false)
const patchContent = ref(JSON.stringify({
  spec: {
    ephemeralContainers: [{
      name: 'loa-debug-test',
      image: 'busybox:1.36',
      command: ['sh', '-c', 'sleep 3600'],
    }],
  },
}, null, 2))
const patchDryRun = ref(true)
const patching = ref(false)
const patchResultYaml = ref('')

const submitEphemeralPatch = async (patch: Record<string, unknown>, dryRun: boolean) => {
  try {
    patching.value = true
    patchResultYaml.value = ''
    const response = await patchPodEphemeralContainers({
      namespace: namespace.value,
      pod_name: podName.value,
      dryRun,
    }, patch)
    if (response.data.code === 0) {
      patchResultYaml.value = response.data.data?.yaml || ''
      message.success(dryRun ? '服务端试运行通过，未修改 Pod' : '临时容器已添加')
      if (!dryRun) {
        yamlContent.value = ''
        loadPodData()
      }
    }
  } catch (error) {
    console.error('Failed to patch Pod ephemeral containers:', error)
    message.error('更新临时容器失败')
  } finally {
    patching.value = false
  }
}

const handleEphemeralPatch = () => {
  let patch: Record<string, unknown>
  try {
    const parsed: unknown = JSON.parse(patchContent.value)
    if (parsed === null || Array.isArray(parsed) || typeof parsed !== 'object') throw new Error('invalid patch')
    patch = parsed as Record<string, unknown>
  } catch {
    message.warning('请输入有效的 JSON 补丁对象')
    return
  }
  if (patchDryRun.value) {
    submitEphemeralPatch(patch, true)
    return
  }
  Modal.confirm({
    title: '确认添加临时容器',
    content: `将更新 ${namespace.value}/${podName.value}。已添加的临时容器无法修改或移除。`,
    okText: '确认更新',
    okType: 'danger',
    onOk: () => submitEphemeralPatch(patch, false),
  })
}

const loadPodData = async () => {
  try {
    loading.value = true
    const response = await getPod({ namespace: namespace.value, pod_name: podName.value })
    if (response.data.data) {
      podData.value = response.data.data
      if (!selectedContainer.value) {
        selectedContainer.value = podData.value.spec?.containers?.[0]?.name
      }
    }
  } catch (error) {
    console.error('Failed to load pod data:', error)
  } finally {
    loading.value = false
  }
}

const loadYamlData = async () => {
  if (yamlContent.value && !yamlLoading.value) return

  try {
    yamlLoading.value = true
    const response = await getPodAll({ namespace: namespace.value, pod_name: podName.value })
    if (response.data.data) {
      yamlContent.value = response.data.data
    }
  } catch (error) {
    console.error('Failed to load YAML data:', error)
  } finally {
    yamlLoading.value = false
  }
}

watch(activeTab, (newTab) => {
  if (newTab === 'yaml') {
    loadYamlData()
  }
  if (newTab === 'logs') {
    loadLogs()
  }
})

watch(selectedContainer, () => {
  if (activeTab.value === 'logs') loadLogs()
})

const loadLogs = async () => {
  try {
    logsLoading.value = true
    const response = await getPodLog({
      namespace: namespace.value,
      pod_name: podName.value,
      container: selectedContainer.value,
      tailLines: 500,
    })
    if (response.data.code === 0) {
      logs.value = response.data.data || ''
    }
  } catch (error) {
    console.error('Failed to load Pod logs:', error)
    message.error('获取 Pod 日志失败')
  } finally {
    logsLoading.value = false
  }
}

onMounted(() => {
  loadPodData()
})

const handleRefresh = () => {
  loadPodData()
  loadYamlData()
  if (activeTab.value === 'logs') loadLogs()
}

const handleDelete = () => {
  Modal.confirm({
    title: '删除 Pod',
    content: `确认删除 ${namespace.value}/${podName.value} 吗？受控制器管理的 Pod 可能被重新创建；独立 Pod 将保持删除。`,
    okText: '删除',
    okType: 'danger',
    cancelText: '取消',
    async onOk() {
      try {
        deleting.value = true
        const response = await deletePod({ namespace: namespace.value, pod_name: podName.value })
        if (response.data.code !== 0) return
        message.success('Pod 删除请求已提交')
        await router.push({ path: '/pods', query: { namespace: namespace.value } })
      } catch (error) {
        console.error('Failed to delete Pod:', error)
        message.error('删除 Pod 失败')
      } finally {
        deleting.value = false
      }
    },
  })
}

const handleForceDelete = async () => {
  const uid = podData.value.metadata?.uid
  if (!confirmedOldPodStopped.value || !uid) return
  try {
    forceDeleting.value = true
    const response = await forceDeletePod({ namespace: namespace.value, pod_name: podName.value, uid })
    if (response.data.code !== 0) return
    forceDeleteOpen.value = false
    message.success('强制移除请求已提交')
    await router.push({ path: '/pods', query: { namespace: namespace.value } })
  } catch (error) {
    console.error('Failed to force delete Pod:', error)
    message.error('强制移除 Pod 失败，请刷新并检查节点状态')
  } finally {
    forceDeleting.value = false
  }
}

const getReadyContainers = (pod: API.PodSpecResponse) => {
  const containerStatuses = pod.status?.containerStatuses
  if (!containerStatuses) return '0 / 0'
  const ready = containerStatuses.filter((c) => c.ready).length
  const total = containerStatuses.length
  return `${ready} / ${total}`
}

const getRestartCount = (pod: API.PodSpecResponse) => {
  const containerStatuses = pod.status?.containerStatuses
  if (!containerStatuses) return 0
  return containerStatuses.reduce((sum, c) => sum + (c.restartCount || 0), 0)
}
</script>

<template>
  <div class="pod-spec">
    <div class="pod-header">
      <h2>{{ podName }}</h2>
      <div class="pod-actions">
        <a-button @click="handleRefresh" :loading="loading" :icon="h(RedoOutlined)">刷新</a-button>
        <a-button danger type="primary" :loading="deleting" :icon="h(DeleteOutlined)" @click="handleDelete">删除</a-button>
        <a-button
          v-if="podData.metadata?.deletionTimestamp && podData.metadata?.uid"
          danger
          :disabled="deleting"
          :loading="forceDeleting"
          @click="confirmedOldPodStopped = false; forceDeleteOpen = true"
        >强制移除</a-button>
      </div>
    </div>

    <a-alert
      v-if="podData.metadata?.deletionTimestamp"
      type="warning"
      show-icon
      message="Pod 正在删除，常规删除可能无效。确认原节点断电或旧容器停止后可强制移除。"
      style="margin-bottom: 16px"
    />

    <a-modal
      v-model:open="forceDeleteOpen"
      title="确认强制移除 Pod"
      ok-text="强制移除"
      ok-type="danger"
      :ok-button-props="{ disabled: !confirmedOldPodStopped }"
      :confirm-loading="forceDeleting"
      @ok="handleForceDelete"
    >
      <p>立即移除 {{ namespace }}/{{ podName }}（原节点：{{ getNodeDisplayName(podData.spec?.nodeName) }}）。仅网络失联时，旧容器可能仍在运行。</p>
      <a-checkbox v-model:checked="confirmedOldPodStopped">我已确认原节点断电或旧容器已停止</a-checkbox>
    </a-modal>

    <a-spin :spinning="loading">
      <a-tabs v-model:activeKey="activeTab">
        <a-tab-pane key="overview" tab="总览">
          <div class="overview-content">
            <a-card title="状态总览" class="status-overview">
              <div class="status-grid">
                <div class="status-item">
                  <span class="status-label">状态</span>
                  <a-tag :color="getPodDisplayStatusColor(podData)">
                    {{ getPodDisplayStatus(podData) || '-' }}
                  </a-tag>
                </div>
                <div class="status-item">
                  <span class="status-label">就绪容器</span>
                  <span class="status-value">{{ getReadyContainers(podData) }}</span>
                </div>
                <div class="status-item">
                  <span class="status-label">重启次数总和</span>
                  <span class="status-value">{{ getRestartCount(podData) }}</span>
                </div>
                <div class="status-item">
                  <span class="status-label">节点</span>
                  <a :href="`/nodes/${podData.spec?.nodeName}`" v-if="podData.spec?.nodeName">
                    {{ getNodeDisplayName(podData.spec?.nodeName) }}
                  </a>
                  <span v-else>-</span>
                </div>
              </div>
            </a-card>

            <a-card title="Pod 详情" class="pod-info">
              <div class="info-grid">
                <div class="info-item">
                  <span class="info-label">创建时间</span>
                  <span class="info-value">{{ podData.metadata?.creationTimestamp || '-' }}</span>
                </div>
                <div class="info-item">
                  <span class="info-label">启动时间</span>
                  <span class="info-value">{{ podData.status?.startTime || '-' }}</span>
                </div>
                <div class="info-item">
                  <span class="info-label">Pod IP</span>
                  <span class="info-value">{{ podData.status?.podIP || '-' }}</span>
                </div>
                <div class="info-item">
                  <span class="info-label">主机 IP</span>
                  <span class="info-value">{{ podData.status?.hostIP || '-' }}</span>
                </div>
                <div class="info-item">
                  <span class="info-label">所有者</span>
                  <span class="info-value">-</span>
                </div>
                <div class="info-item">
                  <span class="info-label">QoS 类</span>
                  <span class="info-value">-</span>
                </div>
              </div>

              <div class="labels-annotations">
                <div class="labels">
                  <h4>标签</h4>
                  <div class="label-list">
                    <a-tag v-for="(value, key) in podData.metadata?.labels" :key="key">
                      {{ key }}: {{ value }}
                    </a-tag>
                  </div>
                </div>
                <div class="annotations">
                  <h4>附注</h4>
                  <div class="annotation-list">
                    <a-tag v-for="(value, key) in podData.metadata?.annotations" :key="key">
                      {{ key }}: {{ value }}
                    </a-tag>
                  </div>
                </div>
              </div>
            </a-card>

            <a-card title="容器" class="containers-overview">
              <a-collapse>
                <a-collapse-panel
                  v-for="(container, index) in podData.spec?.containers"
                  :key="index"
                >
                  <template #header>
                    <span>{{ container.name }}</span>
                  </template>
                  <div class="container-preview">
                    <span class="container-image">{{ container.image }}</span>
                    <a-tag v-if="podData.status?.containerStatuses?.[index]?.ready" color="green"
                      >Ready</a-tag
                    >
                  </div>
                </a-collapse-panel>
              </a-collapse>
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
                read-only
                class="yaml-textarea"
              />
            </a-spin>
          </div>
        </a-tab-pane>

        <a-tab-pane key="logs" tab="日志">
          <div class="logs-toolbar">
            <a-select v-model:value="selectedContainer" class="logs-container" placeholder="选择容器">
              <a-select-option
                v-for="container in podData.spec?.containers"
                :key="container.name"
                :value="container.name"
              >
                {{ container.name }}
              </a-select-option>
            </a-select>
            <a-button :loading="logsLoading" :icon="h(RedoOutlined)" @click="loadLogs">刷新</a-button>
          </div>
          <a-spin :spinning="logsLoading">
            <pre class="logs-output">{{ logs || '暂无日志' }}</pre>
          </a-spin>
        </a-tab-pane>

        <a-tab-pane key="ephemeral" tab="临时容器">
          <div class="ephemeral-editor">
            <p>编辑 JSON Merge Patch，向本 Pod 中添加临时调试容器。</p>
            <a-textarea v-model:value="patchContent" :auto-size="{ minRows: 10, maxRows: 22 }" />
            <div class="ephemeral-actions">
              <a-switch v-model:checked="patchDryRun" :disabled="patching" />
              <span>服务端试运行</span>
              <a-button type="primary" :loading="patching" @click="handleEphemeralPatch">
                {{ patchDryRun ? '试运行' : '正式更新' }}
              </a-button>
            </div>
            <div v-if="patchResultYaml">
              <h3>服务端返回的 YAML</h3>
              <a-textarea :value="patchResultYaml" :auto-size="{ minRows: 10, maxRows: 22 }" read-only />
            </div>
          </div>
        </a-tab-pane>

        <a-tab-pane key="containers" tab="容器">
          <div class="containers-content">
            <a-card
              v-for="(container, index) in podData.spec?.containers"
              :key="index"
              class="container-card"
            >
              <div class="container-header">
                <h3>{{ container.name }}</h3>
                <a-tag v-if="podData.status?.containerStatuses?.[index]?.ready" color="green"
                  >Ready</a-tag
                >
                <a-tag v-else color="red">Not Ready</a-tag>
              </div>
              <div class="container-details">
                <div class="detail-row">
                  <span class="detail-label">镜像</span>
                  <span class="detail-value">{{ container.image }}</span>
                </div>
                <div class="detail-row">
                  <span class="detail-label">镜像拉取策略</span>
                  <span class="detail-value">Always</span>
                </div>
                <div class="detail-section" v-if="container.ports && container.ports.length > 0">
                  <h4>端口列表</h4>
                  <div class="port-list">
                    <div v-for="(port, pIndex) in container.ports" :key="pIndex" class="port-item">
                      <span class="port-name">{{ port.name || '-' }}</span>
                      <span class="port-number"
                        >{{ port.containerPort }}/{{ port.protocol || 'TCP' }}</span
                      >
                    </div>
                  </div>
                </div>
                <div class="detail-section" v-if="container.args && container.args.length > 0">
                  <h4>参数列表</h4>
                  <div class="args-list">
                    <div v-for="(arg, aIndex) in container.args" :key="aIndex" class="arg-item">
                      {{ arg }}
                    </div>
                  </div>
                </div>
                <div class="detail-section">
                  <h4>状态</h4>
                  <div class="state-info">
                    <a-tag color="green">
                      {{
                        podData.status?.containerStatuses?.[index]?.state
                          ? Object.keys(podData.status.containerStatuses[index].state)[0]
                          : 'Unknown'
                      }}
                    </a-tag>
                    <span class="state-time">
                      {{
                        podData.status?.containerStatuses?.[index]?.state?.running?.startedAt || '-'
                      }}
                    </span>
                  </div>
                </div>
                <a-collapse>
                  <a-collapse-panel header="更多详情">
                    <div class="more-details">
                      <div class="detail-row">
                        <span class="detail-label">重启次数</span>
                        <span class="detail-value">{{
                          podData.status?.containerStatuses?.[index]?.restartCount || 0
                        }}</span>
                      </div>
                    </div>
                  </a-collapse-panel>
                </a-collapse>
              </div>
            </a-card>
          </div>
        </a-tab-pane>
      </a-tabs>
    </a-spin>
  </div>
</template>

<style scoped>
.ephemeral-editor {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.ephemeral-actions {
  display: flex;
  align-items: center;
  gap: 12px;
}

.logs-toolbar {
  display: flex;
  gap: 12px;
  margin-bottom: 12px;
}

.logs-container {
  width: 220px;
}

.logs-output {
  min-height: 180px;
  max-height: 600px;
  overflow: auto;
  padding: 16px;
  background: var(--app-surface-muted);
  color: var(--app-text);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.pod-spec {
  padding: 0 24px;
}

.pod-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 16px;
}

.pod-header h2 {
  margin: 0;
  font-size: 26px;
  font-weight: 600;
}

.pod-actions {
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

.status-grid {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 16px;
}

.status-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.status-label {
  font-size: 17px;
  color: var(--app-text-secondary);
}

.status-value {
  font-size: 17px;
  font-weight: 500;
}

.pod-info {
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

.label-list,
.annotation-list {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.containers-overview {
  margin-bottom: 16px;
}

.container-preview {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.container-image {
  color: var(--app-text-secondary);
  font-size: 17px;
}

.tab-placeholder {
  padding: 48px 0;
  text-align: center;
  color: var(--app-text-muted);
  font-size: 19px;
}

.yaml-container {
  width: 100%;
}

.yaml-textarea {
  font-family: 'Courier New', Courier, monospace;
  line-height: 1.5;
  color: var(--app-text);
}

.containers-content {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.container-card {
  margin-bottom: 0;
}

.container-header {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 16px;
}

.container-header h3 {
  margin: 0;
  font-size: 19px;
  font-weight: 600;
}

.container-details {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.detail-row {
  display: flex;
  justify-content: space-between;
}

.detail-label {
  font-size: 17px;
  color: var(--app-text-secondary);
}

.detail-value {
  font-size: 17px;
  font-weight: 500;
}

.detail-section {
  margin-top: 8px;
}

.detail-section h4 {
  margin-bottom: 8px;
  font-size: 17px;
  font-weight: 600;
}

.port-list,
.args-list {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.port-item {
  display: flex;
  gap: 8px;
}

.port-name {
  color: var(--app-text-secondary);
}

.port-number {
  font-weight: 500;
}

.arg-item {
  background: var(--app-surface-muted);
  padding: 4px 8px;
  border-radius: 4px;
  font-family: monospace;
}

.state-info {
  display: flex;
  align-items: center;
  gap: 8px;
}

.state-time {
  color: var(--app-text-secondary);
  font-size: 17px;
}

.more-details {
  padding-top: 8px;
}
</style>
