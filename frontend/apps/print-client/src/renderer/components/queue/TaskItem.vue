<script setup lang="ts">
const props = defineProps<{
  task: any
}>()

const emit = defineEmits<{
  click: []
  print: []
  cancel: []
  retry: []
}>()

const statusMap: Record<string, { label: string; color: string }> = {
  pending: { label: '待打印', color: 'var(--warning-500)' },
  printing: { label: '打印中', color: 'var(--brand-500)' },
  completed: { label: '已完成', color: 'var(--success-500)' },
  failed: { label: '失败', color: 'var(--danger-500)' }
}
</script>

<template>
  <div class="task-item" @click="emit('click')">
    <div class="task-main">
      <div class="task-title">{{ task.templateName || task.taskNo || task.id }}</div>
      <div class="task-meta">
        <span class="task-status" :style="{ color: (statusMap[task.status] || {}).color || 'var(--text-3)' }">
          {{ (statusMap[task.status] || { label: task.status }).label }}
        </span>
        <span class="task-printer" v-if="task.printerName">{{ task.printerName }}</span>
        <span class="task-time">{{ task.createTime ? new Date(task.createTime).toLocaleString('zh-CN') : '' }}</span>
      </div>
    </div>
    <div class="task-actions" @click.stop>
      <button type="button"
        v-if="task.status === 'pending' || task.status === 'printing'"
        class="action-btn cancel"
        @click="emit('cancel')"
        title="取消"
        aria-label="取消打印任务"
      >
        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true"><line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/></svg>
      </button>
      <button type="button"
        v-if="task.status === 'pending'"
        class="action-btn print"
        @click="emit('print')"
        title="打印"
        aria-label="打印该任务"
      >
        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true"><path d="M6 18H4a2 2 0 01-2-2v-5a2 2 0 012-2h16a2 2 0 012 2v5a2 2 0 01-2 2h-2"/><path d="M6 9V3h12v6"/><rect x="6" y="14" width="12" height="7" rx="1"/></svg>
      </button>
      <button type="button"
        v-if="task.status === 'failed'"
        class="action-btn retry"
        @click="emit('retry')"
        title="重试"
        aria-label="重试打印"
      >
        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true"><path d="M1 4v6h6"/><path d="M3.51 15a9 9 0 102.13-9.36L1 10"/></svg>
      </button>
    </div>
  </div>
</template>

<style scoped>
.task-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 0;
  border-bottom: 1px solid var(--border-subtle);
  cursor: pointer;
  transition: background 0.15s;
}

.task-item:hover {
  background: var(--surface-sunken);
}

.task-item:last-child {
  border-bottom: none;
}

.task-main {
  flex: 1;
  min-width: 0;
}

.task-title {
  font-size: 14px;
  font-weight: 500;
  color: var(--text-1);
  margin-bottom: 4px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.task-meta {
  display: flex;
  gap: 12px;
  font-size: 12px;
  align-items: center;
}

.task-status {
  font-weight: 500;
}

.task-printer {
  color: var(--text-3);
}

.task-time {
  color: var(--text-4);
}

.task-actions {
  display: flex;
  gap: 4px;
  margin-left: 12px;
  flex-shrink: 0;
}

.action-btn {
  width: 30px;
  height: 30px;
  display: flex;
  align-items: center;
  justify-content: center;
  border: none;
  border-radius: var(--radius-sm);
  cursor: pointer;
  transition: all 0.15s;
}

.action-btn.print {
  background: var(--brand-50);
  color: var(--brand-500);
}

.action-btn.print:hover {
  background: var(--brand-500);
  color: #fff;
}

.action-btn.cancel {
  background: var(--danger-50);
  color: var(--danger-500);
}

.action-btn.cancel:hover {
  background: var(--danger-500);
  color: #fff;
}

.action-btn.retry {
  background: var(--warning-50);
  color: var(--warning-500);
}

.action-btn.retry:hover {
  background: var(--warning-500);
  color: #fff;
}
</style>
