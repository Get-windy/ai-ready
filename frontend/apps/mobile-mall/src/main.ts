import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import router from './router'
import { initErrorReporter } from '@ai-ready/utils'
import 'vant/lib/index.css'
import './styles/index.scss'

const app = createApp(App)

app.use(createPinia())
app.use(router)

// 全局错误捕获 + 匿名上报（不带身份、不带 Authorization）
initErrorReporter(app, {
  endpoint: '/api/error-report',
  batchSize: 5,
  flushInterval: 5000
})

app.mount('#app')

// 生产环境注册 Service Worker (PWA)
import { registerSW } from './utils/registerSW'
registerSW()
