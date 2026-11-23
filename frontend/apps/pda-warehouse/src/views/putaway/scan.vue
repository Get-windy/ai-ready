<script setup lang="ts">
import { ref, onMounted, nextTick } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { NavBar, Field, Button, Card, Tag, Dialog, showLoadingToast, closeToast, showToast } from 'vant'
import { api } from '@/api'
import { playScanError, playScanSuccess, primeScanFeedback } from '@/utils/scanFeedback'

const router = useRouter()
const route = useRoute()

const taskId = Number(route.query.taskId) || 0
const productCode = ref('')
const targetLocation = ref('')
const scannedItems = ref<any[]>([])
const scanning = ref(false)
// 扫码输入框：扫描枪走键盘模式，必须把焦点稳定留在商品条码输入框
const scanFieldRef = ref<any>(null)
const scanInputRef = ref<HTMLInputElement | null>(null)

/** 回焦商品条码输入框（Vant Field 若无 focus 方法则落到内部 input 元素） */
const focusScanInput = async () => {
  await nextTick()
  const field = scanFieldRef.value
  if (typeof field?.focus === 'function') {
    field.focus()
    return
  }
  scanInputRef.value?.focus()
}

onMounted(async () => {
  primeScanFeedback()
  if (!taskId) {
    showToast('请从上架任务中选择')
  }
  await focusScanInput()
})

const handleScanProduct = async () => {
  if (!productCode.value) {
    playScanError()
    Dialog.alert({ message: '请输入或扫描商品条码' })
    await focusScanInput()
    return
  }

  scanning.value = true
  showLoadingToast({ message: '验证中...', forbidClick: true })

  try {
    // 服务端核对：商品/批次必须在上架任务明细中
    const res: any = await api.putaway.scan(taskId, productCode.value)
    if (!res?.scanned) {
      playScanError()
      scannedItems.value.push({
        productCode: productCode.value,
        productName: res?.message || '未匹配商品',
        quantity: 0,
        targetLocation: targetLocation.value || '',
        status: 'error'
      })
      showToast(res?.message || '未匹配到商品')
      return
    }
    playScanSuccess()
    scannedItems.value.push({
      productCode: productCode.value,
      productName: res?.productName || '未知商品',
      quantity: res?.quantity || 1,
      targetLocation: targetLocation.value || res?.toLocationCode || '',
      status: 'success'
    })
    showToast('扫码成功')
  } catch (err: any) {
    playScanError()
    showToast(err?.message || '商品验证失败')
    scannedItems.value.push({
      productCode: productCode.value,
      productName: err?.message || '扫描失败',
      quantity: 1,
      targetLocation: '',
      status: 'error'
    })
  } finally {
    scanning.value = false
    productCode.value = ''
    targetLocation.value = ''
    closeToast()
    await focusScanInput()
  }
}

const handleConfirmPutaway = async () => {
  if (scannedItems.value.length === 0) {
    Dialog.alert({ message: '请先扫码上架' })
    return
  }

  Dialog.confirm({
    title: '确认上架',
    message: `已扫描 ${scannedItems.value.length} 件商品，确认上架？`
  }).then(async () => {
    showLoadingToast({ message: '确认中...', forbidClick: true })
    try {
      await api.task.complete(taskId, 'PUTAWAY')
      showToast('上架确认成功')
      router.back()
    } catch (err) {
      console.error('[上架] 确认失败', err)
      showToast('操作失败')
    } finally {
      closeToast()
    }
  }).catch(() => {})
}

const handleClearItems = () => {
  Dialog.confirm({
    title: '清空列表',
    message: '确定清空已扫描的商品列表？'
  }).then(() => {
    scannedItems.value = []
    void focusScanInput()
  }).catch(() => {})
}

const handleBack = () => {
  router.back()
}
</script>

<template>
  <div class="scan-page">
    <NavBar
      title="扫码上架"
      left-arrow
      @click-left="handleBack"
    />

    <div class="scan-input">
      <Field
        v-model:value="targetLocation"
        placeholder="扫描或输入目标库位"
        clearable
        label="目标库位"
        aria-label="目标库位"
      />
      <Field
        ref="scanFieldRef"
        v-model:value="productCode"
        placeholder="扫描或输入商品条码"
        clearable
        aria-label="商品条码"
        @keyup.enter="handleScanProduct"
      >
        <template #button>
          <Button
            size="small"
            type="primary"
            :loading="scanning"
            @click="handleScanProduct"
          >
            扫码
          </Button>
        </template>
      </Field>
    </div>

    <div class="scan-result">
      <div class="result-header">
        <span class="header-title">已上架商品</span>
        <span class="header-count">{{ scannedItems.length }} 件</span>
        <Button
          v-if="scannedItems.length > 0"
          size="small"
          type="default"
          @click="handleClearItems"
        >
          清空
        </Button>
      </div>

      <div v-if="scannedItems.length === 0" class="empty-result">
        请扫描商品条码进行上架
      </div>

      <Card
        v-for="(item, index) in scannedItems"
        :key="index"
        class="item-card"
      >
        <template #title>
          <div class="item-header">
            <span class="item-barcode">{{ item.productCode }}</span>
            <Tag :color="item.status === 'success' ? 'var(--success-500)' : 'var(--danger-500)'">
              {{ item.status === 'success' ? '成功' : '异常' }}
            </Tag>
          </div>
        </template>

        <template #desc>
          <div class="item-info">
            <div class="info-row">
              <span class="label">商品:</span>
              <span class="value">{{ item.productName }}</span>
            </div>
            <div class="info-row">
              <span class="label">数量:</span>
              <span class="value">{{ item.quantity }}</span>
            </div>
            <div class="info-row">
              <span class="label">目标库位:</span>
              <span class="value">{{ item.targetLocation || '-' }}</span>
            </div>
          </div>
        </template>
      </Card>
    </div>

    <div class="scan-actions">
      <Button
        block
        type="primary"
        :disabled="scannedItems.length === 0"
        @click="handleConfirmPutaway"
      >
        确认上架
      </Button>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.scan-page {
  min-height: 100vh;
  /* 100dvh 跟随真实视口，避免底部固定操作栏被地址栏顶出屏幕 */
  min-height: 100dvh;
  background: var(--surface-sunken);
}

.scan-input {
  padding: 12px;
  background: var(--surface);
}

.scan-result {
  padding: 12px;
  padding-bottom: 70px;

  .result-header {
    display: flex;
    align-items: center;
    gap: 8px;
    margin-bottom: 12px;

    .header-title {
      font-size: 14px;
      font-weight: 600;
      color: var(--text-1);
    }

    .header-count {
      font-size: 14px;
      color: var(--text-3);
    }
  }

  .empty-result {
    text-align: center;
    padding: 40px 20px;
    color: var(--text-3);
  }
}

.item-card {
  margin-bottom: 8px;

  .item-header {
    display: flex;
    align-items: center;
    gap: 8px;

    .item-barcode {
      font-size: 14px;
      font-weight: 600;
    }
  }

  .item-info {
    .info-row {
      display: flex;
      margin-top: 4px;

      .label {
        width: 70px;
        color: var(--text-3);
      }

      .value {
        color: var(--text-1);
      }
    }
  }
}

.scan-actions {
  padding: 12px;
  position: fixed;
  bottom: 0;
  left: 0;
  right: 0;
  background: var(--surface);
}
</style>
