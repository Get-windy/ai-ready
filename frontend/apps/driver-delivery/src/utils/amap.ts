/**
 * 高德地图 JS API 加载器（司机端地图页共用）。
 *
 * 只做三件事：
 *  1. 统一读取 `VITE_AMAP_KEY` / `VITE_AMAP_SECURITY_CODE`；
 *  2. 同一会话内只注入一次脚本（模块级 Promise 缓存，失败后可重试）；
 *  3. 在加载前登记 JS API 2.0 的安全密钥（配置了才设置）。
 *
 * 说明：`views/map/navigation.vue` 的导航逻辑保持原样，暂未强制改用本文件。
 */
import AMapLoader from '@amap/amap-jsapi-loader'

const AMAP_KEY = String(import.meta.env.VITE_AMAP_KEY || '').trim()
const AMAP_SECURITY_CODE = String(import.meta.env.VITE_AMAP_SECURITY_CODE || '').trim()

let loadingPromise: Promise<any> | null = null

/** 是否配置了高德 Key；没配置时地图页直接降级为任务列表，不尝试加载脚本。 */
export function hasAMapKey(): boolean {
  return AMAP_KEY.length > 0
}

/**
 * 加载高德 JS API（2.0）并返回 AMap 命名空间。
 *
 * - 未配置 Key：直接 reject，调用方据此展示降级提示；
 * - 加载失败：清空缓存，下次进入页面可重试；
 * - 并发调用：复用同一个 Promise，避免重复注入 <script>。
 */
export function loadAMap(): Promise<any> {
  if (!AMAP_KEY) {
    return Promise.reject(new Error('未配置高德地图 Key'))
  }
  if (!loadingPromise) {
    if (AMAP_SECURITY_CODE) {
      ;(window as any)._AMapSecurityConfig = { securityJsCode: AMAP_SECURITY_CODE }
    }
    loadingPromise = AMapLoader.load({
      key: AMAP_KEY,
      version: '2.0',
    }).catch((err) => {
      loadingPromise = null
      throw err
    })
  }
  return loadingPromise
}
