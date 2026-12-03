<template>
  <ErrorBoundary
    :fallback-title="fallbackTitle"
    :fallback-subtitle="fallbackSubtitle"
    @error="handleGlobalError"
  >
    <a-config-provider
      :locale="zhCN"
      :theme="antdTheme"
    >
      <router-view />
    </a-config-provider>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, type ComponentPublicInstance } from 'vue'
import zhCN from 'ant-design-vue/es/locale/zh_CN'
import { ErrorBoundary } from '@/components/ErrorBoundary'
import { reportError } from '@ai-ready/utils'
import { message, theme as antdThemeApi } from 'ant-design-vue'

// 错误提示文本
const fallbackTitle = '全局异常'
const fallbackSubtitle = '应用遇到了未处理的异常，请尝试刷新页面'

/* ══════════════════════════════════════════════════════════════
 * 统一主题：Ant Design Vue token 与 @ai-ready/styles 保持一致。
 * 暗色跟随「个人设置里的 .dark 类」或系统偏好，切换后即时生效。
 * ══════════════════════════════════════════════════════════════ */
const isDark = ref(false)
let themeObserver: MutationObserver | null = null
let darkMedia: MediaQueryList | null = null

function syncThemeMode() {
  const root = document.documentElement
  const manualDark = root.classList.contains('dark')
  const manualLight = root.classList.contains('light')
  isDark.value = manualDark || (!manualLight && !!window.matchMedia?.('(prefers-color-scheme: dark)').matches)
}

onMounted(() => {
  syncThemeMode()
  themeObserver = new MutationObserver(syncThemeMode)
  themeObserver.observe(document.documentElement, { attributes: true, attributeFilter: ['class'] })
  darkMedia = window.matchMedia?.('(prefers-color-scheme: dark)') ?? null
  darkMedia?.addEventListener?.('change', syncThemeMode)
})

onBeforeUnmount(() => {
  themeObserver?.disconnect()
  darkMedia?.removeEventListener?.('change', syncThemeMode)
})

const antdTheme = computed(() => ({
  algorithm: isDark.value ? antdThemeApi.darkAlgorithm : antdThemeApi.defaultAlgorithm,
  token: {
    colorPrimary: '#2f6bff',
    /* 实心按钮白字：success/warning 取 600 档，danger 取对比度修正后的 500 */
    colorSuccess: '#12823c',
    colorWarning: '#b45309',
    colorError: '#d93a3f',
    colorInfo: '#64748b',
    colorLink: '#2f6bff',
    /* 与 tokens.css 的 --radius-control / --radius-md / --radius-lg 对齐 */
    borderRadius: 8,
    borderRadiusLG: 14,
    borderRadiusSM: 6,
    controlHeight: 34,
    controlHeightLG: 40,
    fontSize: 14,
    fontFamily:
      "-apple-system, BlinkMacSystemFont, 'Segoe UI', 'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei', 'Noto Sans SC', Roboto, Arial, sans-serif",
    /* 与 --surface-page 同值：AntD 页面底与自研页面底不能有两种灰 */
    colorBgLayout: isDark.value ? '#0b1220' : '#eef2f7',
    colorBgContainer: isDark.value ? '#0f172a' : '#ffffff',
    colorBgElevated: isDark.value ? '#141f36' : '#ffffff',
    colorBorder: isDark.value ? '#2a3853' : '#e2e8f0',
    colorBorderSecondary: isDark.value ? '#1e2b44' : '#eef2f7',
    colorText: isDark.value ? '#e8eefb' : '#0f172a',
    colorTextSecondary: isDark.value ? '#aab8ce' : '#475569',
    colorTextTertiary: isDark.value ? '#8595ae' : '#64748b',
    boxShadowSecondary:
      '0 12px 32px rgba(15, 23, 42, 0.12), 0 2px 8px rgba(15, 23, 42, 0.06)',
  },
  components: {
    Card: { borderRadiusLG: 14 },
    Modal: { borderRadiusLG: 18 },
    Drawer: { borderRadiusLG: 18 },
    Input: { borderRadius: 8 },
    Select: { borderRadius: 8 },
    DatePicker: { borderRadius: 8 },
    Table: {
      /* 表头与页面底同色：白色卡片/行悬浮时层次才清楚 */
      tableHeaderBg: isDark.value ? '#141f36' : '#eef2f7',
      tableHeaderTextColor: isDark.value ? '#aab8ce' : '#475569',
      tableRowHoverBg: isDark.value ? '#1a2742' : '#f4f7fd',
      tableBorderColor: isDark.value ? '#1e2b44' : '#e2e8f0',
    },
    Menu: { radiusItem: 8, itemMarginInline: 6 },
  },
}))

// 全局错误处理
const handleGlobalError = (error: Error, instance: ComponentPublicInstance, info: string) => {
  console.error('[App Global Error]', error, info)

  // 上报全局错误
  reportError({
    type: 'global',
    error,
    componentInfo: info,
    timestamp: new Date().toISOString(),
    componentInstance: instance.$options?.name || 'Unknown'
  })

  message.error('页面出现异常，已自动捕获')
}
</script>

<style>
#app {
  width: 100%;
  height: 100%;
}

/* 页面切换动画 */
.fade-slide-enter-active,
.fade-slide-leave-active {
  transition: opacity 0.3s, transform 0.3s;
}

.fade-slide-enter-from {
  opacity: 0;
  transform: translateX(-10px);
}

.fade-slide-leave-to {
  opacity: 0;
  transform: translateX(10px);
}
</style>
