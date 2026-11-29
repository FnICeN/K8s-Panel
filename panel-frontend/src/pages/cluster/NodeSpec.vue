<script setup lang="ts">
import { ref, onMounted, h, watch, computed } from 'vue'
import { useRoute } from 'vue-router'
import { getNode, getNodeAll, patchNodeAnnotation, patchNodeSchedulability } from '@/api/clusterController.ts'
import AnnotationEditorDialog from '@/components/AnnotationEditorDialog.vue'
import { Modal, message } from 'ant-design-vue'
import { getNodeDisplayName } from '@/utils/nodeDisplayName.ts'
import {
  InfoCircleOutlined,
  RedoOutlined,
  StopOutlined,
} from '@ant-design/icons-vue'

const route = useRoute()
const nodeName = ref(route.params.name as string)
const displayName = computed(() => getNodeDisplayName(nodeName.value))
const activeTab = ref('overview')
const loading = ref(true)
const nodeData = ref<API.NodeSpecResponse>({})
const yamlContent = ref('')
const yamlLoading = ref(false)
const schedulabilityBusy = ref(false)
const annotationOpen = ref(false)

const loadNodeData = async () => {
  try {
    loading.value = true
    const response = await getNode({ node_name: nodeName.value })
    if (response.data.data) {
      nodeData.value = response.data.data
    }
  } catch (error) {
    console.error('Failed to load node data:', error)
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  loadNodeData()
})

// 操作按钮处理函数
const handleRefresh = () => {
  yamlContent.value = ''
  loadNodeData()
  if (activeTab.value === 'yaml') loadYamlData()
}

const handleDescribe = () => {
  console.log('Describe clicked')
}

const handleCordon = async () => {
  const resourceVersion = nodeData.value.metadata?.resourceVersion
  if (!resourceVersion) return
  const unschedulable = !nodeData.value.spec?.unschedulable
  const body = { unschedulable, resourceVersion }
  try {
    schedulabilityBusy.value = true
    const response = await patchNodeSchedulability(nodeName.value, body, true)
    if (response.data.code !== 0 || !response.data.data) return
    const previewState = response.data.data.spec?.unschedulable ? '已禁入' : '可调度'
    Modal.confirm({
      title: unschedulable ? '确认禁入节点' : '确认恢复节点调度',
      content: unschedulable
        ? `服务端试运行通过：${nodeName.value} 将变为${previewState}。禁入仅阻止常规新 Pod 调度，已有 Pod 不会迁移。`
        : `服务端试运行通过：${nodeName.value} 将变为${previewState}。确认恢复调度？`,
      async onOk() {
        try {
          const updated = await patchNodeSchedulability(nodeName.value, body, false)
          if (updated.data.code === 40900) handleRefresh()
          if (updated.data.code !== 0 || !updated.data.data) return
          message.success(unschedulable ? '节点已禁入' : '节点已恢复调度')
          handleRefresh()
        } catch (error) {
          console.error('Node schedulability update failed:', error)
          message.error('节点调度状态更新失败')
        }
      },
    })
  } catch (error) {
    console.error('Node schedulability preview failed:', error)
    message.error('节点调度状态试运行失败')
  } finally {
    schedulabilityBusy.value = false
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

  try {
    yamlLoading.value = true
    const response = await getNodeAll({ node_name: nodeName.value })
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
})
</script>

<template>
  <div class="node-spec">
    <div class="node-header">
      <h2>{{ displayName }}</h2>
      <div class="node-actions">
        <a-button @click="handleRefresh" :loading="loading" :icon="h(RedoOutlined)">刷新</a-button>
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
          <div class="tab-placeholder">Pods 列表将在此处显示</div>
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
      @updated="handleRefresh"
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

.yaml-container {
  width: 100%;
}

.yaml-textarea {
  font-family: 'Courier New', Courier, monospace;
  line-height: 1.5;
  color: var(--app-text);
}
</style>
