import { createApp } from 'vue'
import { createPinia } from 'pinia'
import piniaPluginPersistedstate from 'pinia-plugin-persistedstate'
import App from './App.vue'
import router from './router'
import { setupI18n } from './locales'
import { initErrorReporter } from '@ai-ready/utils'
import { permission, role } from './directives/permission'
import { initSentry, setSentryUser, clearSentryUser, captureException } from '@/utils/sentry'
import { trackPageLoad, setupRouteTracking } from '@/utils/performanceMonitor'
import { useUserStore } from '@/stores/user'
import { resetLegacyColumnConfigOnce } from '@/utils/columnConfigReset'
import '@/utils/antdDefaults'
import dayjs from 'dayjs'
import 'dayjs/locale/zh-cn'

// vxe-table
import VXETable from 'vxe-table'
import 'vxe-table/lib/style.css'
import zhCNVXETable from 'vxe-table/lib/locale/lang/zh-CN'

// vxe-pc-ui — 注册 vxe-loading、vxe-tooltip 等依赖组件到 VxeUI 全局注册表
import VxeUI from 'vxe-pc-ui'
import 'vxe-pc-ui/lib/style.css'

// Ant Design Vue (保留部分组件如 Form, Modal, Button 等)
import 'ant-design-vue/dist/reset.css'
import './styles/variables.css'
import './styles/components.css'
import './styles/index.css'
import './styles/accessibility.css'
import './styles/table-grid-overrides.css'

// 统一设计系统（放在业务样式之后：新 token 覆盖旧变量值，完成整体换肤）
import '@ai-ready/styles/tokens.css'
import '@ai-ready/styles/pc.css'

dayjs.locale('zh-cn')

// ── 部署更新后的旧标签页自愈 ──
// 每次发版都会重新生成带 hash 的 chunk；停留在旧标签页里的入口 JS 仍会去 import
// 已被删除的旧 chunk，表现为 “Failed to fetch dynamically imported module” + 一堆 404。
// Vite 对动态 import 加载失败会派发 vite:preloadError，这里刷新一次拿新的 index.html。
// 用 sessionStorage 做 30 秒节流，避免服务端真故障时无限刷新。
window.addEventListener('vite:preloadError', (event) => {
  event.preventDefault()
  const KEY = 'app:chunk-reload-at'
  const last = Number(sessionStorage.getItem(KEY) || 0)
  if (Date.now() - last > 30_000) {
    sessionStorage.setItem(KEY, String(Date.now()))
    window.location.reload()
  }
})

// 一次性清掉旧版列配置缓存（旧全局配置被误存成个人配置、默认列全显）
resetLegacyColumnConfigOnce()

// 创建 Pinia 实例
const pinia = createPinia()
pinia.use(piniaPluginPersistedstate)

// 创建 Vue 应用
const app = createApp(App)

// 使用 Pinia
app.use(pinia)

// 注册指令
app.directive('permission', permission)
app.directive('role', role)

// 初始化错误上报器（匿名上报：不带 token / Authorization / 身份字段）
initErrorReporter(app, {
  enabled: true,
  endpoint: '/api/error-report',
  batchSize: 5,
  flushInterval: 3000,
  // 保留 pc-admin 既有 Sentry 双通道；DSN 未配置时 captureException 静默降级
  onCapture: (report) => {
    captureException(report.error, {
      type: report.type,
      componentInfo: report.componentInfo,
      componentInstance: report.componentInstance,
      url: report.url
    })
  }
})

// 异步初始化 i18n 并启动应用
async function bootstrap() {
  // 初始化 i18n
  const i18n = await setupI18n()
  app.use(i18n)

  // 使用 Router
  app.use(router)

  // 安装 vxe-pc-ui（为 VxeTable 提供复选框、加载提示、工具提示等组件）
  app.use(VxeUI)

  // 安装 vxe-table（表格组件）
  VXETable.setup({
    i18n: (key: string, args: any) => {
      // 使用 vxe-table 自带的中文语言包
      return zhCNVXETable.vxe[key] || key
    }
  })
  app.use(VXETable)

  // Sentry RUM 错误监控 & 性能追踪（异步加载，不阻塞启动）
  initSentry(app, router).catch(() => {
    // Sentry 初始化失败不影响应用运行
  })

  // 安装路由切换性能追踪
  setupRouteTracking(router)

  // 注意：Ant Design Vue 已改为按需引入，不需要 app.use(Antd)

  app.mount('#app')

  // 启动 Web Vitals 性能监控
  trackPageLoad()

  // ── Sentry 用户上下文同步 ──
  // 监听 userStore 变化，自动同步 Sentry 用户上下文
  const userStore = useUserStore()

  // 应用启动时检查是否有已登录用户（页面刷新场景）
  if (userStore.isLoggedIn && userStore.userId) {
    setSentryUser({
      id: userStore.userId,
      username: userStore.username,
      tenantId: userStore.tenantId,
    })
  }

  // 订阅 store 变化，在登录/退出时同步 Sentry
  userStore.$subscribe((_mutation, state) => {
    if (state.userId && state.token) {
      setSentryUser({
        id: state.userId,
        username: state.userInfo?.username || '',
        tenantId: state.tenantId,
      })
    } else if (!state.token) {
      clearSentryUser()
    }
  })
}

// 启动应用
bootstrap().catch((error) => {
  console.error('Application bootstrap failed:', error)
})