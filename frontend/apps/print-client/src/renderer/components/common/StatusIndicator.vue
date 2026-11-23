<script setup lang="ts">
defineProps<{
  status: 'connected' | 'disconnected' | 'connecting'
}>()
</script>

<template>
  <div class="status-indicator" :class="status">
    <span class="dot"></span>
    <span class="text">
      {{ status === 'connected' ? '已连接' : status === 'connecting' ? '连接中' : '未连接' }}
    </span>
  </div>
</template>

<style scoped>
.status-indicator {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 12px;
  border-radius: 20px;
  font-size: 12px;
}

.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
}

.connected {
  background: var(--brand-50);
  color: var(--brand-500);
}
.connected .dot {
  background: var(--brand-500);
}

.connecting {
  background: var(--warning-50);
  color: var(--warning-500);
}
.connecting .dot {
  background: var(--warning-500);
  animation: pulse 1s ease-in-out infinite;
}

.disconnected {
  background: var(--danger-50);
  color: var(--danger-500);
}
.disconnected .dot {
  background: var(--danger-500);
}

@keyframes pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.4; }
}
</style>
