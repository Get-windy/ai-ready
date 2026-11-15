<script setup lang="ts">
/**
 * 订单详情 —— 真实读取 DMS 配送任务（`GET /api/dms/task/{id}`）。
 *
 * 2026-11-15：原 `/api/v1/delivery/orders/{id}` 假接口已删除；字段与状态机
 * 全部对齐后端 `DmsTask` / `TaskStatusEnum`。
 */
import { ref, computed, onMounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { NavBar, Button, Tag, Steps, Step, Cell, CellGroup, Empty, showLoadingToast, closeToast, showToast, showConfirmDialog } from 'vant'
import { dmsApi, taskStatusOf } from '@/api/dms'

const router = useRouter()
const route = useRoute()

const taskId = computed(() => route.params.id as string)
const task = ref<any>(null)
const loading = ref(false)

const money = (v: any) => (v == null || v === '' ? '0.00' : Number(v).toFixed(2))
const qty = (v: any) => (v == null || v === '' ? '0' : String(Number(v)))

const loadDetail = async () => {
  loading.value = true
  showLoadingToast({ message: '加载中...', forbidClick: true })
  try {
    const res: any = await dmsApi.getTaskDetail(taskId.value)
    task.value = res?.data ?? res ?? null
  } catch (e: any) {
    task.value = null
    showToast(e?.message || '加载订单详情失败')
  } finally {
    loading.value = false
    closeToast()
  }
}

onMounted(loadDetail)

/** 0 待分配 / 1 已分配 / 2 已接单 / 3 取货中 / 4 配送中 / 5 已签收 / 6 已完成 */
const stepActive = computed(() => {
  const s = task.value?.status
  if (s == null) return 0
  if (s <= 1) return 0
  if (s === 2) return 1
  if (s === 3) return 2
  if (s === 4) return 3
  return 4
})

const advance = async (to: number, label: string) => {
  showLoadingToast({ message: `${label}中...`, forbidClick: true })
  try {
    await dmsApi.updateTaskStatus(taskId.value, task.value.status, to)
    showToast({ type: 'success', message: `${label}成功` })
    await loadDetail()
  } catch (e: any) {
    showToast(e?.message || `${label}失败`)
  } finally {
    closeToast()
  }
}

const handleAccept = () => advance(2, '接单')
const handleReject = () => {
  showConfirmDialog({ title: '拒单确认', message: '确定拒接该配送任务吗？' })
    .then(() => advance(7, '拒单'))
    .catch(() => { /* 取消 */ })
}
const handlePickup = () => advance(3, '开始取货')
const handleStartDelivery = () => advance(4, '开始配送')

const handleNavigate = () => {
  const lat = task.value?.customerLat
  const lng = task.value?.customerLng
  if (lat != null && lng != null) {
    router.push({ path: '/navigation', query: { orderId: taskId.value, lat, lng, address: task.value?.customerAddress } })
  } else {
    showToast('该任务没有客户坐标，无法导航')
  }
}

const handleCallCustomer = () => {
  if (task.value?.customerPhone) {
    window.location.href = `tel:${task.value.customerPhone}`
  }
}

const handleSign = () => router.push(`/delivery/${taskId.value}/sign`)
const handleCollect = () => router.push(`/delivery/${taskId.value}/collect`)
</script>

<template>
  <div class="order-detail-page">
    <NavBar title="订单详情" left-arrow @click-left="router.back()" />

    <Empty v-if="!task && !loading" description="未找到配送任务" />

    <div v-if="task" class="detail-content">
      <div class="status-section">
        <Steps :active="stepActive" active-color="#ff976a">
          <Step>待分配</Step>
          <Step>已接单</Step>
          <Step>取货中</Step>
          <Step>配送中</Step>
          <Step>已签收</Step>
        </Steps>
      </div>

      <CellGroup inset title="任务信息">
        <Cell title="任务编号" :value="task.taskNo" />
        <Cell title="任务状态">
          <template #value>
            <Tag :color="taskStatusOf(task.status).color">{{ taskStatusOf(task.status).label }}</Tag>
          </template>
        </Cell>
        <Cell title="配送日期" :value="task.deliveryDate || '-'" />
        <Cell title="配送车辆" :value="task.vehicleName || '-'" />
        <Cell title="配送里程" :value="task.estimatedDistance != null ? `${task.estimatedDistance} km` : '-'" />
      </CellGroup>

      <CellGroup inset title="客户信息">
        <Cell title="客户名称" :value="task.customerName || '-'" />
        <Cell title="联系电话" :value="task.customerPhone || '-'">
          <template #right-icon>
            <Button v-if="task.customerPhone" size="small" type="primary" @click="handleCallCustomer">拨打</Button>
          </template>
        </Cell>
        <Cell title="配送地址" :value="task.customerAddress || '-'" :label="task.remark">
          <template #right-icon>
            <Button size="small" type="primary" @click="handleNavigate">导航</Button>
          </template>
        </Cell>
      </CellGroup>

      <CellGroup inset title="商品信息">
        <Empty v-if="!(task.items || []).length" description="无商品明细" image-size="60" />
        <div v-else class="items-list">
          <div v-for="item in task.items" :key="item.id" class="item-row">
            <div class="item-info">
              <div class="item-name">{{ item.productName }}</div>
              <div class="item-spec">{{ item.spec || '' }}</div>
              <div class="item-quantity">x{{ qty(item.quantity) }}</div>
            </div>
            <div class="item-price">¥{{ money(item.amount) }}</div>
          </div>
        </div>
      </CellGroup>

      <CellGroup inset title="金额信息">
        <Cell title="发货金额" :value="`¥${money(task.goodsAmount)}`" />
        <Cell title="代收金额" :value="`¥${money(task.collectOnDelivery)}`" value-class="amount-value" />
        <Cell title="配送费" :value="`¥${money(task.deliveryFee)}`" />
      </CellGroup>

      <div class="action-buttons">
        <template v-if="task.status === 1">
          <Button type="primary" size="large" block @click="handleAccept">接单</Button>
          <Button size="large" block @click="handleReject">拒单</Button>
        </template>

        <Button
          v-if="task.status === 2"
          type="primary"
          size="large"
          block
          @click="handlePickup"
        >
          开始取货
        </Button>

        <Button
          v-if="task.status === 3"
          type="primary"
          size="large"
          block
          @click="handleStartDelivery"
        >
          开始配送
        </Button>

        <template v-if="task.status === 4">
          <Button type="primary" size="large" block @click="handleSign">签收</Button>
          <Button
            v-if="Number(task.collectOnDelivery) > 0"
            type="warning"
            size="large"
            block
            @click="handleCollect"
          >
            收款
          </Button>
        </template>
      </div>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.order-detail-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
  padding-bottom: 20px;
}

.status-section {
  padding: 16px;
  background: var(--surface, #fff);
}

.items-list {
  padding: 12px;

  .item-row {
    display: flex;
    align-items: center;
    padding: 8px 0;

    .item-info {
      flex: 1;

      .item-name {
        font-size: 14px;
        color: var(--text-1, #0f172a);
      }

      .item-spec {
        font-size: 12px;
        color: var(--text-3, #64748b);
        margin-top: 2px;
      }

      .item-quantity {
        font-size: 12px;
        color: var(--text-3, #64748b);
        margin-top: 2px;
      }
    }

    .item-price {
      font-size: 14px;
      color: var(--text-1, #0f172a);
    }
  }
}

.amount-value {
  color: var(--danger-500, #e5484d);
  font-weight: 600;
}

.action-buttons {
  padding: 16px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
</style>
