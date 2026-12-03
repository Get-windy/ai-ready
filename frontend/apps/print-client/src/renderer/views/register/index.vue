<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import message from '@/utils/message'

const router = useRouter()

const clientName = ref('')
const loading = ref(false)
const step = ref<'info' | 'done'>('info')

onMounted(async () => {
  // 检查是否已登录
  const authState = await window.electronAPI.auth.getAuthState()
  if (!authState.isLoggedIn) {
    router.push('/login')
    return
  }
  // 如果已有客户端信息，直接跳到首页
  if (authState.clientId) {
    router.push('/dashboard')
  }
})

const handleRegister = async () => {
  if (!clientName.value.trim()) {
    message.warning('请输入打印客户端名称')
    return
  }

  loading.value = true
  try {
    const serverUrl = await window.electronAPI.settings.getSetting('serverUrl') as string
    await window.electronAPI.auth.register(serverUrl, clientName.value.trim())
    message.success('客户端注册成功！')
    step.value = 'done'
    setTimeout(() => router.push('/dashboard'), 1500)
  } catch (err: any) {
    message.error(err.message || '注册失败')
  } finally {
    loading.value = false
  }
}

const handleSkip = () => {
  router.push('/dashboard')
}
</script>

<template>
  <div class="register-page">
    <div class="register-container">
      <div class="register-header">
        <h1 class="register-title">配置打印客户端</h1>
        <p class="register-subtitle">请为这台电脑设置一个名称，方便在系统中识别</p>
      </div>

      <div class="register-body">
        <div class="info-section">
          <div class="info-icon">
            <svg width="40" height="40" viewBox="0 0 40 40" fill="none">
              <rect width="40" height="40" rx="8" style="fill: var(--brand-50)"/>
              <path d="M20 12v8m0 4v.01" style="stroke: var(--brand-500)" stroke-width="3" stroke-linecap="round"/>
            </svg>
          </div>
          <p class="info-text">
            客户端名称将显示在打印任务的目标选择中，建议使用有意义的名称（如：一楼前台、财务办公室等）
          </p>
        </div>

        <div class="form-item">
          <label class="form-label">客户端名称</label>
          <input
            v-model="clientName"
            type="text"
            class="form-input"
            placeholder="例如: 一楼前台打印机"
            maxlength="50"
            @keydown.enter="handleRegister"
          />
          <span class="form-hint">建议使用位置 + 用途命名</span>
        </div>

        <button type="button"
          class="register-button"
          :class="{ loading }"
          :disabled="loading"
          @click="handleRegister"
        >
          {{ loading ? '注册中...' : '确认注册' }}
        </button>

        <button type="button"
          class="skip-button"
          @click="handleSkip"
        >
          稍后配置
        </button>
      </div>

      <div class="register-footer">
        <span
          v-if="step === 'done'"
          class="success-tip"
          role="status"
          aria-live="polite"
        >
          注册成功，即将跳转首页...
        </span>
      </div>
    </div>
  </div>
</template>

<style scoped>
.register-page {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100vh;
  /* 100dvh 跟随窗口真实可视高度，避免 100vh 溢出 */
  height: 100dvh;
  background: var(--surface-sunken);
}

.register-container {
  width: 420px;
  padding: 40px;
  background: var(--surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-xl);
  box-shadow: var(--shadow-card);
}

.register-header {
  text-align: center;
  margin-bottom: 28px;
}

.register-title {
  font-size: 22px;
  font-weight: 600;
  color: var(--text-1);
  margin: 0 0 8px;
}

.register-subtitle {
  font-size: 14px;
  color: var(--text-3);
  margin: 0;
}

.register-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.info-section {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 16px;
  background: var(--surface-hover);
  border-radius: var(--radius-md);
}

.info-icon {
  flex-shrink: 0;
}

.info-text {
  font-size: 13px;
  color: var(--text-2);
  line-height: 1.6;
  margin: 0;
}

.form-item {
  display: flex;
  flex-direction: column;
}

.form-label {
  font-size: 13px;
  color: var(--text-2);
  margin-bottom: 6px;
  font-weight: 500;
}

.form-input {
  height: 42px;
  padding: 0 12px;
  border: 1px solid var(--border-default);
  border-radius: var(--radius-control);
  font-size: 14px;
  color: var(--text-1);
  outline: none;
  transition: border-color var(--motion-fast) var(--ease-standard),
    box-shadow var(--motion-fast) var(--ease-standard);
}

.form-input:focus {
  border-color: var(--brand-500);
  box-shadow: var(--focus-ring);
}

.form-hint {
  font-size: 12px;
  color: var(--text-4);
  margin-top: 4px;
}

.register-button {
  height: 44px;
  background: linear-gradient(135deg, var(--success-500), var(--success-600));
  color: #fff;
  border: none;
  border-radius: var(--radius-control);
  font-size: 16px;
  font-weight: 600;
  cursor: pointer;
  transition: opacity var(--motion-fast) var(--ease-standard);
}

.register-button:focus-visible,
.skip-button:focus-visible {
  outline: 2px solid var(--brand-500);
  outline-offset: 2px;
}

.register-button:hover {
  opacity: 0.9;
}

.register-button.loading {
  opacity: 0.7;
  cursor: not-allowed;
}

.register-button:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.skip-button {
  height: 36px;
  background: transparent;
  color: var(--text-3);
  border: none;
  font-size: 13px;
  cursor: pointer;
}

.skip-button:hover {
  color: var(--text-2);
}

.register-footer {
  text-align: center;
  margin-top: 16px;
}

.success-tip {
  font-size: 14px;
  color: var(--success-500);
}
</style>
