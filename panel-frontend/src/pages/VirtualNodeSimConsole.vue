<script setup lang="ts">
import EmbeddedConsole from '@/components/EmbeddedConsole.vue'

const VIRTUAL_NODE_SIM_URL = 'http://192.168.5.156:30889/'
</script>

<template>
  <EmbeddedConsole
    :url="VIRTUAL_NODE_SIM_URL"
    title="大规模虚拟节点仿真"
    feature-name="大规模虚拟节点仿真"
  />
</template>
