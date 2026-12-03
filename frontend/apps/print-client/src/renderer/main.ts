import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import router from './router'
import './styles/index.scss'
// 统一设计系统：必须放在本地样式之后，这样 token 能覆盖各页面里写死的颜色
import '@ai-ready/styles/tokens.css'
import '@ai-ready/styles/pc.css'

const app = createApp(App)

app.use(createPinia())
app.use(router)

app.mount('#app')