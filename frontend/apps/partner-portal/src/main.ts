import { createApp } from 'vue'
import { createPinia } from 'pinia'
import 'ant-design-vue/dist/reset.css'
import dayjs from 'dayjs'
import 'dayjs/locale/zh-cn'
import App from './App.vue'
import router from './router'
import './styles/index.css'
// 统一设计系统：放在本地样式之后，token 覆盖伙伴门户早期的紫色品牌与灰阶
import '@ai-ready/styles/tokens.css'
import '@ai-ready/styles/pc.css'

dayjs.locale('zh-cn')

const app = createApp(App)
app.use(createPinia())
app.use(router)
app.mount('#app')
