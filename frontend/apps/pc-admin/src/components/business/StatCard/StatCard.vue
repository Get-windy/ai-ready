<template>
  <div class="stat-card">
    <div class="stat-card__label">
      {{ title }}
    </div>
    <div class="stat-card__body">
      <span class="stat-card__value">{{ value }}</span>
      <span
        v-if="amount !== undefined"
        class="stat-card__amount"
        :style="{ color: color }"
      >
        ¥{{ formatAmount(amount) }}
      </span>
    </div>
    <div
      v-if="subtitle"
      class="stat-card__subtitle"
    >
      {{ subtitle }}
    </div>
  </div>
</template>

<script setup lang="ts">
defineOptions({ name: 'StatCard' })

withDefaults(defineProps<{
  title: string
  value: number | string
  amount?: number
  color?: string
  subtitle?: string
}>(), {
  amount: undefined,
  color: 'var(--brand-500, #2f6bff)',
  subtitle: ''
})

function formatAmount(v: number): string {
  return (v || 0).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}
</script>

<style scoped>
.stat-card {
  width: 100%;
}
.stat-card__label {
  font-size: 12px;
  font-weight: 500;
  letter-spacing: 0.01em;
  color: var(--text-3, #64748b);
  margin-bottom: 6px;
}
.stat-card__body {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  gap: 8px;
}
.stat-card__value {
  font-size: 24px;
  font-weight: 650;
  letter-spacing: -0.01em;
  font-variant-numeric: tabular-nums;
  color: var(--text-1, #0f172a);
}
.stat-card__amount {
  font-size: 15px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.stat-card__subtitle {
  font-size: 12px;
  color: var(--text-4, #94a3b8);
  margin-top: 6px;
}
</style>
