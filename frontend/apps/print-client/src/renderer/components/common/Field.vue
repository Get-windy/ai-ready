<script setup lang="ts">
defineProps<{
  label: string
  value?: string | number
  placeholder?: string
  type?: 'text' | 'number' | 'url'
}>()

const emit = defineEmits<{
  change: [value: any]
}>()
</script>

<template>
  <div class="field">
    <label class="field-label">{{ label }}</label>
    <input
      class="field-input"
      :type="type || 'text'"
      :value="value"
      :placeholder="placeholder"
      @input="emit('change', ($event.target as HTMLInputElement).value)"
    />
  </div>
</template>

<style scoped>
.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 8px 0;
}

.field-label {
  font-size: 13px;
  color: var(--text-2);
  font-weight: 500;
}

.field-input {
  height: 40px;
  padding: 0 12px;
  border: 1px solid var(--border-default);
  border-radius: var(--radius-control);
  font-size: 14px;
  color: var(--text-1);
  outline: none;
  transition: border-color 0.2s;
  background: var(--surface-hover);
}

.field-input:focus {
  border-color: var(--brand-500);
  background: var(--surface);
}

.field-input::placeholder {
  color: var(--text-4);
}
</style>
