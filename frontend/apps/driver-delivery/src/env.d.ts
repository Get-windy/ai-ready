/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** 高德地图 Web 端 JS API Key；未配置时地图页降级为任务列表 */
  readonly VITE_AMAP_KEY?: string
  /** 高德 JS API 2.0 安全密钥（启用安全密钥后必填） */
  readonly VITE_AMAP_SECURITY_CODE?: string
}

declare module '*.vue' {
  import type { DefineComponent } from 'vue'
  const component: DefineComponent<Record<string, unknown>, Record<string, unknown>, unknown>
  export default component
}
