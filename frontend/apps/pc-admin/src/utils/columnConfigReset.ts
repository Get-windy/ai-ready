/**
 * 列配置一次性重置（2026-10-19）
 *
 * 背景：旧版本把「全局配置」存成了用户个人配置，且所有明细列默认全显、
 * 宽度一律 100。新版本已按 ql361 默认列与租户全局/个人覆盖重做，
 * 但旧 localStorage 里的个人配置会继续覆盖新默认值。
 *
 * 处理：每个浏览器只执行一次，清掉所有已知的列配置缓存键，
 * 让列配置回到「代码默认 → 租户全局」；用户之后的新调整仍会正常保存。
 */
const RESET_FLAG = 'atcode:column-config-reset-v2'

/** 只匹配列配置相关的 key，避免误删主题、页签、查询条件等其他本地缓存 */
function isColumnConfigKey(key: string): boolean {
  return (
    key.startsWith('table-column-config:') ||
    key.startsWith('col-config-global-') ||
    key.startsWith('product-unit-columns-config') ||
    key.startsWith('bill-detail:') ||
    /(^|[-_:])columns?([-_:]|$)/i.test(key) ||
    /-columns?(-config)?$/i.test(key)
  )
}

export function resetLegacyColumnConfigOnce(): void {
  try {
    if (localStorage.getItem(RESET_FLAG)) return

    const keys: string[] = []
    for (let i = 0; i < localStorage.length; i++) {
      const key = localStorage.key(i)
      if (key && isColumnConfigKey(key)) keys.push(key)
    }
    keys.forEach(key => localStorage.removeItem(key))
    localStorage.setItem(RESET_FLAG, new Date().toISOString())
  } catch {
    /* localStorage 不可用时忽略：列配置会回退到代码默认 */
  }
}
