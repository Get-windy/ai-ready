import { ref, reactive, computed, watch } from 'vue'

/**
 * useColumnConfig - 可复用的列配置管理
 *
 * 提供列可见性、宽度调整、冻结、拖拽排序功能，
 * 并持久化到 localStorage，可配合任意表格组件使用。
 *
 * 用法:
 *   const { visibleColumns, showPanel, onSettingChange, ... } = useColumnConfig(columns, 'my-table-key')
 *   在 a-table 中绑定 :columns="visibleColumns"
 */

/** 存储版本号，用于检测并清除旧版本数据 */
const STORAGE_VERSION = 2

export interface ColumnSetting {
  key: string
  title: string
  visible: boolean
  width: number
  fixed: 'left' | 'right' | ''
  /** 显示名（全局配置可修改，覆盖title） */
  displayName?: string
  /** 回车跳转（配置后按回车焦点跳到下一行同列） */
  enterJump?: boolean
  /** 公式内容（简单表达式，如 {quantity} * {unitPrice}） */
  formula?: string
}

/** 锁定列（不允许隐藏） */
const LOCKED_COLUMNS = ['rowNo', 'action']

export function isLockedColumn(key: string): boolean {
  return LOCKED_COLUMNS.includes(key)
}

export function useColumnConfig(columnDefs: any[], storageKey: string, fillMode?: boolean, globalKey?: string) {
  const showPanel = ref(false)

  /** 页面没写 width 时按类型/字段语义给默认值，不再一律 100 */
  function defaultWidth(col: any): number {
    if (Number(col.width) > 0) return Number(col.width)
    switch (col.type) {
      case 'rowNo': return 40
      case 'checkbox': return 48
      case 'action': return 70
      case 'boolean': return 70
      case 'date': return 110
      case 'number': return 110
      case 'select': return 180
      case 'slot': return 120
      default: break
    }
    const key = String(col.key || '')
    if (/name|product|partner|customer|supplier|goods/i.test(key)) return 180
    if (/remark|note|comment|memo|description/i.test(key)) return 160
    if (/code|barcode|batch|no$/i.test(key)) return 130
    if (/amount|price|money|cost|total|qty|quantity/i.test(key)) return 110
    if (/date|time/i.test(key)) return 110
    if (/status|type|unit|weight|volume/i.test(key)) return 90
    return 120
  }

  // 默认配置（保留 enterJump/formula/displayName 初始值）
  const defaultSettings = computed<ColumnSetting[]>(() =>
    columnDefs.map(col => ({
      key: col.key,
      title: col.title || '',
      visible: col.defaultHidden ? false : true,
      width: defaultWidth(col),
      fixed: col.fixed || '',
      enterJump: col.enterJump ?? false,
      formula: col.formula ?? '',
    }))
  )

  const columnSettings = reactive<ColumnSetting[]>([...defaultSettings.value])

  /** 是否存在个人配置（localStorage）；没有个人配置时租户全局配置直接生效 */
  let hasPersonal = false
  /** 租户全局配置缓存：用于「恢复默认」后重新套用 */
  let globalSettingsCache: ColumnSetting[] | null = null

  /** 把存储的列配置合并进当前状态（按 key 合并，缺失字段沿用默认） */
  function applyStoredColumns(storedCols: ColumnSetting[]) {
    const merged = defaultSettings.value.map(def => {
      const storedCol = storedCols.find((s: ColumnSetting) => s.key === def.key)
      return storedCol ? { ...def, ...storedCol } : def
    })
    merged.forEach((col, i) => {
      if (i < columnSettings.length) {
        Object.assign(columnSettings[i], col)
      } else {
        columnSettings.push(col)
      }
    })
    if (merged.length < columnSettings.length) {
      columnSettings.splice(merged.length)
    }
  }

  // 从 localStorage 加载，带版本检测
  function loadFromStorage() {
    try {
      const raw = localStorage.getItem(storageKey)
      if (!raw) return

      const parsed = JSON.parse(raw)
      // 版本不匹配或格式不对 → 跳过（下次保存时写入新版本）
      if (parsed._version !== STORAGE_VERSION || !Array.isArray(parsed.columns)) {
        localStorage.removeItem(storageKey)
        return
      }

      hasPersonal = true
      applyStoredColumns(parsed.columns as ColumnSetting[])
    } catch {
      localStorage.removeItem(storageKey)
    }
  }

  /** 套用租户全局配置（仅在无个人配置时作为默认值） */
  function applyGlobalSettings() {
    if (!globalSettingsCache || globalSettingsCache.length === 0) return
    const map = new Map(globalSettingsCache.map(s => [s.key, s]))
    columnSettings.forEach((col) => {
      const g = map.get(col.key)
      if (g) {
        Object.assign(col, {
          visible: g.visible,
          width: Number(g.width) > 0 ? Number(g.width) : col.width,
          fixed: g.fixed ?? col.fixed,
          displayName: g.displayName || col.displayName,
          enterJump: g.enterJump ?? col.enterJump,
          formula: g.formula ?? col.formula,
        })
      }
    })
  }

  /** 租户全局配置：跨浏览器/终端；无个人配置时直接生效 */
  async function loadGlobalSettings() {
    try {
      const { userPageConfigApi } = await import('@/api/erp')
      const raw = await userPageConfigApi.getGlobal('col-config', globalKey || storageKey)
      if (!raw || typeof raw !== 'string') return
      const parsed = JSON.parse(raw)
      if (!Array.isArray(parsed) || parsed.length === 0) return
      globalSettingsCache = parsed as ColumnSetting[]
      if (!hasPersonal) applyGlobalSettings()
    } catch {
      /* 全局配置不可用时保持本地/默认 */
    }
  }

  /** 个人配置：本地没有时从后端补（跨浏览器/终端）；有本地则本地优先 */
  async function loadPersonalSettings() {
    if (hasPersonal) return
    try {
      const { userPageConfigApi } = await import('@/api/erp')
      const raw = await userPageConfigApi.get('col-config', storageKey)
      if (!raw || typeof raw !== 'string') return
      const parsed = JSON.parse(raw)
      if (!Array.isArray(parsed) || parsed.length === 0) return
      applyStoredColumns(parsed as ColumnSetting[])
      hasPersonal = true
      persistSettings()
    } catch {
      /* 个人配置不可用时保持本地/默认 */
    }
  }

  loadFromStorage()
  void loadGlobalSettings().then(loadPersonalSettings)

  // 同步列定义变化
  watch(() => columnDefs, (newCols) => {
    const existingMap = new Map(columnSettings.map(s => [s.key, s]))
    const merged = newCols.map(col => {
      const existing = existingMap.get(col.key)
      return {
        key: col.key,
        title: col.title || '',
        visible: existing ? existing.visible : (col.defaultHidden ? false : true),
        width: existing ? existing.width : (col.width || 100),
        fixed: existing ? existing.fixed : (col.fixed || ''),
      }
    })
    columnSettings.splice(0, columnSettings.length, ...merged)
  }, { deep: true })

  // 持久化到 localStorage（带版本号）
  function persistSettings() {
    hasPersonal = true
    try {
      localStorage.setItem(storageKey, JSON.stringify({
        _version: STORAGE_VERSION,
        columns: columnSettings,
      }))
    } catch {
      // ignore
    }
  }

  // 可见列（按设置顺序 + 过滤隐藏 + 应用运行时宽度/冻结/显示名）
  const visibleColumns = computed<any[]>(() => {
    const cols = columnSettings
      .filter(s => s.visible)
      .map(s => {
        const def = columnDefs.find(c => c.key === s.key)
        if (!def) return null
        return {
          ...def,
          title: s.displayName || s.title || def.title,
          width: s.width,
          fixed: s.fixed || undefined,
        }
      })
      .filter(Boolean)
    // 填充模式：尾部追加空白列占满剩余宽度
    if (fillMode) {
      cols.push({ key: '__filler__', title: '', className: 'ss-filler-col' })
    }
    return cols
  })

  // 设置变更
  function onSettingChange() {
    columnSettings.splice(0, 0) // force reactivity
    persistSettings()
  }

  function resetSettings() {
    // 恢复默认 = 清除个人配置，重新跟随租户全局（不是把默认值存成个人配置）
    hasPersonal = false
    try {
      localStorage.removeItem(storageKey)
    } catch { /* ignore */ }
    columnSettings.splice(0, columnSettings.length, ...defaultSettings.value)
    applyGlobalSettings()
  }

  // 拖拽排序
  let dragIndex = -1
  function onDragStart(index: number) { dragIndex = index }
  function onDragOver(index: number) {
    if (dragIndex === -1 || dragIndex === index) return
    const item = columnSettings.splice(dragIndex, 1)[0]
    columnSettings.splice(index, 0, item)
    dragIndex = index
  }
  function onDrop() { dragIndex = -1 }

  // 统一处理拖拽结束事件
  function handleColumnDrag(from: number, to: number) {
    onDragStart(from)
    onDragOver(to)
    onDrop()
  }

  // 设置面板渲染用的列（排除虚拟列如 __filler__）
  const settingsColumns = computed(() => {
    return columnSettings.filter(s => s.key && !s.key.startsWith('__'))
  })

  return {
    showPanel,
    columnSettings,
    defaultSettings,
    visibleColumns,
    settingsColumns,
    isLockedColumn,
    onSettingChange,
    resetSettings,
    onDragStart,
    onDragOver,
    onDrop,
    handleColumnDrag,
    persistSettings,
    STORAGE_VERSION,
  }
}
