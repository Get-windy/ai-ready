import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import router from './router'
import { useUserStore } from './stores/user'
import { initErrorReporter } from '@ai-ready/utils'
import dayjs from 'dayjs'
import 'dayjs/locale/zh-cn'
import 'vant/lib/index.css'
import './styles/index.scss'

import '@ai-ready/styles/tokens.css'
import '@ai-ready/styles/mobile.css'

dayjs.locale('zh-cn')

const app = createApp(App)
const pinia = createPinia()

app.use(pinia)
app.use(router)

// 从 localStorage 恢复 token，再拉用户信息
useUserStore(pinia).init()

// 全局错误捕获 + 匿名上报（与移动管理端同一通道，后端已白名单）
initErrorReporter(app, {
  endpoint: '/api/error-report',
  batchSize: 5,
  flushInterval: 5000
})

app.mount('#app')
