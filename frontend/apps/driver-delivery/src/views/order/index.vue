<script setup lang="ts">
/**
 * 司机端「我的订单」—— 真实读取 DMS 配送任务（`/dms/task/page`）。
 *
 * 2026-11-15：删除原 `/api/v1/delivery/orders/**` 假接口（后端无该控制器，页面永远空列表）。
 * 状态按后端 `TaskStatusEnum` 分组：1 已分配 → 2 已接单 → 3 取货中 → 4 配送中 → 5/6 已完结。
 */
import { ref, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { NavBar, Tabs, Tab, Card, Button, Tag, Empty, Skeleton, showLoadingToast, closeToast, showToast, Dialog } from 'vant'
import { dmsApi, fetchMyTasks, taskStatusOf, type DmsTaskRow } from '@/api/dms'

const router = useRouter()
const activeTab = ref('pending')
const tasks = ref<DmsTaskRow[]>([])
const loading = ref(false)

const pendingTasks = computed(() => tasks.value.filter(t => t.status === 1))
const acceptedTasks = computed(() => tasks.value.filter(t => t.status === 2))
const deliveringTasks = computed(() => tasks.value.filter(t => t.status === 3 || t.status === 4))
const completedTasks = computed(() => tasks.value.filter(t => t.status === 5 || t.status === 6))

const money = (v: any) => (v == null || v === '' ? '0.00' : Number(v).toFixed(2))
const qty = (v: any) => (v == null || v === '' ? '0' : String(Number(v)))

const loadOrders = async () => {
  loading.value = true
  showLoadingToast({ message: '加载中...', forbidClick: true })
  try {
    const { records } = await fetchMyTasks({ statusList: '1,2,3,4,5,6', size: 100 })
    tasks.value = records
  } catch (e: any) {
    tasks.value = []
    showToast(e?.message || '加载订单失败')
  } finally {
    loading.value = false
    closeToast()
  }
}

onMounted(loadOrders)

/** 状态机流转（与后端 TaskStatusEnum.canTransitionTo 一致） */
const advance = async (task: DmsTaskRow, to: number, label: string) => {
  showLoadingToast({ message: `${label}中...`, forbidClick: true })
  try {
    await dmsApi.updateTaskStatus(task.id, task.status, to)
    showToast({ type: 'success', message: `${label}成功` })
    loadOrders()
  } catch (e: any) {
    showToast(e?.message || `${label}失败`)
  } finally {
    closeToast()
  }
}

const handleAccept = (task: DmsTaskRow) => {
  Dialog.confirm({ title: '接单确认', message: `确定接单 ${task.taskNo} 吗？` })
    .then(() => advance(task, 2, '接单'))
    .catch(() => { /* 取消 */ })
}

const handleReject = (task: DmsTaskRow) => {
  Dialog.confirm({ title: '拒单确认', message: `确定拒单 ${task.taskNo} 吗？` })
    .then(() => advance(task, 7, '拒单'))
    .catch(() => { /* 取消 */ })
}

const nextAction = (task: DmsTaskRow): { to: number; label: string } | null => {
  if (task.status === 2) return { to: 3, label: '开始取货' }
  if (task.status === 3) return { to: 4, label: '开始配送' }
  return null
}

const handleNext = (task: DmsTaskRow) => {
  const action = nextAction(task)
  if (action) advance(task, action.to, action.label)
}

const handleViewDetail = (task: DmsTaskRow) => router.push(`/delivery/${task.id}`)
const handleNavigate = (task: DmsTaskRow) => router.push(`/map/navigation/${task.id}`)
const handleSign = (task: DmsTaskRow) => router.push(`/delivery/${task.id}/sign`)
</script>

<template>
  <div class="order-page">
    <NavBar title="我的订单" />

    <Tabs v-model:active="activeTab" sticky>
      <Tab name="pending" title="待接单">
        <div class="order-list">
          <!-- 首屏骨架：首次拉取期间避免整屏空白 -->
          <div v-if="loading && pendingTasks.length === 0" class="order-skeleton" aria-busy="true">
            <Card v-for="i in 3" :key="i" class="order-card">
              <Skeleton title :row="3" />
            </Card>
          </div>

          <div v-if="pendingTasks.length === 0 && !loading" class="empty-container">
            <Empty description="暂无待接订单" />
          </div>

          <Card v-for="task in pendingTasks" :key="task.id" class="order-card">
            <template #title>
              <div class="order-header">
                <span class="order-no">{{ task.taskNo }}</span>
                <Tag :color="taskStatusOf(task.status).color">{{ taskStatusOf(task.status).label }}</Tag>
              </div>
            </template>

            <template #desc>
              <div class="order-info">
                <div class="info-row">
                  <span class="label">客户:</span>
                  <span class="value">{{ task.customerName || '-' }} {{ task.customerPhone || '' }}</span>
                </div>
                <div class="info-row">
                  <span class="label">地址:</span>
                  <span class="value address">{{ task.customerAddress || '-' }}</span>
                </div>
                <div class="info-row">
                  <span class="label">数量:</span>
                  <span class="value">{{ qty(task.totalQuantity) }}</span>
                </div>
                <div class="info-row">
                  <span class="label">代收:</span>
                  <span class="value amount">¥{{ money(task.collectOnDelivery) }}</span>
                </div>
                <div class="info-row" v-if="task.deliveryDate">
                  <span class="label">日期:</span>
                  <span class="value">{{ task.deliveryDate }}</span>
                </div>
              </div>
            </template>

            <template #footer>
              <div class="order-actions">
                <Button type="primary" size="small" @click="handleAccept(task)">接单</Button>
                <Button type="default" size="small" @click="handleReject(task)">拒单</Button>
                <Button type="default" size="small" @click="handleViewDetail(task)">详情</Button>
              </div>
            </template>
          </Card>
        </div>
      </Tab>

      <Tab name="accepted" title="已接单">
        <div class="order-list">
          <div v-if="acceptedTasks.length === 0 && !loading" class="empty-container">
            <Empty description="暂无已接订单" />
          </div>

          <Card v-for="task in acceptedTasks" :key="task.id" class="order-card">
            <template #title>
              <div class="order-header">
                <span class="order-no">{{ task.taskNo }}</span>
                <Tag :color="taskStatusOf(task.status).color">{{ taskStatusOf(task.status).label }}</Tag>
              </div>
            </template>

            <template #desc>
              <div class="order-info">
                <div class="info-row">
                  <span class="label">地址:</span>
                  <span class="value address">{{ task.customerAddress || '-' }}</span>
                </div>
              </div>
            </template>

            <template #footer>
              <div class="order-actions">
                <Button type="primary" size="small" @click="handleNext(task)">{{ nextAction(task)!.label }}</Button>
                <Button type="default" size="small" @click="handleNavigate(task)">导航</Button>
                <Button type="default" size="small" @click="handleViewDetail(task)">详情</Button>
              </div>
            </template>
          </Card>
        </div>
      </Tab>

      <Tab name="delivering" title="配送中">
        <div class="order-list">
          <div v-if="deliveringTasks.length === 0 && !loading" class="empty-container">
            <Empty description="暂无进行中的配送" />
          </div>

          <Card
            v-for="task in deliveringTasks"
            :key="task.id"
            class="order-card delivering"
            @click="handleViewDetail(task)"
          >
            <template #title>
              <div class="order-header">
                <span class="order-no">{{ task.taskNo }}</span>
                <Tag :color="taskStatusOf(task.status).color">{{ taskStatusOf(task.status).label }}</Tag>
              </div>
            </template>

            <template #desc>
              <div class="order-info">
                <div class="info-row">
                  <span class="label">地址:</span>
                  <span class="value address">{{ task.customerAddress || '-' }}</span>
                </div>
                <div class="info-row">
                  <span class="label">代收:</span>
                  <span class="value amount">¥{{ money(task.collectOnDelivery) }}</span>
                </div>
              </div>
            </template>

            <template #footer>
              <div class="order-actions">
                <Button v-if="nextAction(task)" type="primary" size="small" @click.stop="handleNext(task)">
                  {{ nextAction(task)!.label }}
                </Button>
                <Button
                  v-if="task.status === 4"
                  type="success"
                  size="small"
                  @click.stop="handleSign(task)"
                >
                  签收
                </Button>
              </div>
            </template>
          </Card>
        </div>
      </Tab>

      <Tab name="completed" title="已完成">
        <div class="order-list">
          <div v-if="completedTasks.length === 0 && !loading" class="empty-container">
            <Empty description="暂无已完成订单" />
          </div>

          <Card v-for="task in completedTasks" :key="task.id" class="order-card completed">
            <template #title>
              <div class="order-header">
                <span class="order-no">{{ task.taskNo }}</span>
                <Tag :color="taskStatusOf(task.status).color">{{ taskStatusOf(task.status).label }}</Tag>
              </div>
            </template>
          </Card>
        </div>
      </Tab>
    </Tabs>
  </div>
</template>

<style lang="scss" scoped>
.order-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 60px;
}

.empty-container {
  padding: 60px 20px;
  text-align: center;
}

.order-skeleton {
  padding: 4px 0;
}

.order-list {
  padding: 12px;
}

.order-card {
  margin-bottom: 12px;

  .order-header {
    display: flex;
    justify-content: space-between;
    align-items: center;

    .order-no {
      font-size: 16px;
      font-weight: 600;
    }
  }

  .order-info {
    .info-row {
      display: flex;
      margin-top: 8px;

      .label {
        width: 60px;
        color: var(--text-3);
      }

      .value {
        color: var(--text-1);

        &.address {
          flex: 1;
          word-break: break-all;
        }

        &.amount {
          color: var(--danger-500);
          font-weight: 600;
        }
      }
    }
  }

  .order-actions {
    display: flex;
    gap: 8px;
    justify-content: flex-end;
  }

  &.delivering {
    cursor: pointer;
  }

  &.completed {
    opacity: 0.7;
  }
}
</style>
