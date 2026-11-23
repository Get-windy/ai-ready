<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { NavBar, Card, Button, Tag, Empty, showLoadingToast, closeToast, showToast } from 'vant'
import { api } from '@/api'
import type { PdaTaskItem } from '@/types'

const router = useRouter()

interface PickTaskItem {
  id: number
  taskNo: string
  status: number
  warehouseName: string
  createTime: string
}

const pickTasks = ref<PickTaskItem[]>([])
const loading = ref(false)

// 状态色走 token，暗色主题下自动跟随
const statusMap: Record<number, { label: string; color: string }> = {
  0: { label: '待拣货', color: 'var(--text-3)' },
  1: { label: '拣货中', color: 'var(--brand-500)' },
  2: { label: '已完成', color: 'var(--success-500)' },
  3: { label: '缺货', color: 'var(--warning-500)' },
  4: { label: '已取消', color: 'var(--text-3)' },
}

onMounted(() => {
  loadPickTasks()
})

const loadPickTasks = async () => {
  loading.value = true
  showLoadingToast({ message: '加载中...', forbidClick: true })

  try {
    const tasks = await api.task.getList()
    pickTasks.value = (tasks as unknown as PdaTaskItem[])
      .filter(t => t.taskType === 'PICK')
      .map(t => ({
        id: t.taskId,
        taskNo: t.taskNo,
        status: t.status,
        warehouseName: t.warehouseName,
        createTime: t.createTime,
      }))
  } catch (err) {
    console.error('[拣货] 加载失败', err)
    showToast('加载任务失败')
    pickTasks.value = []
  } finally {
    loading.value = false
    closeToast()
  }
}

const handleStartPick = async (task: PickTaskItem) => {
  showLoadingToast({ message: '开始拣货...', forbidClick: true })
  try {
    await api.task.start(task.id, 'PICK')
    showToast('开始拣货')
    router.push(`/pick/${task.id}`)
  } catch (err) {
    console.error('[拣货] 开始失败', err)
    showToast('操作失败')
  } finally {
    closeToast()
  }
}

const handleScanPick = () => {
  router.push('/pick/scan')
}

const handleViewDetail = (task: PickTaskItem) => {
  router.push(`/pick/${task.id}`)
}
</script>

<template>
  <div class="pick-page">
    <NavBar title="拣货任务">
      <template #right>
        <Button size="small" type="primary" @click="handleScanPick">
          扫码
        </Button>
      </template>
    </NavBar>
    
    <div class="pick-list">
      <Empty v-if="pickTasks.length === 0 && !loading" description="暂无拣货任务" />
      
      <Card 
        v-for="task in pickTasks"
        :key="task.id"
        class="pick-card"
      >
        <template #title>
          <div class="card-header">
            <span class="task-no">{{ task.taskNo }}</span>
            <Tag :color="statusMap[task.status]?.color || 'var(--text-3)'">
              {{ statusMap[task.status]?.label || task.status }}
            </Tag>
          </div>
        </template>
        
        <template #desc>
          <div class="card-info">
            <div class="info-row">
              <span class="label">仓库:</span>
              <span class="value">{{ task.warehouseName }}</span>
            </div>
            <div class="info-row">
              <span class="label">创建时间:</span>
              <span class="value">{{ task.createTime }}</span>
            </div>
          </div>
        </template>

        <template #footer>
          <div class="card-actions">
            <Button
              v-if="task.status === 0"
              type="primary"
              size="small"
              @click="handleStartPick(task)"
            >
              开始拣货
            </Button>
            <Button
              v-if="task.status === 1"
              type="primary"
              size="small"
              @click="handleScanPick"
            >
              扫码拣货
            </Button>
            <Button 
              type="default" 
              size="small"
              @click="handleViewDetail(task)"
            >
              详情
            </Button>
          </div>
        </template>
      </Card>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.pick-page {
  min-height: 100vh;
  /* 100dvh 跟随真实视口 */
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 60px;
}

.pick-list {
  padding: 12px;
}

.pick-card {
  margin-bottom: 12px;
  
  .card-header {
    display: flex;
    align-items: center;
    gap: 8px;
    
    .task-no {
      font-size: 14px;
      font-weight: 600;
    }
  }
  
  .card-info {
    .info-row {
      display: flex;
      margin-top: 4px;
      
      .label {
        width: 70px;
        color: var(--text-3);
      }
      
      .value {
        color: var(--text-1);
        
        &.deadline {
          color: var(--warning-500);
        }
      }
    }
  }
  
  /* 进度条：4px 在 PDA 屏幕上几乎看不见，加粗到 8px 并保留右侧文字进度 */
  .progress-bar {
    height: 8px;
    background: var(--border-subtle);
    border-radius: var(--radius-pill, 999px);
    margin-top: 12px;
    overflow: hidden;

    .progress-fill {
      height: 100%;
      border-radius: var(--radius-pill, 999px);
      background: var(--success-500);
      transition: width 0.3s;
    }
  }

  .progress-row {
    display: flex;
    align-items: center;
    gap: 8px;
  }

  .progress-text {
    flex-shrink: 0;
    font-size: 14px;
    color: var(--text-2);
    font-variant-numeric: tabular-nums;
  }
  
  .card-actions {
    display: flex;
    gap: 8px;
    justify-content: flex-end;
  }
}
</style>