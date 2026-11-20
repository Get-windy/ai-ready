import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import router from './router'
import { useUserStore } from './stores/user'
import { initErrorReporter } from '@ai-ready/utils'
import 'vant/lib/index.css'
import './styles/index.scss'

// 统一设计系统（放在 Vant 与业务样式之后，覆盖成同一套品牌 token）
import '@ai-ready/styles/tokens.css'
import '@ai-ready/styles/mobile.css'

const app = createApp(App)
const pinia = createPinia()

app.use(pinia)
app.use(router)

// 从 localStorage 恢复 token，再拉用户信息；之前从未调用，刷新后等于未登录
useUserStore(pinia).init()

// 全局错误捕获 + 匿名上报（不带身份、不带 Authorization）
initErrorReporter(app, {
  endpoint: '/api/error-report',
  batchSize: 5,
  flushInterval: 5000
})

app.mount('#app')