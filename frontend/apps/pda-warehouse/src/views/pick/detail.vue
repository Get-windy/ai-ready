<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import {
  NavBar, Card, Button, Tag, Steps, Step, Popup, Field,
  showLoadingToast, closeToast, showToast, showConfirmDialog
} from 'vant'
import { api } from '@/api'

const router = useRouter()

interface PickItem {
  id: number
  productName: string
  productCode: string
  batchNo: string
  location: string
  quantity: number
  pickedQuantity: number
  status: number
}

const task = ref<any>(null)
const items = ref<PickItem[]>([])
const currentItem = ref<PickItem | null>(null)
const activeStep = ref(0)
const itemsLoaded = ref(false)
const exceptionShow = ref(false)
const exceptionReason = ref('')
const completeLoading = ref(false)

const taskId = Number(router.currentRoute.value.params.id)

onMounted(async () => {
  showLoadingToast({ message: '加载中...', forbidClick: true })
  try {
    const res: any = await api.pick.getDetail(taskId)
    task.value = res?.task || res
    const raw: any[] = Array.isArray(res?.items)
      ? res.items
      : Array.isArray(res?.details) ? res.details : []
    // 后端明细用 expectedQuantity/locationCode，页面按 quantity/location/pickedQuantity 展示；
    // 实拣数量默认等于应拣量（PDA 只扫码核对，不再手输数量）
    items.value = raw.map((it: any) => ({
      ...it,
      quantity: Number(it.quantity ?? it.expectedQuantity ?? 0),
      location: it.location ?? it.locationCode ?? '',
      pickedQuantity: Number(it.pickedQuantity ?? it.expectedQuantity ?? it.quantity ?? 0)
    })) as PickItem[]

    const firstPending = items.value.find(i => i.status === 0)
    if (firstPending) {
      currentItem.value = firstPending
    }
  } catch (err: any) {
    console.error('[拣货详情] 加载失败', err)
    showToast(err?.message || '加载失败')
  } finally {
    itemsLoaded.value = true
    closeToast()
  }
})

const handleScanProduct = () => {
  router.push({
    path: '/pick/scan',
    query: { taskId: task.value?.id, itemId: currentItem.value?.id }
  })
}

const handleConfirmPick = async () => {
  if (!currentItem.value) return

  showLoadingToast({ message: '确认中...', forbidClick: true })
  try {
    await api.pick.confirmItem(currentItem.value.id, currentItem.value.pickedQuantity)
    showToast('拣货成功')

    currentItem.value.status = 1
    const nextItem = items.value.find(i => i.status === 0)
    if (nextItem) {
      currentItem.value = nextItem
    } else {
      showToast('拣货完成')
      router.push('/pick')
    }
  } catch (err: any) {
    console.error('[拣货] 确认失败', err)
    showToast(err?.message || '操作失败')
  } finally {
    closeToast()
  }
}

/** 异常上报：原 /pick/exception 未注册路由，改为页内弹层直接调用后端 */
const handleReportException = () => {
  if (!taskId) return
  exceptionReason.value = ''
  exceptionShow.value = true
}

const submitException = async () => {
  const reason = exceptionReason.value.trim()
  if (!reason) {
    showToast('请填写异常原因')
    return
  }
  exceptionShow.value = false
  showLoadingToast({ message: '提交中...', forbidClick: true })
  try {
    await api.pick.reportException(taskId, reason)
    showToast('异常已上报')
  } catch (err: any) {
    showToast(err?.message || '异常上报失败')
  } finally {
    closeToast()
  }
}

/** 完成拣货：后端在此释放冻结并生成发货任务 */
const handleCompletePick = async () => {
  if (!taskId) return
  try {
    await showConfirmDialog({
      title: '完成拣货',
      message: '完成后将释放冻结库存并生成发货任务，确定继续？',
      confirmButtonText: '确定完成'
    })
  } catch {
    return
  }

  completeLoading.value = true
  showLoadingToast({ message: '提交中...', forbidClick: true })
  try {
    await api.pick.completePick(taskId)
    showToast('拣货已完成')
    router.push('/pick')
  } catch (err: any) {
    showToast(err?.message || '完成拣货失败')
  } finally {
    completeLoading.value = false
    closeToast()
  }
}

const getProgress = () => {
  if (items.value.length === 0) return 0
  const picked = items.value.filter(i => i.status === 1).length
  return Math.round((picked / items.value.length) * 100)
}
</script>

<template>
  <div class="pick-detail-page">
    <NavBar
      title="拣货详情"
      left-arrow
      @click-left="router.back()"
    />

    <div class="task-info">
      <div class="info-header">
        <span class="task-no">{{ task?.taskNo }}</span>
        <Tag color="#07c160">拣货</Tag>
      </div>
      <div class="progress-info">
        <span>进度: {{ getProgress() }}%</span>
        <span>{{ items.filter(i => i.status === 1).length }}/{{ items.length }}</span>
      </div>
    </div>

    <Steps :active="activeStep" active-color="#07c160">
      <Step>扫描库位</Step>
      <Step>扫描商品</Step>
      <Step>确认数量</Step>
      <Step>完成拣货</Step>
    </Steps>

    <div v-if="currentItem" class="current-item">
      <Card class="item-card">
        <template #title>
          <div class="item-header">
            <span class="product-name">{{ currentItem.productName }}</span>
            <Tag :color="currentItem.status === 0 ? '#1988fa' : '#07c160'">
              {{ currentItem.status === 0 ? '待拣' : '已拣' }}
            </Tag>
          </div>
        </template>

        <template #desc>
          <div class="item-info">
            <div class="info-row">
              <span class="label">商品编码:</span>
              <span class="value">{{ currentItem.productCode }}</span>
            </div>
            <div class="info-row">
              <span class="label">批次号:</span>
              <span class="value">{{ currentItem.batchNo }}</span>
            </div>
            <div class="info-row">
              <span class="label">库位:</span>
              <span class="value highlight">{{ currentItem.location }}</span>
            </div>
            <div class="info-row">
              <span class="label">拣货数量:</span>
              <span class="value quantity">{{ currentItem.quantity }}</span>
            </div>
          </div>
        </template>
      </Card>

      <div class="action-buttons">
        <Button
          type="primary"
          size="large"
          icon="scan"
          @click="handleScanProduct"
        >
          扫码拣货
        </Button>
        <Button
          type="success"
          size="large"
          icon="passed"
          @click="handleConfirmPick"
        >
          确认拣货
        </Button>
        <Button
          type="default"
          size="large"
          icon="warning-o"
          @click="handleReportException"
        >
          异常上报
        </Button>
      </div>
    </div>

    <div class="item-list">
      <div class="list-title">拣货清单</div>
      <div v-if="itemsLoaded && items.length === 0" class="detail-empty">
        后端未返回拣货明细（当前详情接口仅返回任务头），无法逐行拣货；可直接点击下方「完成拣货」。
      </div>
      <div
        v-for="item in items"
        :key="item.id"
        class="list-item"
        :class="{ completed: item.status === 1 }"
        @click="currentItem = item"
      >
        <div class="item-name">{{ item.productName }}</div>
        <div class="item-location">{{ item.location }}</div>
        <div class="item-quantity">{{ item.quantity }} 件</div>
        <Tag
          v-if="item.status === 1"
          color="#07c160"
        >
          已拣
        </Tag>
      </div>
    </div>

    <div class="complete-section">
      <Button
        type="primary"
        size="large"
        block
        :loading="completeLoading"
        @click="handleCompletePick"
      >
        完成拣货
      </Button>
    </div>

    <Popup v-model:show="exceptionShow" position="bottom" round>
      <div class="exception-panel">
        <div class="exception-title">拣货异常上报</div>
        <Field
          v-model:value="exceptionReason"
          type="textarea"
          rows="3"
          placeholder="请填写异常原因（如商品破损、库位无货等）"
        />
        <Button type="danger" block @click="submitException">提交异常</Button>
      </div>
    </Popup>
  </div>
</template>

<style lang="scss" scoped>
.pick-detail-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
  padding-bottom: 20px;
}

.task-info {
  padding: 16px;
  background: var(--surface, #fff);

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
    color: var(--text-3, #64748b);
  }
}

.current-item {
  margin: 16px;

  .item-card {
    .item-header {
      display: flex;
      justify-content: space-between;
      align-items: center;

      .product-name {
        font-size: 16px;
        font-weight: 600;
      }
    }

    .item-info {
      .info-row {
        display: flex;
        margin-top: 8px;

        .label {
          width: 80px;
          color: var(--text-3, #64748b);
        }

        .value {
          color: var(--text-1, #0f172a);

          &.highlight {
            color: var(--brand-500, #2f6bff);
            font-weight: 600;
          }

          &.quantity {
            color: var(--danger-500, #e5484d);
            font-weight: 600;
          }
        }
      }
    }
  }
}

.action-buttons {
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin-top: 16px;
}

.item-list {
  margin: 16px;
  background: var(--surface, #fff);
  border-radius: 8px;

  .list-title {
    padding: 12px;
    font-size: 16px;
    font-weight: 600;
    border-bottom: 1px solid var(--border-subtle, #eef2f7);
  }

  .list-item {
    display: flex;
    align-items: center;
    padding: 12px;
    border-bottom: 1px solid var(--border-subtle, #eef2f7);

    .item-name {
      flex: 1;
      font-size: 14px;
    }

    .item-location {
      color: var(--brand-500, #2f6bff);
      margin-right: 12px;
    }

    .item-quantity {
      color: var(--text-3, #64748b);
      margin-right: 8px;
    }

    &.completed {
      opacity: 0.7;
    }

    &:last-child {
      border-bottom: none;
    }
  }

  .detail-empty {
    padding: 20px 12px;
    color: var(--text-3, #64748b);
    font-size: 13px;
    line-height: 1.6;
  }
}

.complete-section {
  margin: 16px;
}

.exception-panel {
  padding: 16px 16px calc(16px + env(safe-area-inset-bottom, 0px));
  display: flex;
  flex-direction: column;
  gap: 12px;

  .exception-title {
    font-size: 16px;
    font-weight: 600;
    text-align: center;
  }
}
</style>
