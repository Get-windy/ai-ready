/**
 * 打印偏好：按「租户 + 用户 + 页面」记住上一次的打印选择。
 *
 * 对齐生产级打印弹窗的两项行为：
 * · 「始终使用选中模板，下次打印不再弹框」——记住模板后，再次点打印直接出纸；
 * · 「记住份数」——下次打开弹窗自动带出上次份数。
 *
 * 存储走 localStorage（打印机与浏览器绑定，属于「本机偏好」而不是租户配置），
 * 读写全部容错：隐私模式/配额满/脏数据一律退回默认值，绝不影响打印本身。
 */

export type PrintMode = 'local' | 'remote'

export interface PrintPreferences {
  /** 上次使用的模板 ID */
  templateId: number | null
  /** 上次使用的份数 */
  copies: number
  /** 上次使用的打印模式 */
  printMode: PrintMode
  /** 始终使用选中模板，下次打印不再弹框 */
  alwaysUseTemplate: boolean
  /** 记住份数 */
  rememberCopies: boolean
  /** 页码范围原文（空 = 全部），如 `1,3,5-12` */
  pageRange: string
}

export const DEFAULT_PRINT_PREFERENCES: PrintPreferences = {
  templateId: null,
  copies: 1,
  printMode: 'local',
  alwaysUseTemplate: false,
  rememberCopies: false,
  pageRange: '',
}

/** 偏好作用域：同一个浏览器里不同账号/租户互不串味 */
export function printPreferenceScope(tenantId: number | string | null | undefined, userId: number | string | null | undefined, pageCode: string): string {
  return `${tenantId || 1}:${userId || 0}:${pageCode}`
}

function storageKey(scope: string): string {
  return `print-pref-v2:${scope}`
}

/** 旧版本只记了模板 ID，读取时迁移一次，避免升级后用户觉得「设置丢了」 */
function readLegacyTemplateId(pageCode: string): number | null {
  try {
    const value = localStorage.getItem(`print-last-template-${pageCode}`)
    return value ? Number(value) || null : null
  } catch {
    return null
  }
}

function normalize(raw: Partial<PrintPreferences> | null): PrintPreferences {
  if (!raw || typeof raw !== 'object') return { ...DEFAULT_PRINT_PREFERENCES }
  const copies = Number(raw.copies)
  return {
    templateId: Number(raw.templateId) || null,
    copies: Number.isFinite(copies) && copies > 0 ? Math.min(Math.trunc(copies), 99) : 1,
    printMode: raw.printMode === 'remote' ? 'remote' : 'local',
    alwaysUseTemplate: raw.alwaysUseTemplate === true,
    rememberCopies: raw.rememberCopies === true,
    pageRange: typeof raw.pageRange === 'string' ? raw.pageRange : '',
  }
}

export function loadPrintPreferences(scope: string, pageCode: string): PrintPreferences {
  try {
    const text = localStorage.getItem(storageKey(scope))
    if (text) return normalize(JSON.parse(text))
  } catch {
    // 脏数据/无 localStorage：按默认值继续
  }
  return {
    ...DEFAULT_PRINT_PREFERENCES,
    templateId: readLegacyTemplateId(pageCode),
  }
}

export function savePrintPreferences(scope: string, prefs: PrintPreferences): void {
  try {
    localStorage.setItem(storageKey(scope), JSON.stringify(normalize(prefs)))
  } catch {
    // 写不进去不影响本次打印
  }
}

/** 清除当前页面偏好（打印设置页「恢复每次选择」用） */
export function clearPrintPreferences(scope: string): void {
  try {
    localStorage.removeItem(storageKey(scope))
  } catch {
    // ignore
  }
}

/** 解析页码范围：`1,3,5-12` → Set；空串返回 null（= 全部）；非法输入也返回 null（不裁剪，避免打出空白） */
export function parsePageRange(input: string): Set<number> | null {
  const text = (input || '').trim()
  if (!text) return null
  const pages = new Set<number>()
  for (const part of text.split(',')) {
    const token = part.trim()
    if (!token) continue
    const range = token.match(/^(\d+)\s*-\s*(\d+)$/)
    if (range) {
      const start = Number(range[1])
      const end = Number(range[2])
      if (start < 1 || end < start) return null
      for (let i = start; i <= Math.min(end, 999); i++) pages.add(i)
      continue
    }
    if (/^\d+$/.test(token)) {
      const page = Number(token)
      if (page < 1) return null
      pages.add(page)
      continue
    }
    return null
  }
  return pages.size ? pages : null
}
