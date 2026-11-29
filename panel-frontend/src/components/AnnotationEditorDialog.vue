<script setup lang="ts">
import type { AnnotationPatchRequest } from '@/api/clusterController'
import { message } from 'ant-design-vue'
import { computed, ref, watch } from 'vue'

type PatchResult = {
  data: {
    code?: number
    data?: { metadata?: { annotations?: Record<string, string> } }
  }
}

const props = defineProps<{
  open: boolean
  annotations?: Record<string, string>
  resourceVersion?: string
  patch: (body: AnnotationPatchRequest, dryRun: boolean) => Promise<PatchResult>
}>()
const emit = defineEmits<{
  'update:open': [value: boolean]
  updated: []
}>()

const key = ref('')
const value = ref('')
const remove = ref(false)
const busy = ref(false)
const preview = ref<{
  body: AnnotationPatchRequest
  before: string | undefined
  after: string | undefined
} | null>(null)

const existingValue = computed(() => props.annotations?.[key.value])
const reserved = computed(() => key.value.startsWith('kubernetes.io/') || key.value.startsWith('k8s.io/'))

watch(() => props.open, (open) => {
  if (open) {
    key.value = ''
    value.value = ''
    remove.value = false
    preview.value = null
  }
})
watch(key, (currentKey) => { value.value = props.annotations?.[currentKey] ?? '' })
watch([key, value, remove, () => props.resourceVersion], () => { preview.value = null })

const close = () => {
  if (!busy.value) emit('update:open', false)
}

const previewChange = async () => {
  if (!key.value || !props.resourceVersion || reserved.value) {
    message.warning('请填写注解键和资源版本，且不要使用 Kubernetes 保留前缀')
    return
  }
  if (remove.value && existingValue.value === undefined) {
    message.warning('当前资源没有这个注解')
    return
  }
  const body: AnnotationPatchRequest = remove.value
    ? { key: key.value, remove: true, resourceVersion: props.resourceVersion }
    : { key: key.value, value: value.value, resourceVersion: props.resourceVersion }
  try {
    busy.value = true
    const response = await props.patch(body, true)
    if (response.data.code !== 0 || !response.data.data) return
    if (!props.open || props.resourceVersion !== body.resourceVersion) return
    preview.value = {
      body,
      before: existingValue.value,
      after: response.data.data.metadata?.annotations?.[key.value],
    }
    message.success('服务端试运行通过，尚未修改资源')
  } catch (error) {
    console.error('Annotation preview failed:', error)
    message.error('注解试运行失败')
  } finally {
    busy.value = false
  }
}

const applyChange = async () => {
  if (!preview.value) return
  try {
    busy.value = true
    const response = await props.patch(preview.value.body, false)
    if (response.data.code !== 0 || !response.data.data) {
      if (response.data.code === 40900) {
        preview.value = null
        emit('update:open', false)
        emit('updated')
      }
      return
    }
    message.success('注解已更新')
    emit('update:open', false)
    emit('updated')
  } catch (error) {
    console.error('Annotation update failed:', error)
    message.error('注解更新失败')
  } finally {
    busy.value = false
  }
}

const displayValue = (item: string | undefined) =>
  item === undefined ? '（不存在）' : item === '' ? '（空字符串）' : item
</script>

<template>
  <a-modal :open="open" title="编辑指定注解" :footer="null" :mask-closable="!busy" @cancel="close">
    <a-space direction="vertical" style="width: 100%">
      <a-input v-model:value="key" placeholder="注解键，例如 example.com/owner" :disabled="busy" />
      <div v-if="existingValue !== undefined">当前值：{{ displayValue(existingValue) }}</div>
      <div v-if="reserved" style="color: #ff4d4f">不能编辑 Kubernetes 保留前缀的注解</div>
      <a-textarea v-model:value="value" placeholder="注解值（可留空）" :rows="3" :disabled="busy || remove" />
      <a-space><a-switch v-model:checked="remove" :disabled="busy" />删除此注解</a-space>
      <a-alert v-if="preview" type="success" show-icon>
        <template #message>服务端试运行通过，尚未保存</template>
        <template #description>
          {{ preview.body.key }}：{{ displayValue(preview.before) }} →
          {{ preview.body.remove ? '（删除）' : displayValue(preview.after) }}
        </template>
      </a-alert>
      <a-space style="display: flex; justify-content: flex-end">
        <a-button :disabled="busy" @click="close">取消</a-button>
        <a-button :loading="busy" :disabled="reserved || !key || !resourceVersion" @click="previewChange">试运行</a-button>
        <a-button type="primary" :loading="busy" :disabled="!preview" @click="applyChange">确认修改</a-button>
      </a-space>
    </a-space>
  </a-modal>
</template>
