<script setup lang="ts">
defineProps<{
  title: string
  value: number | string
  color?: string
  icon?: string
}>()

const emit = defineEmits<{
  click: []
}>()
</script>

<template>
  <div
    class="stat-card"
    role="button"
    tabindex="0"
    :aria-label="`${title}：${value}`"
    :style="{ '--accent': color || 'var(--brand-500)' }"
    @click="emit('click')"
    @keydown.enter.prevent="emit('click')"
    @keydown.space.prevent="emit('click')"
  >
    <div class="stat-value">
      {{ value }}
    </div>
    <div class="stat-title">
      {{ title }}
    </div>
  </div>
</template>

<style scoped>
.stat-card {
  background: var(--surface);
  border: 1px solid var(--border-subtle);
  border-left: 3px solid var(--accent);
  border-radius: var(--radius-lg);
  padding: var(--space-5);
  box-shadow: var(--shadow-card);
  cursor: pointer;
  transition: transform var(--motion-fast) var(--ease-standard),
    box-shadow var(--motion-fast) var(--ease-standard);
}

.stat-card:hover {
  transform: translateY(-2px);
  box-shadow: var(--shadow-popover);
}

.stat-value {
  font-size: 32px;
  font-weight: 700;
  color: var(--accent);
  line-height: 1.2;
  font-variant-numeric: tabular-nums;
}

.stat-title {
  font-size: 14px;
  color: var(--text-3);
  margin-top: 4px;
}
</style>
