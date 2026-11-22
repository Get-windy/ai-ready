import { createApp } from 'vue'
import { createPinia } from 'pinia'
import { Lazyload } from 'vant'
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

// 启动即恢复登录态：路由守卫读的是 localStorage，而请求拦截器读的是
// userStore.token；不在此 init()，刷新后守卫放行但请求不带 Authorization → 401。
useUserStore(pinia).init()

app.use(router)
// Vant 的 `<van-image lazy-load>` 编译成 `v-lazy` 指令，必须显式注册；
// 未注册时控制台刷 `Failed to resolve directive: lazy`，且图片不会懒加载。
app.use(Lazyload)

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
