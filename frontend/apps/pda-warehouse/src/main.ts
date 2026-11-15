import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import router from './router'
import { useUserStore } from '@/stores/user'
import { initErrorReporter } from '@ai-ready/utils'
import 'vant/lib/index.css'
import './styles/index.scss'

// 统一设计系统（放在 Vant 与业务样式之后，覆盖成同一套品牌 token）
import '@ai-ready/styles/tokens.css'
import '@ai-ready/styles/mobile.css'

const app = createApp(App)

const pinia = createPinia()
app.use(pinia)

// 启动即恢复登录态：此前只有「我的」页调用 init()，刷新后任务/收货等页面
// 拿不到 localStorage 里的 token，全部请求 401 并被踢回登录页。
useUserStore(pinia).init()

app.use(router)

// 全局错误捕获 + 匿名上报（不带身份、不带 Authorization）
initErrorReporter(app, {
  endpoint: '/api/error-report',
  batchSize: 5,
  flushInterval: 5000
})

app.mount('#app')