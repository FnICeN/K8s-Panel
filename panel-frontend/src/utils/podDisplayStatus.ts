type PodStatusSource = {
  metadata?: { deletionTimestamp?: string }
  status?: { phase?: string }
}

export const getPodDisplayStatus = (pod: PodStatusSource): string | undefined =>
  pod.metadata?.deletionTimestamp ? 'Terminating' : pod.status?.phase

export const getPodDisplayStatusColor = (pod: PodStatusSource): string => {
  switch (getPodDisplayStatus(pod)) {
    case 'Running':
      return 'green'
    case 'Pending':
    case 'Terminating':
      return 'gold'
    case 'Failed':
      return 'red'
    case 'Succeeded':
      return 'blue'
    default:
      return 'default'
  }
}
