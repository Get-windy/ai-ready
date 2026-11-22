<script setup lang="ts">
import { ref, onMounted, onUnmounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { NavBar, Button, Popup, Field, showToast, showLoadingToast, closeToast } from 'vant'
import { api } from '@/api'
import QrScanner from 'qr-scanner'

const router = useRouter()
const route = useRoute()

const videoRef = ref<HTMLVideoElement | null>(null)
const scanner = ref<QrScanner | null>(null)
const scannedCode = ref<string>('')
const isScanning = ref(true)
// 手动输入（原 /pick/manual 并未注册路由，改为页内弹层）
const manualShow = ref(false)
const manualCode = ref('')

const taskId = Number(route.query.taskId) || 0
const itemId = Number(route.query.itemId) || 0

onMounted(async () => {
  if (videoRef.value) {
    scanner.value = new QrScanner(
      videoRef.value,
      (result) => {
        handleScanResult(result)
      },
      {
        highlightScanRegion: true,
        highlightCodeOutline: true
      }
    )
    // 摄像头被拒绝 / 非 HTTPS / 无可用设备时 start() 会 reject；
    // 不接住就是 UnhandledPromiseRejection + 页面停在黑屏 video 上。
    try {
      await scanner.value.start()
    } catch (e) {
      console.error('[pick/scan] 摄像头启动失败', e)
      isScanning.value = false
      manualShow.value = true
      showToast('无法打开摄像头，请手动输入条码')
    }
  }
})

onUnmounted(() => {
  if (scanner.value) {
    scanner.value.stop()
    scanner.value.destroy()
  }
})

const submitCode = async (code: string) => {
  if (!taskId) {
    showToast('请从拣货详情页进入扫码')
    isScanning.value = true
    return
  }

  scannedCode.value = code
  showLoadingToast({ message: '验证中...', forbidClick: true })

  try {
    const res: any = await api.pick.verifyScan(taskId, itemId, code)

    // 后端返回 { barcode, verified, taskId }，不是 valid
    if (res?.verified) {
      showToast('扫码成功')
      router.back()
    } else {
      showToast(res?.message || '商品不匹配')
      isScanning.value = true
    }
  } catch (error: any) {
    showToast(error?.message || '验证失败')
    isScanning.value = true
  } finally {
    closeToast()
  }
}

const handleScanResult = async (result: QrScanner.ScanResult) => {
  if (!isScanning.value) return
  isScanning.value = false
  await submitCode(result.data)
}

const handleManualInput = () => {
  if (!taskId) {
    showToast('请从拣货详情页进入扫码')
    return
  }
  manualCode.value = ''
  manualShow.value = true
}

const confirmManualInput = async () => {
  const code = manualCode.value.trim()
  if (!code) {
    showToast('请输入商品条码')
    return
  }
  manualShow.value = false
  isScanning.value = false
  await submitCode(code)
}

const handleFlashToggle = () => {
  if (scanner.value) {
    scanner.value.toggleFlash()
  }
}
</script>

<template>
  <div class="scan-page">
    <NavBar
      title="扫码拣货"
      left-arrow
      @click-left="router.back()"
    />

    <div class="scanner-container">
      <video ref="videoRef" class="scanner-video"></video>

      <div class="scan-overlay">
        <div class="scan-region"></div>
        <div class="scan-tip">请扫描商品条码</div>
      </div>

      <div v-if="scannedCode" class="scanned-result">
        <div class="result-label">扫描结果:</div>
        <div class="result-code">{{ scannedCode }}</div>
      </div>
    </div>

    <div class="action-buttons">
      <Button
        type="primary"
        size="large"
        icon="flash-o"
        @click="handleFlashToggle"
      >
        切换闪光灯
      </Button>
      <Button
        type="default"
        size="large"
        icon="edit"
        @click="handleManualInput"
      >
        手动输入
      </Button>
    </div>

    <Popup v-model:show="manualShow" position="bottom" round>
      <div class="manual-panel">
        <div class="manual-title">手动输入商品条码</div>
        <Field
          v-model:value="manualCode"
          placeholder="请输入商品条码"
          clearable
          @keyup.enter="confirmManualInput"
        />
        <Button type="primary" block @click="confirmManualInput">确定</Button>
      </div>
    </Popup>
  </div>
</template>

<style lang="scss" scoped>
.scan-page {
  min-height: 100vh;
  background: #000;
}

.scanner-container {
  position: relative;
  height: 60vh;

  .scanner-video {
    width: 100%;
    height: 100%;
    object-fit: cover;
  }

  .scan-overlay {
    position: absolute;
    top: 0;
    left: 0;
    right: 0;
    bottom: 0;
    display: flex;
    justify-content: center;
    align-items: center;

    .scan-region {
      width: 250px;
      height: 250px;
      border: 2px solid var(--success-500, #16a34a);
      border-radius: 8px;
      position: relative;

      &::before,
      &::after {
        content: '';
        position: absolute;
        width: 30px;
        height: 30px;
        border: 3px solid var(--success-500, #16a34a);
      }

      &::before {
        top: -3px;
        left: -3px;
        border-right: none;
        border-bottom: none;
      }

      &::after {
        bottom: -3px;
        right: -3px;
        border-left: none;
        border-top: none;
      }
    }

    .scan-tip {
      position: absolute;
      bottom: 20px;
      color: #fff;
      font-size: 14px;
      text-align: center;
    }
  }

  .scanned-result {
    position: absolute;
    bottom: 0;
    left: 0;
    right: 0;
    padding: 16px;
    background: rgba(0, 0, 0, 0.8);
    color: #fff;

    .result-label {
      font-size: 12px;
      color: var(--text-3, #64748b);
    }

    .result-code {
      font-size: 18px;
      font-weight: 600;
      margin-top: 4px;
    }
  }
}

.action-buttons {
  padding: 16px;
  background: var(--surface, #fff);
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.manual-panel {
  padding: 16px 16px calc(16px + env(safe-area-inset-bottom, 0px));
  display: flex;
  flex-direction: column;
  gap: 12px;

  .manual-title {
    font-size: 16px;
    font-weight: 600;
    text-align: center;
  }
}
</style>
