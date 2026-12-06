<template>
  <div
    class="category-list-layout"
    @table-expand-change="onTableExpandChange"
  >
    <!-- Tab 标签页：浅色胶囊，与顶部 TabsView 同一视觉 -->
    <div
      v-if="tabs.length > 0"
      class="tab-bar"
      role="tablist"
      aria-label="分类分组"
    >
      <div class="tab-items">
        <div
          v-for="tab in tabs"
          :key="tab.key"
          :class="['tab-item', { active: activeTab === tab.key }]"
          role="tab"
          :aria-selected="activeTab === tab.key"
          :tabindex="activeTab === tab.key ? 0 : -1"
          @click="$emit('tab-change', tab.key)"
          @keydown.enter.prevent="$emit('tab-change', tab.key)"
          @keydown.space.prevent="$emit('tab-change', tab.key)"
        >
          {{ tab.label }}
        </div>
      </div>
    </div>

    <!-- 工具栏 -->
    <div class="toolbar-section">
      <div class="toolbar-left">
        <slot name="toolbar-left" />
      </div>
      <div class="toolbar-right">
        <slot name="toolbar-right" />
      </div>
    </div>

    <!-- 搜索栏 -->
    <div class="search-section">
      <slot name="search-fields">
        <div class="search-row">
          <div
            v-for="field in searchFields"
            :key="field.name"
            class="search-item"
          >
            <span class="search-label">{{ field.label }}</span>
            <component
              :is="getSearchComponent(field)"
              v-bind="getSearchProps(field)"
            />
          </div>
          <a-button
            type="primary"
            size="small"
            class="btn-search"
            @click="$emit('search')"
          >
            查询
          </a-button>
        </div>
        <div
          v-if="showHierarchyToggle"
          class="search-row second-row"
        >
          <a-checkbox
            :checked="showHierarchy"
            @change="(e: any) => $emit('hierarchy-change', e.target.checked)"
          >
            显示层次结构
          </a-checkbox>
        </div>
      </slot>
    </div>

    <!-- 内容行：左侧分类树 + 右侧表格 -->
    <div class="content-row">
      <!-- 左侧分类面板（直通页面底部） -->
      <div
        v-if="!categoryCollapsed && showCategoryPanel"
        class="category-panel"
      >
        <div class="category-header">
          <!-- 第一行：标题（超长省略，悬停看全名） + 收起面板 -->
          <div class="category-header-top">
            <span
              class="category-title"
              :title="categoryTitle"
            >{{ categoryTitle }}</span>
          </div>
          <!-- 第二行：逐级展开/折叠 + 页面操作区（避免 220px 内挤成一团） -->
          <div class="category-header-actions">
            <a-tooltip title="展开下一级">
              <a-button aria-label="展开" type="link" size="small" @click="expandOneLevel">
                <ExpandAltOutlined />
              </a-button>
            </a-tooltip>
            <a-tooltip title="折叠一级">
              <a-button aria-label="收起" type="link" size="small" @click="collapseOneLevel">
                <ShrinkOutlined />
              </a-button>
            </a-tooltip>
            <!-- 页面自定义操作（对标：标题栏「修改 / 删除」按钮，作用于当前选中节点） -->
            <slot name="category-header-actions" />
            <!-- 拖拽编辑开关：默认关闭，避免浏览时误拖；开启后可拖动改变层级/排序 -->
            <a-tooltip
              v-if="categoryDraggable"
              :title="dragMode ? '退出拖拽编辑' : '开启拖拽：拖动分类可改变层级与排序'"
            >
              <a-button aria-label="拖动"
                type="link"
                size="small"
                :style="dragMode ? 'color: var(--brand-500)' : ''"
                @click="dragMode = !dragMode"
              >
                <DragOutlined />
              </a-button>
            </a-tooltip>
            <a-button aria-label="新增"
              v-if="categoryEditable"
              type="link"
              size="small"
              title="新增分类"
              @click="$emit('category-add')"
            >
              <PlusOutlined />
            </a-button>
            <a-button aria-label="收起菜单"
              class="header-collapse-btn"
              type="link"
              size="small"
              title="收起分类树"
              @click="toggleCollapse"
            >
              <MenuFoldOutlined />
            </a-button>
          </div>
        </div>
        <div class="category-tree-container">
          <!-- 拖拽放置提示：明确当前是「同级排序」还是「放入下一级」 -->
          <div
            v-if="dropHint"
            class="drag-mode-hint"
          >
            {{ dropHint.mode === 'inside' ? '放入下一级' : (dropHint.mode === 'before' ? '同级 · 放到前面' : '同级 · 放到后面') }}
          </div>
          <a-spin :spinning="categoryLoading">
            <template v-if="categoryError">
              <div class="category-error">
                <a-result
                  status="warning"
                  title="加载失败"
                  sub-title="点击重试"
                >
                  <template #extra>
                    <a-button
                      size="small"
                      @click="$emit('category-retry')"
                    >
                      <ReloadOutlined /> 重试
                    </a-button>
                  </template>
                </a-result>
              </div>
            </template>
            <template v-else-if="!categoryLoading && categoryTreeData.length === 0">
              <div class="category-empty">
                <InboxOutlined class="category-empty-icon" />
                <p class="category-empty-text">
                  暂无分类
                </p>
              </div>
            </template>
            <a-tree
              v-else-if="!categoryLoading"
              :tree-data="treeWithLevel"
              :field-names="{ key: 'id', title: 'categoryName', children: 'children' }"
              :selected-keys="[selectedCategoryId]"
              :expanded-keys="effectiveExpandedKeys"
              :draggable="dragMode"
              show-icon
              block-node
              @select="(keys: any[]) => $emit('category-select', keys)"
              @expand="handleExpand"
              @dragover="onTreeDragOver"
              @dragleave="onTreeDragLeave"
              @dragend="clearDropHint"
              @drop="handleDrop"
            >
              <template #title="node">
                <!-- 默认标题；分类可维护的页面（如资料模块）可覆盖 #tree-title 追加行内操作 -->
                <slot
                  name="tree-title"
                  v-bind="node"
                >
                  <span
                    :class="['tree-node-name', `tree-node-lv${node.__level ?? 0}`]"
                    :title="node.categoryName"
                  >{{ node.categoryName }}</span>
                  <span
                    v-if="node.productCount !== undefined"
                    class="cat-count"
                  >({{ node.productCount }})</span>
                </slot>
              </template>
              <template #icon="{ expanded }">
                <FolderOpenOutlined
                  v-if="expanded"
                  style="color: var(--warning-600)"
                />
                <FolderOutlined
                  v-else
                  style="color: var(--warning-600)"
                />
              </template>
            </a-tree>
          </a-spin>
        </div>
        <!-- 底部路径 -->
        <div class="category-breadcrumb">
          <span class="breadcrumb-text">当前路径：</span>
          <span class="breadcrumb-path">{{ currentPath }}</span>
        </div>
      </div>

      <!-- 折叠状态：显示展开拉手 -->
      <div
        v-else-if="categoryCollapsed && showCategoryPanel"
        class="category-collapse-bar"
      >
        <a-button aria-label="展开菜单"
          type="text"
          class="collapse-toggle-btn"
          title="展开分类树"
          @click="toggleCollapse"
        >
          <MenuUnfoldOutlined />
        </a-button>
      </div>

      <!-- 右侧表格区域（直通页面底部） -->
      <div class="table-panel">
        <div class="table-section">
          <slot name="table" />
        </div>
        <!-- 表格底部插槽（放分页器等）；表格展开显示时自动让位，表格才能长到页面底部 -->
        <div
          v-if="showTableFooter && !tableExpanded && $slots['table-footer']"
          class="table-footer-section"
        >
          <slot name="table-footer" />
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed } from 'vue'
import {
  PlusOutlined,
  ReloadOutlined,
  FolderOutlined,
  FolderOpenOutlined,
  InboxOutlined,
  MenuFoldOutlined,
  MenuUnfoldOutlined,
  DragOutlined,
  ExpandAltOutlined,
  ShrinkOutlined,
} from '@ant-design/icons-vue'
import { Input, Select, DatePicker, Checkbox } from 'ant-design-vue'

// ─ Types ──
export interface TabItem {
  key: string
  label: string
}

export interface SearchField {
  name: string
  label: string
  type: 'input' | 'select' | 'date' | 'checkbox'
  width?: number
  placeholder?: string
  options?: Array<{ label: string; value: any }>
  value?: any
}

// ── Props ──
const props = withDefaults(defineProps<{
  // 分类面板
  showCategoryPanel?: boolean
  categoryTitle?: string
  categoryEditable?: boolean
  categoryTreeData?: any[]
  categoryLoading?: boolean
  categoryError?: boolean
  selectedCategoryId?: string | number
  categoryExpandedKeys?: (string | number)[]
  /** 是否允许拖拽调整层级/排序（开启后面板出现拖拽开关，默认关闭防误拖） */
  categoryDraggable?: boolean

  // Tab
  tabs?: TabItem[]
  activeTab?: string

  // 搜索
  searchFields?: SearchField[]
  showHierarchyToggle?: boolean
  showHierarchy?: boolean

  // 路径
  currentPath?: string

  // 表格底部插槽显示控制
  showTableFooter?: boolean
}>(), {
  showCategoryPanel: true,
  categoryTitle: '分类',
  categoryEditable: true,
  categoryTreeData: () => [],
  categoryLoading: false,
  categoryError: false,
  selectedCategoryId: '0',
  categoryExpandedKeys: () => [],
  categoryDraggable: false,
  tabs: () => [],
  activeTab: '',
  searchFields: () => [],
  showHierarchyToggle: false,
  showHierarchy: false,
  currentPath: '',
  showTableFooter: true,
})

// ── Emits ──
const emit = defineEmits<{
  'category-add': []
  'category-retry': []
  'category-select': [keys: (string | number)[]]
  'category-expand': [keys: (string | number)[]]
  /**
   * 拖拽落点：业务页负责调后端保存。
   * parentId = 拖拽节点的新父级（0 表示根层）；
   * siblingIds = 落点所在层级的完整同级顺序（已含被拖节点），按数组下标记 sort 即可。
   */
  'category-drop': [payload: {
    dragId: string | number
    parentId: string | number
    siblingIds: (string | number)[]
  }]

  'tab-change': [key: string]

  'search': []
  'hierarchy-change': [checked: boolean]
}>()

// ── 折叠状态 ──
const categoryCollapsed = ref(false)

/**
 * 给每个节点注入层级（__level），用于「根 / 一级 / 二级」的字重与颜色区分。
 * a-tree 的 title slot 只能拿到节点数据本身，拿不到 depth，故在这里预先算好。
 */
const treeWithLevel = computed(() => {
  const walk = (nodes: any[], level: number): any[] =>
    (nodes || []).map((n: any) => ({
      ...n,
      __level: level,
      // 逻辑根（全部XX）不可被拖动，也不是真实的分类记录
      __root: level === 0,
      children: walk(n.children, level + 1),
    }))
  return walk(props.categoryTreeData, 0)
})

/**
 * 默认展开策略：首次渲染展开「根 + 一级」，让用户直接看到层级；
 * 用户点过展开/折叠后完全交给业务页的 expandedKeys（这样折叠状态不会被重置）。
 */
const userToggledExpand = ref(false)
const autoExpandedKeys = computed(() => {
  const keys: (string | number)[] = []
  const walk = (nodes: any[], level: number) => {
    for (const n of nodes || []) {
      if (level <= 1) keys.push(n.id)
      if (level < 1) walk(n.children, level + 1)
    }
  }
  walk(props.categoryTreeData, 0)
  return keys
})
const effectiveExpandedKeys = computed(() =>
  userToggledExpand.value ? props.categoryExpandedKeys : autoExpandedKeys.value
)
function handleExpand(keys: (string | number)[]) {
  userToggledExpand.value = true
  emit('category-expand', keys)
}

/** key → 层级，用于逐级展开/折叠 */
const levelByKey = computed(() => {
  const map = new Map<string, number>()
  const walk = (nodes: any[], level: number) => {
    for (const n of nodes || []) {
      map.set(String(n.id), level)
      walk(n.children, level + 1)
    }
  }
  walk(props.categoryTreeData, 0)
  return map
})

/** 展开下一级：只展开「父级已展开」的下一层，不影响其它层 */
function expandOneLevel() {
  userToggledExpand.value = true
  const current = new Set((effectiveExpandedKeys.value || []).map((k) => String(k)))
  let maxLevel = -1
  for (const key of current) {
    const lv = levelByKey.value.get(key)
    if (lv != null && lv > maxLevel) maxLevel = lv
  }
  const next = new Set(current)
  const walk = (nodes: any[], level: number, parentExpanded: boolean) => {
    for (const n of nodes || []) {
      const key = String(n.id)
      const hasChildren = !!n.children?.length
      if (hasChildren && parentExpanded && level === maxLevel + 1) {
        next.add(key)
      }
      walk(n.children, level + 1, parentExpanded && (next.has(key) || current.has(key)))
    }
  }
  walk(props.categoryTreeData, 0, true)
  emit('category-expand', [...next])
}

/** 折叠一级：移除当前展开集合里最深的一层 */
function collapseOneLevel() {
  userToggledExpand.value = true
  const current = new Set((effectiveExpandedKeys.value || []).map((k) => String(k)))
  let maxLevel = -1
  for (const key of current) {
    const lv = levelByKey.value.get(key)
    if (lv != null && lv > maxLevel) maxLevel = lv
  }
  if (maxLevel < 0) return
  for (const key of [...current]) {
    if (levelByKey.value.get(key) === maxLevel) current.delete(key)
  }
  emit('category-expand', [...current])
}

// ── 拖拽编辑 ──
/** 拖拽模式开关：默认关闭，避免浏览/点击时误拖 */
const dragMode = ref(false)

/**
 * 拖拽放置指示：按鼠标在目标行的位置分三段——
 * 上 25% = 同级放前面，下 25% = 同级放后面，中间 = 放入下一级。
 */
const dropHint = ref<{ id: string; mode: 'before' | 'after' | 'inside' } | null>(null)
let dragLeaveTimer: ReturnType<typeof setTimeout> | null = null
/** 悬停自动展开/折叠定时器 */
let hoverToggleTimer: ReturnType<typeof setTimeout> | null = null

function clearDropHint() {
  if (dragLeaveTimer) {
    clearTimeout(dragLeaveTimer)
    dragLeaveTimer = null
  }
  if (hoverToggleTimer) {
    clearTimeout(hoverToggleTimer)
    hoverToggleTimer = null
  }
  dropHint.value = null
}

/**
 * 悬停自动展开/折叠（同 PartnerListPage）：
 * 折叠节点停留 0.6s 展开；已展开节点停在上半区 0.7s 折叠。
 */
function scheduleAutoToggle(node: any, mode: 'before' | 'after' | 'inside') {
  if (hoverToggleTimer) {
    clearTimeout(hoverToggleTimer)
    hoverToggleTimer = null
  }
  const id = String(node.id ?? node.key)
  if (!node.children?.length) return
  const current = new Set((effectiveExpandedKeys.value || []).map((k) => String(k)))
  const isExpanded = current.has(id)
  if (!isExpanded && mode !== 'before') {
    hoverToggleTimer = setTimeout(() => {
      userToggledExpand.value = true
      const next = new Set((effectiveExpandedKeys.value || []).map((k) => String(k)))
      next.add(id)
      emit('category-expand', [...next])
      hoverToggleTimer = null
    }, 600)
  } else if (isExpanded && mode === 'before') {
    hoverToggleTimer = setTimeout(() => {
      userToggledExpand.value = true
      const next = new Set((effectiveExpandedKeys.value || []).map((k) => String(k)))
      next.delete(id)
      emit('category-expand', [...next])
      hoverToggleTimer = null
    }, 700)
  }
}

function onTreeDragOver(info: any) {
  if (dragLeaveTimer) {
    clearTimeout(dragLeaveTimer)
    dragLeaveTimer = null
  }
  const node = info?.node
  if (!node) return
  const el = (info?.event?.target as HTMLElement | undefined)?.closest?.('.ant-tree-treenode') as HTMLElement | null
  const rect = el?.getBoundingClientRect?.()
  let mode: 'before' | 'after' | 'inside' = 'inside'
  if (rect && typeof info?.event?.clientY === 'number') {
    const ratio = (info.event.clientY - rect.top) / rect.height
    mode = ratio < 0.25 ? 'before' : ratio > 0.75 ? 'after' : 'inside'
  } else {
    mode = info.dropToGap ? (Number(info.dropPosition) > 0 ? 'after' : 'before') : 'inside'
  }
  const id = String(node.id ?? node.key)
  // 逻辑根上方没有合法位置（不能与「全部部门/全部客户」同级）
  if ((node.__root || id === '0') && mode === 'before') {
    mode = 'inside'
  }
  if (!dropHint.value || dropHint.value.id !== id || dropHint.value.mode !== mode) {
    dropHint.value = { id, mode }
  }
  scheduleAutoToggle(node, mode)
}

function onTreeDragLeave() {
  if (dragLeaveTimer) clearTimeout(dragLeaveTimer)
  dragLeaveTimer = setTimeout(() => {
    dropHint.value = null
    dragLeaveTimer = null
  }, 120)
}

/** 按 id 递归查找节点 */
function findNodeById(nodes: any[], id: any): any | null {
  for (const n of nodes || []) {
    if (String(n.id) === String(id)) return n
    const found = findNodeById(n.children || [], id)
    if (found) return found
  }
  return null
}

/**
 * 找到某父节点下的直接子级。
 *
 * ⚠️ 不能对 parentId='0' 直接返回 nodes：本组件的树**包含逻辑根**
 * （[{id:'0', children:[一级...]}]），nodes 本身是「根节点数组」，
 * 直接返回会只拿到逻辑根一个元素，重排时 ids 只有 1~2 项，
 * 其余同级节点的 sort_order 不会更新 → 刷新后顺序看起来没变。
 */
function findChildrenOf(nodes: any[], parentId: any): any[] {
  const parent = findNodeById(nodes, parentId)
  if (parent) return parent.children || []
  // 兜底 1：树含逻辑根时，根层的 parentId 无论是什么，都应落到逻辑根的 children
  const root = (nodes || []).find((n: any) => n.__root)
  if (root) return root.children || []
  // 兜底 1.5：只有一个根节点且它带 children —— 视为逻辑根（手工构造的根可能没有 __root）
  if ((nodes || []).length === 1 && nodes[0]?.children?.length) {
    return nodes[0].children
  }
  // 兜底 2：树未包逻辑根时，'0' 表示根层
  if (String(parentId) === '0') return nodes || []
  return []
}

/**
 * 拖拽落点换算成「新父级 + 同级顺序」后抛给业务页。
 * - 拖到节点内部：成为该节点的子级，排在最后
 * - 拖到节点上/下间隙：与目标同级，按 dropPosition 插到前/后
 * 业务页只需 update(dragId,{parentId})，再按 siblingIds 顺序写 sort。
 */
function handleDrop(info: any) {
  clearDropHint()
  if (import.meta.env.DEV) {
    console.warn('[TreeDrop] event', {
      drag: info?.dragNode?.categoryName,
      dragId: info?.dragNode?.id ?? info?.dragNode?.key,
      target: info?.node?.categoryName,
      targetId: info?.node?.id ?? info?.node?.key,
      targetParentId: info?.node?.parentId,
      dropToGap: info?.dropToGap,
      dropPosition: info?.dropPosition,
    })
  }
  const dragNode = info?.dragNode
  const targetNode = info?.node
  if (!dragNode || !targetNode || dragNode.__root) {
    if (import.meta.env.DEV) console.warn('[TreeDrop] 忽略：dragNode/targetNode 缺失或拖的是逻辑根')
    return
  }
  const dragId = dragNode.id ?? dragNode.key
  const targetId = targetNode.id ?? targetNode.key
  if (dragId == null || targetId == null || String(dragId) === String(targetId)) {
    if (import.meta.env.DEV) console.warn('[TreeDrop] 忽略：拖到自身')
    return
  }

  const parentId = info.dropToGap ? (targetNode.parentId ?? 0) : targetId
  const siblings = findChildrenOf(props.categoryTreeData, parentId)
  const ids = siblings
    .map((n: any) => n.id ?? n.key)
    .filter((id: any) => String(id) !== String(dragId))

  const isRootTarget = targetNode.__root || String(targetId) === '0'
  if (isRootTarget) {
    // 落在逻辑根这一行（行内或上下间隙）：排到一级分类首位
    ids.unshift(dragId)
  } else if (info.dropToGap) {
    const targetIndex = ids.findIndex((id: any) => String(id) === String(targetId))
    // dropPosition 是目标在扁平列表里的索引，不是 ±1；用鼠标落在目标行的上半/下半判断插前/插后
    const el = (info?.event?.target as HTMLElement | undefined)?.closest?.('.ant-tree-treenode') as HTMLElement | null
    const rect = el?.getBoundingClientRect?.()
    const after = rect && typeof info?.event?.clientY === 'number'
      ? info.event.clientY > rect.top + rect.height / 2
      : Number(info.dropPosition) > 0
    const insertAt = targetIndex < 0
      ? ids.length
      : (after ? targetIndex + 1 : targetIndex)
    ids.splice(insertAt, 0, dragId)
  } else {
    ids.push(dragId)
  }

  // 顺序没变（拖回原位）就不抛事件，避免无意义写库
  const originalIds = siblings.map((n: any) => n.id ?? n.key)
  if (ids.length === originalIds.length
      && ids.every((id: any, i: number) => String(id) === String(originalIds[i]))) {
    if (import.meta.env.DEV) {
      console.warn('[TreeDrop] 忽略：计算出的顺序与原顺序一致', { parentId, ids, originalIds })
    }
    return
  }

  if (import.meta.env.DEV) console.warn('[TreeDrop] 抛出 category-drop', { parentId, ids })
  emit('category-drop', { dragId, parentId, siblingIds: ids })
}

/**
 * 表格展开联动：BillDetailTable 点「表格展开显示」时冒泡 table-expand-change，
 * 本组件据此隐藏底部分页区（表格下方区域让位，表格才能占满到页面底部）。
 * 业务页无需再自己接 expand-change + 传 :show-table-footer。
 */
const tableExpanded = ref(false)
function onTableExpandChange(e: Event) {
  tableExpanded.value = !!(e as CustomEvent).detail
}

function toggleCollapse() {
  categoryCollapsed.value = !categoryCollapsed.value
}

// ── Methods ──
function getSearchComponent(field: SearchField) {
  const map: Record<string, any> = {
    input: Input,
    select: Select,
    date: DatePicker,
    checkbox: Checkbox,
  }
  return map[field.type] || Input
}

function getSearchProps(field: SearchField) {
  const baseProps: any = {
    size: 'small',
    style: { width: `${field.width || 140}px` },
    placeholder: field.placeholder || `请输入${field.label}`,
    allowClear: true,
  }

  if (field.type === 'select') {
    baseProps.options = field.options
  }

  return baseProps
}
</script>

<style scoped>
/* ── 整体布局：垂直堆叠 ── */
.category-list-layout {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  background: var(--surface-page);
  overflow: hidden;
}

/* ── Tab 标签栏：浅色胶囊，与顶部 TabsView 同一视觉 ── */
.tab-bar {
  background: var(--workspace-band-bg);
  padding: 0;
  flex-shrink: 0;
  position: relative;
  z-index: 3;
}
.tab-items {
  display: flex;
  justify-content: center;
  align-items: flex-end;
  gap: 4px;
  height: 38px;
  width: 100%;
  padding: 0 20px;
  box-sizing: border-box;
}
.tab-item {
  padding: 6px 22px;
  font-size: 14px;
  color: var(--workspace-band-text);
  cursor: pointer;
  transition: color 0.2s;
  user-select: none;
  white-space: nowrap;
  position: relative;
  border-radius: 6px 6px 0 0;
  border: 1px solid var(--workspace-band-border);
  border-bottom: none;
}
.tab-item:hover:not(.active) {
  color: var(--workspace-band-text-active);
  background: var(--workspace-band-hover);
}
.tab-item.active {
  color: var(--text-1);
  background: var(--surface);
  font-weight: 500;
  border-color: var(--workspace-tab-active-border);
  padding-bottom: 8px;
  margin-bottom: -1px;
  z-index: 2;
}
.tab-item.active::before,
.tab-item.active::after {
  content: '';
  position: absolute;
  bottom: 0;
  width: 9999px;
  height: 1px;
  background: var(--workspace-band-border);
}
.tab-item.active::before { right: 100%; }
.tab-item.active::after { left: 100%; }

/* ── 工具栏 ── */
.toolbar-section {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 8px 16px;
  height: 40px;
  background: var(--surface);
  border-bottom: 1px solid var(--border-subtle);
  flex-shrink: 0;
  position: relative;
  z-index: 2;
}
.toolbar-left,
.toolbar-right {
  display: flex;
  align-items: center;
  gap: 8px;
}

/* ── 搜索栏 ── */
.search-section {
  padding: 10px 16px;
  background: var(--surface);
  border-bottom: 1px solid var(--border-subtle);
  flex-shrink: 0;
  position: relative;
  z-index: 2;
}
.search-row {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}
.search-row.second-row {
  margin-top: 8px;
}
.search-item {
  display: flex;
  align-items: center;
  gap: 6px;
}
.search-label {
  font-size: 14px;
  color: var(--text-2);
  white-space: nowrap;
}
.btn-search {
  margin-left: 8px;
}

/* ─ 内容行：分类树 + 表格（两者均直通页面底部） ── */
.content-row {
  display: flex;
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

/* ── 左侧分类面板（直通页面底部） ── */
.category-panel {
  width: 220px;
  min-width: 180px;
  background: var(--surface);
  border-right: 1px solid var(--border-subtle);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  flex-shrink: 0;
}

.category-header {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 6px 8px 4px;
  border-bottom: 1px solid var(--border-subtle);
  flex-shrink: 0;
  background: var(--surface-sunken);
}
/* 第一行：标题 + 收起；标题超长省略，不再挤压按钮 */
.category-header-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 4px;
  min-width: 0;
}
.category-title {
  flex: 1;
  min-width: 0;
  font-weight: 600;
  font-size: 14px;
  color: var(--text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
/* 第二行：展开/折叠 + 页面操作，图标按钮紧凑排列 */
.category-header-actions {
  display: flex;
  align-items: center;
  justify-content: flex-start;
  flex-wrap: wrap;
}
/* 收起面板靠右，与左侧操作区分开 */
.header-collapse-btn {
  margin-left: auto;
}
.category-header-actions :deep(.ant-btn) {
  height: 22px;
  padding: 0 4px;
}

.category-tree-container {
  flex: 1;
  overflow-y: auto;
  padding: 8px;
  min-height: 0;
}

.cat-count {
  font-size: 12px;
  color: var(--text-3);
  margin-left: 4px;
}

.category-error {
  padding: 12px;
}
.category-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 24px 12px;
  text-align: center;
}
.category-empty-icon {
  font-size: 36px;
  color: var(--border-strong);
  margin-bottom: 8px;
}
.category-empty-text {
  font-size: 13px;
  color: var(--text-3);
  margin: 0 0 8px 0;
}

/* 分类面板底部路径 */
.category-breadcrumb {
  padding: 8px 12px;
  border-top: 1px solid var(--border-subtle);
  background: var(--surface-sunken);
  flex-shrink: 0;
  font-size: 12px;
  color: var(--text-3);
}
.breadcrumb-text {
  color: var(--text-3);
}
.breadcrumb-path {
  color: var(--brand-500);
}

/* ── 分类折叠状态：窄条拉手 ── */
.category-collapse-bar {
  width: 32px;
  background: var(--surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  display: flex;
  align-items: flex-start;
  justify-content: center;
  padding-top: 6px;
  flex-shrink: 0;
}
.collapse-toggle-btn {
  padding: 2px 4px;
  font-size: 14px;
  color: var(--text-3);
}
.collapse-toggle-btn:hover {
  color: var(--brand-500);
}

/* ─ 右侧表格面板（直通页面底部） ─ */
.table-panel {
  flex: 1;
  min-width: 0;
  background: var(--surface);
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.table-section {
  flex: 1;
  min-height: 0;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

/* ── 表格底部区域（分页器） ── */
.table-footer-section {
  flex-shrink: 0;
}

/* ── 分页栏（表格面板底部，居中） ── */
.pagination-bar {
  display: flex;
  justify-content: center;
  align-items: center;
  padding: 8px 16px;
  background: var(--surface-sunken);
  border-top: 1px solid var(--border-subtle);
  flex-shrink: 0;
  gap: 24px;
}

.pagination-center {
  display: flex;
  align-items: center;
}

.pagination-info {
  display: flex;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
}

.total-text,
.page-size-label {
  font-size: 13px;
  color: var(--text-2);
}

/* ── a-tree 选中节点高亮（品牌色） ── */
:deep(.ant-tree-node-selected) {
  background: var(--brand-50) !important;
  color: var(--brand-600);
}
:deep(.ant-tree-node-selected:hover) {
  background: var(--brand-100) !important;
}

/* ── a-tree 节点基础样式 ── */
:deep(.ant-tree-node-content-wrapper) {
  padding: 2px 4px;
  border-radius: 3px;
  min-width: 0;
}

/*
 * 层级视觉：面板只有 220px，不能靠大缩进（24px × 3 级会把文字挤没）。
 * 业界做法（VS Code / Odoo / AntD Pro）：缩进压到 16px + 竖向引导线，
 * 再用字重/颜色区分层级 —— 省宽度，但「根 / 一级 / 二级」一眼可辨。
 */
:deep(.ant-tree-indent-unit) {
  position: relative;
  /* 宽度由全局 pc.css 统一设置（.ant-tree .ant-tree-indent-unit） */
}
:deep(.ant-tree-indent-unit::before) {
  content: '';
  position: absolute;
  top: -1px;
  bottom: -1px;
  right: 13px;
  border-left: 1px solid var(--border-subtle);
}
/* 根节点整行浅色底 + 加粗，与一级、二级拉开第一层区分 */
:deep(.ant-tree-treenode:first-child) > .ant-tree-node-content-wrapper {
  background: var(--brand-50);
  border-radius: var(--radius-xs);
  font-weight: 600;
}
:deep(.ant-tree-treenode:first-child) > .ant-tree-node-content-wrapper:hover {
  background: var(--brand-100);
}
.tree-node-name {
  display: inline-block;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: bottom;
}

/* ── 拖拽放置指示（用 vc-tree 自带的 drag-over 状态类，避免改动节点布局） ── */
:deep(.ant-tree-treenode) {
  position: relative;
}
:deep(.ant-tree-treenode.drag-over-gap-top)::before,
:deep(.ant-tree-treenode.drag-over-gap-bottom)::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  height: 2px;
  background: var(--brand-500);
  border-radius: 2px;
  pointer-events: none;
  z-index: 2;
}
:deep(.ant-tree-treenode.drag-over-gap-top)::before {
  top: -1px;
}
:deep(.ant-tree-treenode.drag-over-gap-bottom)::after {
  bottom: -1px;
}
:deep(.ant-tree-treenode.drag-over) > .ant-tree-node-content-wrapper {
  background: var(--brand-50);
  box-shadow: inset 0 0 0 1px var(--brand-500);
  border-radius: 3px;
}
/* 逻辑根（第一行）上方没有合法放置位置：隐藏上插入线，改为「放入下一级」高亮 */
:deep(.ant-tree-treenode:first-child.drag-over-gap-top)::before {
  display: none;
}
:deep(.ant-tree-treenode:first-child.drag-over-gap-top) > .ant-tree-node-content-wrapper {
  background: var(--brand-50);
  box-shadow: inset 0 0 0 1px var(--brand-500);
  border-radius: 3px;
}
.drag-mode-hint {
  position: sticky;
  top: 0;
  z-index: 5;
  margin: 0 0 6px;
  padding: 4px 8px;
  font-size: 12px;
  line-height: 18px;
  color: var(--text-on-solid);
  text-align: center;
  background: var(--brand-500);
  border-radius: var(--radius-xs);
}
/* 根分类 */
.tree-node-lv0 {
  font-weight: 600;
  font-size: 14px;
  color: var(--brand-700);
  background: var(--brand-50);
  border-radius: var(--radius-xs);
  padding: 0 4px;
}
/* 一级分类：加粗 */
.tree-node-lv1 {
  font-weight: 600;
  font-size: 14px;
  color: var(--text-1);
}
/* 二级及更深：常规、略小、次要色 */
.tree-node-lv2,
.tree-node-lv3,
.tree-node-lv4,
.tree-node-lv5 {
  font-weight: 400;
  font-size: 13px;
  color: var(--text-2);
}
:deep(.ant-tree-node-content-wrapper:hover) {
  background: var(--surface-sunken);
}

/* ── 紧凑尺寸 ── */
:deep(.ant-input-sm),
:deep(.ant-input-number-sm),
:deep(.ant-select-single.ant-select-sm .ant-select-selector),
:deep(.ant-picker-small),
:deep(.ant-btn-sm) {
  height: 28px;
  line-height: 26px;
  font-size: 13px;
}
</style>
