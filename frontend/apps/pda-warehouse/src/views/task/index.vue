<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { NavBar, Tabs, Tab, Card, Button, Tag, Empty, showToast, showLoadingToast, closeToast } from 'vant'
import { api } from '@/api'
import type { PdaTaskItem } from '@/types'

const router = useRouter()
const activeTab = ref('all')

interface Task {
  id: number
  taskNo: string
  taskType: string
  status: number
  warehouseName: string
  createTime: string
}

const tasks = ref<Task[]>([])
const loading = ref(false)
const pendingTasks = ref<Task[]>([])
const inProgressTasks = ref<Task[]>([])
const completedTasks = ref<Task[]>([])

// 类型色只用于区分任务种类（语义色 + 少量强调色），统一走 token 以便暗色跟随
const taskTypeMap: Record<string, { label: string; color: string }> = {
  RECEIPT: { label: '收货', color: 'var(--brand-500)' },
  PUTAWAY: { label: '上架', color: 'var(--accent-violet)' },
  PICK: { label: '拣货', color: 'var(--success-500)' },
  MOVE: { label: '移库', color: 'var(--warning-500)' },
  CHECK: { label: '盘点', color: 'var(--accent-teal)' },
  SHIP: { label: '发货', color: 'var(--brand-500)' },
}

const statusMap: Record<number, { label: string; color: string }> = {
  0: { label: '待处理', color: 'var(--text-3)' },
  1: { label: '进行中', color: 'var(--brand-500)' },
  2: { label: '已完成', color: 'var(--success-500)' },
  3: { label: '已取消', color: 'var(--text-3)' },
  4: { label: '异常', color: 'var(--danger-500)' },
}

onMounted(async () => {
  loading.value = true
  showLoadingToast({ message: '加载中...', forbidClick: true })
  try {
    const res = await api.task.getList()
    const list = (res as unknown as PdaTaskItem[]).map(t => ({
      id: t.taskId,
      taskNo: t.taskNo,
      taskType: t.taskType,
      status: t.status,
      warehouseName: t.warehouseName,
      createTime: t.createTime,
    }))
    tasks.value = list
    pendingTasks.value = list.filter(t => t.status === 0)
    inProgressTasks.value = list.filter(t => t.status === 1)
    completedTasks.value = list.filter(t => t.status === 2)
  } catch (err) {
    console.error('[任务] 加载失败', err)
    showToast('加载任务列表失败')
  } finally {
    loading.value = false
    closeToast()
  }
})

const handleTaskClick = (task: Task) => {
  const routeMap: Record<string, string> = {
    RECEIPT: `/receive/${task.id}`,
    PUTAWAY: `/putaway/${task.id}`,
    PICK: `/pick/${task.id}`,
    MOVE: `/move/${task.id}`,
    CHECK: `/check/${task.id}`,
    SHIP: `/ship/${task.id}`,
  }
  router.push(routeMap[task.taskType] || `/task/${task.id}?type=${task.taskType}`)
}

const handleStartTask = async (task: Task) => {
  showLoadingToast({ message: '开始处理...', forbidClick: true })
  try {
    await api.task.start(task.id, task.taskType)
    handleTaskClick(task)
  } catch (err) {
    console.error('[任务] 开始失败', err)
  } finally {
    closeToast()
  }
}
</script>

<template>
  <div class="task-page">
    <NavBar title="任务列表" />

    <Tabs v-model:active="activeTab" sticky>
      <Tab name="all" title="全部">
        <div class="task-list">
          <!-- 加载骨架：首屏无数据时先给出结构，避免白屏 + Toast 一闪而过 -->
          <template v-if="loading && tasks.length === 0">
            <div v-for="n in 3" :key="`sk-${n}`" class="task-skeleton">
              <van-skeleton title :row="2" :row-width="['100%', '70%']" />
            </div>
          </template>

          <div v-else-if="tasks.length === 0" class="empty-container">
            <Empty description="暂无任务" />
          </div>

          <Card
            v-for="task in tasks"
            :key="task.id"
            class="task-card"
            @click="handleTaskClick(task)"
          >
            <template #title>
              <div class="task-header">
                <span class="task-no">{{ task.taskNo }}</span>
                <Tag :color="taskTypeMap[task.taskType]?.color || 'var(--text-3)'">
                  {{ taskTypeMap[task.taskType]?.label || task.taskType }}
                </Tag>
              </div>
            </template>

            <template #desc>
              <div class="task-info">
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
              <div class="task-footer">
                <Tag :color="statusMap[task.status]?.color || 'var(--text-3)'">
                  {{ statusMap[task.status]?.label || task.status }}
                </Tag>
              </div>
            </template>
          </Card>
        </div>
      </Tab>

      <Tab name="pending" title="待处理">
        <div class="task-list">
          <Card
            v-for="task in pendingTasks"
            :key="task.id"
            class="task-card"
          >
            <template #title>
              <div class="task-header">
                <span class="task-no">{{ task.taskNo }}</span>
                <Tag :color="taskTypeMap[task.taskType]?.color || 'var(--text-3)'">
                  {{ taskTypeMap[task.taskType]?.label || task.taskType }}
                </Tag>
              </div>
            </template>

            <template #footer>
              <Button
                type="primary"
                size="small"
                @click="handleStartTask(task)"
              >
                开始处理
              </Button>
            </template>
          </Card>
        </div>
      </Tab>

      <Tab name="in_progress" title="进行中">
        <div class="task-list">
          <Card
            v-for="task in inProgressTasks"
            :key="task.id"
            class="task-card"
            @click="handleTaskClick(task)"
          >
            <template #title>
              <div class="task-header">
                <span class="task-no">{{ task.taskNo }}</span>
                <Tag :color="taskTypeMap[task.taskType]?.color || 'var(--text-3)'">
                  {{ taskTypeMap[task.taskType]?.label || task.taskType }}
                </Tag>
              </div>
            </template>
          </Card>
        </div>
      </Tab>

      <Tab name="completed" title="已完成">
        <div class="task-list">
          <Card
            v-for="task in completedTasks"
            :key="task.id"
            class="task-card completed"
          >
            <template #title>
              <div class="task-header">
                <span class="task-no">{{ task.taskNo }}</span>
                <Tag color="var(--success-500)">已完成</Tag>
              </div>
            </template>
          </Card>
        </div>
      </Tab>
    </Tabs>
  </div>
</template>

<style lang="scss" scoped>
.task-page {
  min-height: 100vh;
  /* 100dvh 跟随真实视口（移动端地址栏伸缩时 100vh 会溢出） */
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 60px;
}

.task-skeleton {
  padding: 16px;
  margin-bottom: 12px;
  background: var(--surface);
  border-radius: var(--radius-lg, 14px);
}

.empty-container {
  padding: 60px 20px;
  text-align: center;
}

.task-list {
  padding: 12px;
}

.task-card {
  margin-bottom: 12px;

  .task-header {
    display: flex;
    justify-content: space-between;
    align-items: center;

    .task-no {
      font-size: 16px;
      font-weight: 600;
    }
  }

  .task-info {
    .info-row {
      display: flex;
      margin-top: 8px;

      .label {
        width: 80px;
        color: var(--text-3);
      }

      .value {
        color: var(--text-1);
      }
    }
  }

  .task-footer {
    display: flex;
    align-items: center;
    gap: 8px;
  }

  &.completed {
    opacity: 0.7;
  }
}
</style>
