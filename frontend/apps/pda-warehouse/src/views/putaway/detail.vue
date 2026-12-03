<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { NavBar, Button, Tag, showLoadingToast, closeToast, showToast } from 'vant'
import { api } from '@/api'

const router = useRouter()
const route = useRoute()

const taskId = Number(route.params.id)
const task = ref<any>(null)
const items = ref<any[]>([])

onMounted(async () => {
  showLoadingToast({ message: '加载中...', forbidClick: true })
  try {
    const res = await api.task.getDetail(taskId, 'PUTAWAY')
    task.value = (res as any)?.task || res
    items.value = (res as any)?.items || (res as any)?.details || []
  } catch (err) {
    console.error('[上架详情] 加载失败', err)
    showToast('加载失败')
  } finally {
    closeToast()
  }
})

const handleScanPutaway = () => {
  router.push({ path: '/putaway/scan', query: { taskId: String(taskId) } })
}

const handleCompleteTask = async () => {
  showLoadingToast({ message: '完成中...', forbidClick: true })
  try {
    await api.task.complete(taskId, 'PUTAWAY')
    showToast('上架完成')
    router.push('/putaway')
  } catch (err: any) {
    console.error('[上架] 完成失败', err)
    showToast(err?.message || '操作失败')
  } finally {
    closeToast()
  }
}

const getProgress = () => {
  if (!items.value.length) return 0
  const done = items.value.filter((i: any) => i.status === 1 || i.status === 'completed').length
  return Math.round((done / items.value.length) * 100)
}
</script>

<template>
  <div class="putaway-detail-page">
    <NavBar
      title="上架详情"
      left-arrow
      @click-left="router.back()"
    />

    <div class="task-info">
      <div class="info-header">
        <span class="task-no">{{ task?.taskNo }}</span>
        <Tag :color="task?.status === 0 ? 'var(--text-3)' : task?.status === 1 ? 'var(--brand-500)' : 'var(--success-500)'">
          {{ task?.status === 0 ? '待上架' : task?.status === 1 ? '上架中' : '已完成' }}
        </Tag>
      </div>
      <div class="progress-info">
        <span>进度: {{ getProgress() }}%</span>
        <span>{{ items.filter((i: any) => i.status === 1 || i.status === 'completed').length }}/{{ items.length }}</span>
      </div>
    </div>

    <div class="item-list">
      <div class="list-title">上架清单</div>
      <div
        v-for="item in items"
        :key="item.id"
        class="list-item"
        :class="{ completed: item.status === 1 || item.status === 'completed' }"
      >
        <div class="item-main">
          <div class="item-name">{{ item.productName }}</div>
          <div class="item-meta">
            <span class="meta-label">数量:</span>
            <span class="meta-value">{{ item.quantity }}</span>
          </div>
        </div>
        <Tag
          :color="item.status === 1 || item.status === 'completed' ? 'var(--success-500)' : 'var(--text-3)'"
        >
          {{ item.status === 1 || item.status === 'completed' ? '已完成' : '待处理' }}
        </Tag>
      </div>
    </div>

    <div class="action-buttons">
      <Button
        type="primary"
        size="large"
        icon="scan"
        @click="handleScanPutaway"
      >
        扫码上架
      </Button>
      <Button
        v-if="task?.status === 1"
        type="success"
        size="large"
        icon="passed"
        @click="handleCompleteTask"
      >
        完成任务
      </Button>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.putaway-detail-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 20px;
}

.task-info {
  padding: 16px;
  background: var(--surface);

  .info-header {
    display: flex;
    justify-content: space-between;
    align-items: center;

    .task-no {
      font-size: 18px;
      font-weight: 600;
    }
  }

  .progress-info {
    display: flex;
    justify-content: space-between;
    margin-top: 8px;
    color: var(--text-3);
  }
}

.item-list {
  margin: 16px;
  background: var(--surface);
  border-radius: var(--radius-control);

  .list-title {
    padding: 12px;
    font-size: 16px;
    font-weight: 600;
    border-bottom: 1px solid var(--border-subtle);
  }

  .list-item {
    padding: 12px;
    border-bottom: 1px solid var(--border-subtle);

    .item-main {
      display: flex;
      justify-content: space-between;
      align-items: center;

      .item-name {
        font-size: 14px;
        font-weight: 500;
      }

      .item-meta {
        .meta-label {
          color: var(--text-3);
        }
        .meta-value {
          color: var(--text-1);
          font-weight: 600;
        }
      }
    }

    &.completed {
      opacity: 0.7;
    }

    &:last-child {
      border-bottom: none;
    }
  }
}

.action-buttons {
  margin: 16px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
</style>
