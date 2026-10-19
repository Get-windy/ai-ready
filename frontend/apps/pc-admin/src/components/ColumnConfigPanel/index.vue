<template>
  <a-modal
    v-model:open="localShowPanel"
    title="数据表列配置"
    :footer="null"
    :mask-closable="true"
    :closable="true"
    width="750px"
    centered
  >
    <a-tabs v-model:active-key="activeTab" class="col-config-tabs">
      <!-- ═══ 个人配置 Tab ═══ -->
      <a-tab-pane key="personal" tab="个人配置">
        <div class="tab-tip">只对当前操作员有效，在全局配置内配置字段显示、排序</div>
        <table class="col-config-table">
          <thead>
            <tr>
              <th style="width: 40px;">序号</th>
              <th style="width: 40px;">上级</th>
              <th>列名</th>
              <th style="width: 120px;">显示名</th>
              <th style="width: 90px;">宽度</th>
              <th style="width: 50px;">显示</th>
              <th style="width: 80px;">回车跳转</th>
              <th style="width: 100px;">公式内容</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="(setting, si) in personalSettings"
              :key="setting.key"
              :class="{ 'row-ghost': !setting.visible }"
            >
              <td class="cell-center">{{ si + 1 }}</td>
              <td class="cell-center">
                <span class="drag-handle" draggable="true" @dragstart="onDragStart('personal', si)" @dragover.prevent="onDragOver('personal', si)" @drop="onDrop('personal')">⠿</span>
              </td>
              <td>{{ setting.title || setting.key }}</td>
              <td>
                <span class="display-name-readonly">{{ setting.displayName || setting.title || setting.key }}</span>
              </td>
              <td>
                <a-input-number
                  v-model:value="setting.width"
                  :min="40"
                  :max="500"
                  size="small"
                  style="width: 100%"
                  @change="emit('change')"
                />
              </td>
              <td class="cell-center">
                <a-checkbox
                  v-model:checked="setting.visible"
                  :disabled="isLockedColumn(setting.key)"
                  @change="emit('change')"
                />
              </td>
              <td class="cell-center">
                <a-checkbox v-model:checked="setting.enterJump" @change="emit('change')" />
              </td>
              <td>
                <span class="formula-readonly">{{ setting.formula || '' }}</span>
              </td>
            </tr>
          </tbody>
        </table>
        <div class="col-panel-footer">
          <a-button size="middle" @click="handleReset">恢复默认</a-button>
        </div>
      </a-tab-pane>

      <!-- ═══ 全局配置 Tab ═══ -->
      <a-tab-pane key="global" tab="全局配置">
        <div class="tab-tip">
          {{ canEditGlobal
            ? '租户级默认配置：保存后本租户所有用户默认使用（个人配置优先于全局）。'
            : '租户级默认配置：仅租户管理员可修改，当前为只读。' }}
        </div>
        <table class="col-config-table">
          <thead>
            <tr>
              <th style="width: 40px;">序号</th>
              <th style="width: 40px;">上级</th>
              <th>列名</th>
              <th style="width: 120px;">显示名</th>
              <th style="width: 90px;">宽度</th>
              <th style="width: 50px;">显示</th>
              <th style="width: 80px;">回车跳转</th>
              <th style="width: 100px;">公式内容</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="(setting, si) in globalSettings"
              :key="setting.key"
              :class="{ 'row-ghost': !setting.visible }"
            >
              <td class="cell-center">{{ si + 1 }}</td>
              <td class="cell-center">
                <span class="drag-handle" draggable="true" @dragstart="onDragStart('global', si)" @dragover.prevent="onDragOver('global', si)" @drop="onDrop('global')">⠿</span>
              </td>
              <td>{{ setting.title || setting.key }}</td>
              <td>
                <a-input
                  v-model:value="setting.displayName"
                  size="small"
                  style="width: 100%"
                  :disabled="!canEditGlobal"
                />
              </td>
              <td>
                <a-input-number
                  v-model:value="setting.width"
                  :min="40"
                  :max="500"
                  size="small"
                  style="width: 100%"
                  :disabled="!canEditGlobal"
                />
              </td>
              <td class="cell-center">
                <a-checkbox
                  v-model:checked="setting.visible"
                  :disabled="isLockedColumn(setting.key) || !canEditGlobal"
                />
              </td>
              <td class="cell-center">
                <a-checkbox v-model:checked="setting.enterJump" :disabled="!canEditGlobal" />
              </td>
              <td>
                <a-input
                  v-model:value="setting.formula"
                  size="small"
                  placeholder="公式"
                  style="width: 100%"
                  :disabled="!canEditGlobal"
                />
              </td>
            </tr>
          </tbody>
        </table>
        <div class="col-panel-footer">
          <a-button size="middle" :disabled="!canEditGlobal" @click="handleReset">恢复默认</a-button>
        </div>
      </a-tab-pane>
    </a-tabs>
  </a-modal>
</template>


<script setup lang="ts">
import { computed, ref, watch, nextTick } from 'vue'
import { useUserStore } from '@/stores/user'
import type { ColumnSetting } from '@/composables/useColumnConfig'

defineOptions({ name: 'ColumnConfigPanel' })

// 扩展的列配置类型
export interface ExtendedColumnSetting extends ColumnSetting {
  displayName?: string
  enterJump?: boolean
  formula?: string
}

const props = defineProps<{
  open: boolean
  settingsColumns: ColumnSetting[]
  isLockedColumn: (key: string) => boolean
  /** 全局配置持久化键名（传入后全局配置将保存到后端 API） */
  globalConfigKey?: string
  /** 个人配置持久化键名；不传时复用 globalConfigKey（后端按用户维度存，不会和全局串） */
  personalConfigKey?: string
}>()

const emit = defineEmits<{
  (e: 'update:open', v: boolean): void
  (e: 'change'): void
  (e: 'reset'): void
  (e: 'dragEnd', from: number, to: number): void
  /** 全局配置变更时触发（用于后端持久化） */
  (e: 'globalConfigChange', settings: ExtendedColumnSetting[]): void
}>()

const activeTab = ref('personal')

const userStore = useUserStore()
/** 只有租户管理员/平台超管能改「全局配置」 */
const canEditGlobal = computed(() => userStore.hasRole('TENANT_ADMIN') || userStore.hasRole('SUPER_ADMIN'))

// 个人配置和全局配置的本地副本（带扩展字段）
const personalSettings = ref<ExtendedColumnSetting[]>([])
const globalSettings = ref<ExtendedColumnSetting[]>([])
/** 加载全局配置时抑制回写，避免"读出来又原样存回去" */
let suppressGlobalPersist = false
let globalSaveTimer: ReturnType<typeof setTimeout> | undefined
/** 个人配置持久化（后端按用户维度存，跨浏览器/终端） */
const PERSONAL_KEY = computed(() => props.personalConfigKey || props.globalConfigKey || '')
let suppressPersonalPersist = false
let personalSaveTimer: ReturnType<typeof setTimeout> | undefined
let personalLoadedKey = ''

// 同步外部 settingsColumns 到内部副本
watch(() => props.settingsColumns, (cols) => {
  const toExtended = (c: ColumnSetting): ExtendedColumnSetting => ({
    ...c,
    displayName: (c as any).displayName || c.title || c.key,
    enterJump: (c as any).enterJump || false,
    formula: (c as any).formula || '',
  })
  // 外部列定义同步进来的值不是"用户修改"，不能立刻回写成个人配置
  // （否则用户只是打开页面就生成一份个人覆盖，之后租户全局调整对他永远不生效）
  suppressPersonalPersist = true
  personalSettings.value = cols.map(toExtended)
  void nextTick(() => { suppressPersonalPersist = false })
  // 个人配置：每个 key 只从后端加载一次（避免每次 props 变化都打接口）
  if (PERSONAL_KEY.value && personalLoadedKey !== PERSONAL_KEY.value) {
    personalLoadedKey = PERSONAL_KEY.value
    import('@/api/erp').then(({ userPageConfigApi }) => {
      userPageConfigApi.get('col-config', PERSONAL_KEY.value).then((raw: any) => {
        if (!raw || typeof raw !== 'string') return
        try {
          const parsed = JSON.parse(raw)
          if (!Array.isArray(parsed) || parsed.length === 0) return
          const storedMap = new Map(parsed.map((s: any) => [s.key, s]))
          suppressPersonalPersist = true
          personalSettings.value = cols.map(col => {
            const stored: any = storedMap.get(col.key)
            const base = toExtended(col)
            return stored
              ? { ...base, visible: stored.visible ?? base.visible, width: Number(stored.width) > 0 ? Number(stored.width) : base.width, displayName: stored.displayName || base.displayName, enterJump: stored.enterJump ?? base.enterJump, formula: stored.formula ?? base.formula }
              : base
          })
          void nextTick(() => { suppressPersonalPersist = false })
        } catch { /* ignore */ }
      }).catch(() => { /* 降级 localStorage */ })
    }).catch(() => { /* ignore */ })
  }
  // 全局配置：先尝试从后端加载，降级到 localStorage
  const loadGlobal = (savedData?: ExtendedColumnSetting[]) => {
    suppressGlobalPersist = true
    if (savedData && savedData.length > 0) {
      globalSettings.value = savedData
    } else {
      const savedGlobal = localStorage.getItem('col-config-global-' + (props.globalConfigKey || (cols[0]?.key || '')))
      if (savedGlobal) {
        try {
          globalSettings.value = JSON.parse(savedGlobal)
        } catch {
          globalSettings.value = cols.map(toExtended)
        }
      } else {
        globalSettings.value = cols.map(toExtended)
      }
    }
    void nextTick(() => { suppressGlobalPersist = false })
  }
  if (props.globalConfigKey) {
    // 尝试从后端加载租户级全局配置（不是用户级）
    import('@/api/erp').then(({ userPageConfigApi }) => {
      userPageConfigApi.getGlobal('col-config', props.globalConfigKey!).then((raw: any) => {
        if (raw && typeof raw === 'string') {
          try {
            const parsed = JSON.parse(raw)
            if (Array.isArray(parsed) && parsed.length > 0) {
              loadGlobal(parsed)
              return
            }
          } catch { /* ignore */ }
        }
        loadGlobal()
      }).catch(() => loadGlobal())
    }).catch(() => loadGlobal())
  } else {
    loadGlobal()
  }
}, { immediate: true, deep: true })

// 个人配置变更时同步到外部
watch(personalSettings, (val) => {
  // 将扩展字段回写到原始 settingsColumns
  val.forEach((s) => {
    const original = props.settingsColumns.find(c => c.key === s.key)
    if (original) {
      original.visible = s.visible
      ;(original as any).displayName = s.displayName
      ;(original as any).enterJump = s.enterJump
      ;(original as any).formula = s.formula
      ;(original as any).width = s.width
    }
  })
  emit('change')
  // 个人配置落后端（防抖），跨浏览器/终端生效
  if (!suppressPersonalPersist && PERSONAL_KEY.value && val.length > 0) {
    if (personalSaveTimer) clearTimeout(personalSaveTimer)
    personalSaveTimer = setTimeout(() => {
      import('@/api/erp')
        .then(({ userPageConfigApi }) =>
          userPageConfigApi.save('col-config', PERSONAL_KEY.value, JSON.stringify([...val])))
        .catch(e => console.warn('个人列配置保存失败:', e))
    }, 300)
  }
}, { deep: true })

// 全局配置变更时持久化并同步到外部（显示名、回车跳转、公式等）
watch(globalSettings, (val) => {
  if (suppressGlobalPersist) return
  const key = 'col-config-global-' + (props.globalConfigKey || (val[0]?.key || ''))
  localStorage.setItem(key, JSON.stringify(val))
  // 租户级全局配置：仅管理员可写，防抖保存
  if (props.globalConfigKey && val.length > 0) {
    emit('globalConfigChange', [...val])
    if (canEditGlobal.value) {
      if (globalSaveTimer) clearTimeout(globalSaveTimer)
      globalSaveTimer = setTimeout(() => {
        import('@/api/erp')
          .then(({ userPageConfigApi }) =>
            userPageConfigApi.saveGlobal('col-config', props.globalConfigKey!, JSON.stringify([...val])))
          .catch(e => console.warn('全局列配置保存失败:', e))
      }, 300)
    }
  }
  // ⚠️ 全局配置不写回 settingsColumns（那是"个人配置"）：
  //    否则管理员一改全局，就把全局值存成了自己的个人配置。
  //    其他用户由 useColumnConfig 在"无个人配置"时自动套用租户全局。
}, { deep: true })

// 拖拽排序
let dragIndex = -1
let dragSource: 'personal' | 'global' = 'personal'
function onDragStart(source: 'personal' | 'global', index: number) {
  if (source === 'global' && !canEditGlobal.value) return
  dragIndex = index
  dragSource = source
}
function onDragOver(source: 'personal' | 'global', index: number) {
  if (source === 'global' && !canEditGlobal.value) return
  if (dragIndex === -1 || dragIndex === index || source !== dragSource) return
  const list = source === 'personal' ? personalSettings.value : globalSettings.value
  const from = dragIndex
  const to = index
  const item = list.splice(from, 1)[0]
  list.splice(to, 0, item)
  dragIndex = to
}
function onDrop(source: 'personal' | 'global') {
  dragIndex = -1
  // 全局拖拽只改全局配置；由 globalSettings 的 watcher 负责持久化，不能触发页面的个人配置保存
  if (source === 'personal') emit('change')
}

/** 恢复默认：个人 Tab 清个人覆盖；全局 Tab 复位全局配置 */
function handleReset() {
  if (activeTab.value === 'personal') {
    if (PERSONAL_KEY.value) {
      suppressPersonalPersist = true
      import('@/api/erp')
        .then(({ userPageConfigApi }) => userPageConfigApi.save('col-config', PERSONAL_KEY.value, ''))
        .catch(e => console.warn('个人列配置清除失败:', e))
        .finally(() => { suppressPersonalPersist = false })
    }
    emit('reset')
    return
  }
  if (!canEditGlobal.value) return
  // 面板没有独立的"代码默认"快照；以当前传入的列设置作为复位基线
  globalSettings.value = props.settingsColumns.map(c => ({
    ...c,
    displayName: (c as any).displayName || c.title || c.key,
    enterJump: (c as any).enterJump || false,
    formula: (c as any).formula || '',
  }))
}

const localShowPanel = computed({
  get: () => props.open,
  set: (v) => emit('update:open', v),
})
</script>

<style scoped>
.col-config-tabs :deep(.ant-tabs-content) {
  max-height: 480px;
  overflow-y: auto;
}
.tab-tip {
  padding: 8px 12px;
  background: var(--surface-sunken, #f5f7fb);
  border: 1px solid var(--border-subtle, #eef2f7);
  border-radius: 4px;
  margin-bottom: 12px;
  font-size: 12px;
  color: #888;
}
.col-config-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}
.col-config-table thead th {
  background: var(--surface-sunken, #f5f7fb);
  padding: 8px 6px;
  border-bottom: 1px solid var(--border-subtle, #eef2f7);
  text-align: left;
  font-weight: 500;
  font-size: 12px;
  color: var(--text-2, #475569);
}
.col-config-table tbody td {
  padding: 6px;
  border-bottom: 1px solid #f5f5f5;
  vertical-align: middle;
}
.col-config-table tbody tr:hover {
  background: var(--surface-sunken, #f5f7fb);
}
.row-ghost {
  opacity: 0.4;
}
.cell-center {
  text-align: center;
}
.drag-handle {
  color: var(--text-4, #94a3b8);
  font-size: 14px;
  letter-spacing: 2px;
  cursor: grab;
  user-select: none;
}
.display-name-readonly {
  display: block;
  padding: 2px 4px;
  background: var(--surface-sunken, #f5f7fb);
  border-radius: 2px;
  font-size: 12px;
  color: var(--text-2, #475569);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.formula-readonly {
  display: block;
  font-size: 11px;
  color: var(--text-3, #64748b);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 90px;
}
.col-panel-footer {
  padding: 12px 4px 0;
  text-align: right;
  border-top: 1px solid var(--border-subtle, #eef2f7);
  margin-top: 8px;
}
</style>
