<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import Card from '@/components/common/Card.vue'
import Button from '@/components/common/Button.vue'
import Field from '@/components/common/Field.vue'
import Select from '@/components/common/Select.vue'

const router = useRouter()

const settings = ref({
  serverUrl: '',
  defaultPrinter: '',
  autoPrint: false,
  retryCount: 3,
  retryInterval: 5,
  logLevel: 'info',
  notifyOnComplete: true,
  notifyOnFail: true,
  // 打印输出
  printOutputMode: 'pdf',
  paperSize: 'A4',
  orientation: 'portrait',
  repeatSpan: 30,
  // 本地打印服务
  localPrintEnabled: false,
  localPrintPort: 17901
})

const localStatus = ref<any>(null)

const authState = ref({
  isLoggedIn: false,
  username: '',
  tenantName: '',
  clientName: ''
})

const printers = ref<any[]>([])
const connectionStatus = ref<'connected' | 'disconnected' | 'connecting'>('disconnected')
const saving = ref(false)
const autoStartEnabled = ref(false)

onMounted(async () => {
  const savedSettings = await window.electronAPI.settings.get()
  settings.value = { ...settings.value, ...savedSettings }

  printers.value = await window.electronAPI.printers.getPrinters()

  connectionStatus.value = await window.electronAPI.connection.getStatus()

  // 加载认证状态
  const state = await window.electronAPI.auth.getAuthState()
  authState.value = {
    isLoggedIn: state.isLoggedIn,
    username: state.username || '',
    tenantName: state.tenantName || '',
    clientName: state.clientName || ''
  }

  // 加载开机自启设置
  autoStartEnabled.value = await window.electronAPI.app.getAutoStart()

  // 本地打印服务状态
  localStatus.value = await window.electronAPI.localPrint.getStatus()
})

async function refreshLocalStatus() {
  localStatus.value = await window.electronAPI.localPrint.getStatus()
}

async function handleCopyLocalToken() {
  const token = localStatus.value?.token || await window.electronAPI.localPrint.getToken()
  try {
    await navigator.clipboard.writeText(token)
    message.success('本地打印 Token 已复制')
  } catch {
    message.info(token)
  }
}

async function handleRestartLocal() {
  localStatus.value = await window.electronAPI.localPrint.restart()
  message.success(localStatus.value?.running ? '本地打印服务已启动' : '本地打印服务未启动')
}

const handleSave = async () => {
  saving.value = true
  try {
    await window.electronAPI.settings.save(settings.value)

    if (settings.value.serverUrl) {
      await window.electronAPI.connection.connect(settings.value.serverUrl)
    }
    await refreshLocalStatus()
    message.success('设置已保存')
  } finally {
    saving.value = false
  }
}

const handleToggleAutoStart = async () => {
  autoStartEnabled.value = !autoStartEnabled.value
  await window.electronAPI.app.setAutoStart(autoStartEnabled.value)
  message.success(autoStartEnabled.value ? '已开启开机自启' : '已关闭开机自启')
}

const handleLogout = async () => {
  const serverUrl = await window.electronAPI.settings.getSetting('serverUrl') as string
  await window.electronAPI.auth.logout(serverUrl || '')
  message.success('已退出登录')
  router.push('/login')
}

const handleTestConnection = async () => {
  if (!settings.value.serverUrl) {
    message.warning('请输入服务器地址')
    return
  }
  
  connectionStatus.value = 'connecting'
  
  try {
    await window.electronAPI.connection.connect(settings.value.serverUrl)
    
    const status = await window.electronAPI.connection.getStatus()
    connectionStatus.value = status
    
    if (status === 'connected') {
      message.success('连接成功')
    } else {
      message.error('连接失败')
    }
  } catch (error) {
    connectionStatus.value = 'disconnected'
    message.error('连接失败: ' + (error?.message || error))
  }
}

const handleTestPrint = async () => {
  if (!settings.value.defaultPrinter) {
    message.warning('请选择默认打印机')
    return
  }
  
  try {
    await window.electronAPI.printers.testPrint(settings.value.defaultPrinter)
    message.success('测试打印已发送')
  } catch (error) {
    message.error('测试打印失败: ' + (error?.message || error))
  }
}

const handleDisconnect = async () => {
  await window.electronAPI.connection.disconnect()
  connectionStatus.value = 'disconnected'
}
</script>

<template>
  <div class="settings-page">
    <div class="page-header">
      <h1>设置</h1>
    </div>
    
    <div class="settings-content">
      <Card title="服务器连接" class="settings-card">
        <div class="connection-status">
          <span :class="['status-badge', connectionStatus]">
            {{ connectionStatus === 'connected' ? '已连接' : 
               connectionStatus === 'connecting' ? '连接中' : '未连接' }}
          </span>
        </div>
        
        <Field
          label="服务器地址"
          :value="settings.serverUrl"
          placeholder="例如: http://192.168.1.100:8080"
          @change="(val: string) => settings.serverUrl = val"
        />
        
        <div class="button-group">
          <Button type="primary" @click="handleTestConnection">测试连接</Button>
          <Button v-if="connectionStatus === 'connected'" @click="handleDisconnect">断开连接</Button>
        </div>
      </Card>
      
      <Card title="账号信息" class="settings-card">
        <div class="account-info">
          <div class="info-row">
            <span class="label">登录账号</span>
            <span class="value">{{ authState.username || '-' }}</span>
          </div>
          <div class="info-row">
            <span class="label">所属租户</span>
            <span class="value">{{ authState.tenantName || '-' }}</span>
          </div>
          <div class="info-row">
            <span class="label">客户端名称</span>
            <span class="value">{{ authState.clientName || '未配置' }}</span>
          </div>
          <div class="button-group">
            <Button @click="handleLogout">退出登录</Button>
          </div>
        </div>
      </Card>

      <Card title="启动设置" class="settings-card">
        <div class="toggle-row">
          <span class="label">开机自动启动</span>
          <label class="toggle-switch">
            <input
              type="checkbox"
              :checked="autoStartEnabled"
              @change="handleToggleAutoStart"
            />
            <span class="toggle-slider"></span>
          </label>
        </div>
        <div class="toggle-row">
          <span class="label">自动登录</span>
          <span class="value-hint">{{ authState.isLoggedIn ? '已启用（记住密码）' : '未启用' }}</span>
        </div>
        <p class="settings-hint">开启后，电脑开机时打印客户端将自动启动并连接服务器</p>
      </Card>

      <Card title="打印机设置" class="settings-card">
        <Select
          label="默认打印机"
          :value="settings.defaultPrinter"
          :options="printers.map(p => ({ value: p.name, label: p.name }))"
          placeholder="选择默认打印机"
          @change="(val: string) => settings.defaultPrinter = val"
        />
        
        <div class="button-group">
          <Button @click="handleTestPrint">测试打印</Button>
          <Button @click="router.push('/printers')">管理打印机</Button>
        </div>
      </Card>
      
      <Card title="打印输出" class="settings-card">
        <Select
          label="输出模式"
          :value="settings.printOutputMode"
          :options="[
            { value: 'pdf', label: 'PDF（服务端定版，推荐）' },
            { value: 'html', label: 'HTML（客户端渲染）' }
          ]"
          placeholder="选择输出模式"
          @change="(val: string) => settings.printOutputMode = val"
        />
        <Select
          label="纸张"
          :value="settings.paperSize"
          :options="[
            { value: 'A4', label: 'A4' },
            { value: 'A5', label: 'A5' },
            { value: 'A3', label: 'A3' },
            { value: 'Letter', label: 'Letter' }
          ]"
          placeholder="选择纸张"
          @change="(val: string) => settings.paperSize = val"
        />
        <Select
          label="方向"
          :value="settings.orientation"
          :options="[
            { value: 'portrait', label: '纵向' },
            { value: 'landscape', label: '横向' }
          ]"
          placeholder="选择方向"
          @change="(val: string) => settings.orientation = val"
        />
        <Field
          label="防重打窗口(秒)"
          type="number"
          :value="settings.repeatSpan"
          @change="(val: number) => settings.repeatSpan = Number(val) || 0"
        />
        <p class="settings-hint">PDF 模式由服务端定版后交给打印机；HTML 模式由客户端渲染。防重打填 0 表示关闭。</p>
      </Card>

      <Card title="本地打印服务" class="settings-card">
        <div class="toggle-row">
          <span class="label">启用本地打印服务</span>
          <label class="toggle-switch">
            <input
              type="checkbox"
              :checked="settings.localPrintEnabled"
              @change="(e: any) => settings.localPrintEnabled = e.target.checked"
            />
            <span class="toggle-slider"></span>
          </label>
        </div>

        <Field
          label="监听端口"
          type="number"
          :value="settings.localPrintPort"
          @change="(val: number) => settings.localPrintPort = Number(val) || 17901"
        />

        <div class="info-row">
          <span class="label">服务状态</span>
          <span class="value">{{ localStatus?.running ? '运行中' : '未启动' }}</span>
        </div>
        <div class="info-row">
          <span class="label">HTTP 地址</span>
          <span class="value">{{ localStatus?.httpUrl || '-' }}</span>
        </div>
        <div class="info-row">
          <span class="label">WebSocket</span>
          <span class="value">{{ localStatus?.wsUrl || '-' }}</span>
        </div>
        <div class="info-row">
          <span class="label">Token</span>
          <span class="value" style="word-break: break-all">{{ localStatus?.token || '-' }}</span>
        </div>
        <div
          v-if="localStatus?.lastError"
          class="settings-hint"
          style="color: var(--danger-600)"
        >
          {{ localStatus.lastError }}
        </div>

        <div class="button-group">
          <Button @click="handleCopyLocalToken">复制 Token</Button>
          <Button @click="handleRestartLocal">重启服务</Button>
        </div>
        <p class="settings-hint">
          默认只监听 127.0.0.1；页面直连时在请求头带 X-Print-Token。浏览器是 HTTPS 时需在 config 中配置 localCertPath / localKeyPath 才能使用 wss。
        </p>
      </Card>

      <Card title="打印选项" class="settings-card">
        <div class="toggle-row">
          <span class="label">自动打印</span>
          <input 
            type="checkbox"
            :checked="settings.autoPrint"
            @change="(e: any) => settings.autoPrint = e.target.checked"
          />
        </div>
        
        <Field
          label="重试次数"
          type="number"
          :value="settings.retryCount"
          @change="(val: number) => settings.retryCount = val"
        />
        
        <Field
          label="重试间隔(秒)"
          type="number"
          :value="settings.retryInterval"
          @change="(val: number) => settings.retryInterval = val"
        />
      </Card>
      
      <Card title="通知设置" class="settings-card">
        <div class="toggle-row">
          <span class="label">打印完成通知</span>
          <input 
            type="checkbox"
            :checked="settings.notifyOnComplete"
            @change="(e: any) => settings.notifyOnComplete = e.target.checked"
          />
        </div>
        
        <div class="toggle-row">
          <span class="label">打印失败通知</span>
          <input 
            type="checkbox"
            :checked="settings.notifyOnFail"
            @change="(e: any) => settings.notifyOnFail = e.target.checked"
          />
        </div>
      </Card>
      
      <Card title="日志设置" class="settings-card">
        <Select
          label="日志级别"
          :value="settings.logLevel"
          :options="[
            { value: 'error', label: '错误' },
            { value: 'warn', label: '警告' },
            { value: 'info', label: '信息' },
            { value: 'debug', label: '调试' }
          ]"
          @change="(val: string) => settings.logLevel = val"
        />
        
        <div class="button-group">
          <Button @click="router.push('/logs')">查看日志</Button>
        </div>
      </Card>
      
      <div class="save-section">
        <Button type="primary" size="large" :loading="saving" @click="handleSave">
          保存设置
        </Button>
      </div>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.settings-page {
  .page-header {
    margin-bottom: 24px;
    
    h1 {
      font-size: 24px;
      font-weight: 600;
      color: var(--text-1);
    }
  }
}

.settings-content {
  max-width: 600px;
  
  .settings-card {
    margin-bottom: 16px;
  }
}

.connection-status {
  padding: 12px 0;
  
  .status-badge {
    display: inline-flex;
    padding: 4px 12px;
    border-radius: var(--radius-xs);
    font-size: 14px;
    
    &.connected {
      background: var(--brand-50);
      color: var(--brand-500);
    }
    
    &.connecting {
      background: var(--warning-50);
      color: var(--warning-500);
    }
    
    &.disconnected {
      background: var(--danger-50);
      color: var(--danger-500);
    }
  }
}

.button-group {
  display: flex;
  gap: 8px;
  margin-top: 16px;
}

.toggle-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 12px 0;
  
  .label {
    font-size: 14px;
    color: var(--text-1);
  }
  
  input[type="checkbox"] {
    width: 20px;
    height: 20px;
  }
}

.save-section {
  margin-top: 24px;
}

/* 账号信息 */
.account-info {
  .info-row {
    display: flex;
    justify-content: space-between;
    align-items: center;
    padding: 8px 0;

    .label {
      font-size: 14px;
      color: var(--text-3);
    }

    .value {
      font-size: 14px;
      color: var(--text-1);
      font-weight: 500;
    }
  }
}

/* 开关样式 */
.toggle-switch {
  position: relative;
  display: inline-block;
  width: 44px;
  height: 24px;

  input {
    opacity: 0;
    width: 0;
    height: 0;
  }

  .toggle-slider {
    position: absolute;
    cursor: pointer;
    top: 0;
    left: 0;
    right: 0;
    bottom: 0;
    background-color: var(--border-default);
    border-radius: 24px;
    transition: 0.3s;

    &::before {
      content: '';
      position: absolute;
      height: 18px;
      width: 18px;
      left: 3px;
      bottom: 3px;
      background-color: white;
      border-radius: 50%;
      transition: 0.3s;
    }
  }

  input:checked + .toggle-slider {
    background-color: var(--success-500);
  }

  input:checked + .toggle-slider::before {
    transform: translateX(20px);
  }
}

.value-hint {
  font-size: 13px;
  color: var(--text-3);
}

.settings-hint {
  font-size: 12px;
  color: var(--text-4);
  margin: 4px 0 0;
  line-height: 1.5;
}
</style>