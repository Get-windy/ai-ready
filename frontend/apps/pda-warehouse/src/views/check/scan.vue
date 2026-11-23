<script setup lang="ts">
import { ref, onMounted, nextTick } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { NavBar, Field, Button, Card, Tag, Stepper, Dialog, showLoadingToast, closeToast, showToast } from 'vant'
import { api } from '@/api'
import { playScanError, playScanSuccess, primeScanFeedback } from '@/utils/scanFeedback'

const router = useRouter()
const route = useRoute()

const taskId = Number(route.query.taskId) || 0
const scanCode = ref('')
const scannedItems = ref<any[]>([])
const scanning = ref(false)
const manualQuantity = ref(1)
// 扫码输入框：扫描枪走键盘模式，必须把焦点稳定留在输入框里
const scanFieldRef = ref<any>(null)
const scanInputRef = ref<HTMLInputElement | null>(null)

/** 回焦扫码输入框（Vant Field 若无 focus 方法则落到内部 input 元素） */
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
    showToast('请从盘点任务中选择')
  }
  await focusScanInput()
})

const handleScan = async () => {
  if (!scanCode.value) {
    playScanError()
    Dialog.alert({ message: '请输入或扫描条码' })
    await focusScanInput()
    return
  }

  if (!taskId) {
    playScanError()
    Dialog.alert({ message: '请先选择盘点任务' })
    return
  }

  scanning.value = true
  showLoadingToast({ message: '验证中...', forbidClick: true })

  try {
    const res = await api.check.scanProduct(taskId, scanCode.value, manualQuantity.value)
    playScanSuccess()
    showToast('盘点成功')

    scannedItems.value.push({
      barcode: scanCode.value,
      productName: (res as any)?.productName || '未知商品',
      systemQuantity: (res as any)?.systemQuantity || 0,
      actualQuantity: manualQuantity.value,
      location: (res as any)?.location || '',
      status: 'success'
    })
  } catch {
    playScanError()
    scannedItems.value.push({
      barcode: scanCode.value,
      productName: '扫描失败',
      systemQuantity: 0,
      actualQuantity: 0,
      location: '',
      status: 'error'
    })
    showToast('盘点验证失败')
  } finally {
    scanning.value = false
    scanCode.value = ''
    manualQuantity.value = 1
    closeToast()
    await focusScanInput()
  }
}

const handleSubmit = async () => {
  if (scannedItems.value.length === 0) {
    Dialog.alert({ message: '请先扫码盘点' })
    return
  }

  Dialog.confirm({
    title: '提交盘点',
    message: `已盘点 ${scannedItems.value.length} 件商品，确认提交？`
  }).then(async () => {
    showLoadingToast({ message: '提交中...', forbidClick: true })
    try {
      await api.check.submitResult(taskId)
      showToast('盘点提交成功')
      router.back()
    } catch (err) {
      console.error('[盘点] 提交失败', err)
      showToast('提交失败')
    } finally {
      closeToast()
    }
  }).catch(() => {})
}

const handleClearItems = () => {
  Dialog.confirm({
    title: '清空列表',
    message: '确定清空已盘点的商品列表？'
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
      title="扫码盘点"
      left-arrow
      @click-left="handleBack"
    />

    <div class="scan-input">
      <div class="quantity-row">
        <span class="quantity-label">实盘数量:</span>
        <Stepper v-model="manualQuantity" :min="0" aria-label="实盘数量" />
      </div>
      <Field
        ref="scanFieldRef"
        v-model:value="scanCode"
        placeholder="请输入或扫描条码"
        clearable
        aria-label="商品条码"
        @keyup.enter="handleScan"
      >
        <template #button>
          <Button
            size="small"
            type="primary"
            :loading="scanning"
            @click="handleScan"
          >
            盘点
          </Button>
        </template>
      </Field>
    </div>

    <div class="scan-result">
      <div class="result-header">
        <span class="header-title">已盘点商品</span>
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
        请扫描商品条码进行盘点
      </div>

      <Card
        v-for="(item, index) in scannedItems"
        :key="index"
        class="item-card"
      >
        <template #title>
          <div class="item-header">
            <span class="item-barcode">{{ item.barcode }}</span>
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
              <span class="label">系统:</span>
              <span class="value">{{ item.systemQuantity }}</span>
            </div>
            <div class="info-row">
              <span class="label">实盘:</span>
              <span class="value">{{ item.actualQuantity }}</span>
            </div>
            <div class="info-row">
              <span class="label">库位:</span>
              <span class="value">{{ item.location || '-' }}</span>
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
        @click="handleSubmit"
      >
        提交盘点
      </Button>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.scan-page {
  min-height: 100vh;
  /* 100dvh 跟随真实视口，避免移动端工具栏伸缩裁掉底部操作区 */
  min-height: 100dvh;
  background: var(--surface-sunken);
}

.scan-input {
  padding: 12px;
  background: var(--surface);

  .quantity-row {
    display: flex;
    align-items: center;
    margin-bottom: 12px;

    .quantity-label {
      font-size: 14px;
      color: var(--text-1);
      margin-right: 12px;
    }
  }
}

.scan-result {
  padding: 12px;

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
        width: 50px;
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
