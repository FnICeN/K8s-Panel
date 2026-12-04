<script setup lang="ts">
import EmbeddedConsole from '@/components/EmbeddedConsole.vue'

const TRAFFIC_CONSOLE_URL = 'http://192.168.5.96:30888/traffic/'
</script>

<template>
  <EmbeddedConsole :url="TRAFFIC_CONSOLE_URL" title="流量监控" feature-name="流量监控" />
</template>
