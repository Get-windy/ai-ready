<script setup lang="ts">
defineProps<{
  type?: 'primary' | 'default' | 'danger'
  size?: 'small' | 'medium' | 'large'
  icon?: string
  loading?: boolean
}>()

const emit = defineEmits<{
  click: [e: MouseEvent]
}>()
</script>

<template>
  <button type="button"
    class="btn"
    :class="[type || 'default', size || 'medium', { loading }]"
    :disabled="loading"
    :aria-busy="loading || undefined"
    @click="emit('click', $event)"
  >
    <span v-if="loading" class="btn-spinner"></span>
    <slot />
  </button>
</template>

<style scoped>
.btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  border: none;
  border-radius: var(--radius-sm);
  cursor: pointer;
  font-size: 14px;
  font-weight: 500;
  transition: all 0.2s;
  white-space: nowrap;
  user-select: none;
}

.btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

/* types */
.btn.default {
  background: var(--surface-hover);
  color: var(--text-1);
  border: 1px solid var(--border-default);
}
.btn.default:hover:not(:disabled) {
  background: var(--border-subtle);
}

.btn.primary {
  background: var(--brand-500);
  color: #fff;
}
.btn.primary:hover:not(:disabled) {
  background: var(--brand-600);
}

.btn.danger {
  background: var(--danger-500);
  color: #fff;
}
.btn.danger:hover:not(:disabled) {
  background: var(--danger-600);
}

/* sizes */
.btn.small {
  height: 28px;
  padding: 0 12px;
  font-size: 12px;
}

.btn.medium {
  height: 36px;
  padding: 0 16px;
}

.btn.large {
  height: 44px;
  padding: 0 24px;
  font-size: 16px;
}

/* loading */
.btn.loading {
  position: relative;
}

.btn-spinner {
  width: 16px;
  height: 16px;
  border: 2px solid currentColor;
  border-top-color: transparent;
  border-radius: 50%;
  animation: spin 0.6s linear infinite;
}

@keyframes spin {
  to { transform: rotate(360deg); }
}
</style>
