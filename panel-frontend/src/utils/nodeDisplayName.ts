/** Kubernetes 节点 hostname → 平台展示名称 */
const NODE_DISPLAY_NAME_MAP: Record<string, string> = {
  master: '扩展节点1',
  'node5-desktop': '扩展节点2',
  'node6-desktop': '扩展节点3',
  'node7-desktop': '扩展节点4',
  'node8-desktop': '扩展节点5',
  worker2: '扩展节点6',
  worker3: '扩展节点7',
  worker4: '扩展节点8',
  worker8: '扩展节点9',
  tnode1: '原理样机1',
  tnode2: '原理样机2',
  tnode3: '原理样机3',
  tnode4: '原理样机4',
}

const PROTOTYPE_NODE_NAMES = new Set(['tnode1', 'tnode2', 'tnode3', 'tnode4'])
const SIMKUBE_VIRTUAL_NODE_PREFIX = 'sk-virtual-'

export function getNodeDisplayName(nodeName?: string | null): string {
  if (!nodeName) return '-'
  const mapped = NODE_DISPLAY_NAME_MAP[nodeName]
  if (mapped) return mapped
  const virtualIndex = getSimKubeVirtualNodeIndex(nodeName)
  if (virtualIndex != null) return `虚拟节点${virtualIndex}`
  return nodeName
}

export function isSimKubeVirtualNode(nodeName?: string | null): boolean {
  return !!nodeName && nodeName.startsWith(SIMKUBE_VIRTUAL_NODE_PREFIX)
}

/** sk-virtual-0001 → 1，序号与主机名后缀一致 */
function getSimKubeVirtualNodeIndex(nodeName: string): number | null {
  if (!isSimKubeVirtualNode(nodeName)) return null
  const suffix = nodeName.slice(SIMKUBE_VIRTUAL_NODE_PREFIX.length)
  if (!/^\d+$/.test(suffix)) return null
  const index = Number(suffix)
  return index > 0 ? index : null
}

export function isPrototypeNode(nodeName?: string | null): boolean {
  return !!nodeName && PROTOTYPE_NODE_NAMES.has(nodeName)
}
