<template>
  <div class="section-editor">
    <a-alert
      type="info"
      show-icon
      banner
      class="section-tip"
      message="分区模板：内容按「区」从上到下排版，明细超过每页行数会自动分页；纸张、边距、每页行数等参数在右侧「分区属性」里调整。"
    />

    <a-collapse
      v-model:active-key="activeKeys"
      :bordered="false"
      expand-icon-position="end"
    >
      <a-collapse-panel
        v-for="block in blocks"
        :key="block.key"
      >
        <template #header>
          <span class="block-title">{{ block.title }}</span>
          <span class="block-hint">{{ block.hint }}</span>
        </template>

        <div class="entry-list">
          <!-- 页眉 / 页脚：竖着排的条目（文字、字段、页码） -->
          <template v-if="block.kind === 'flow'">
            <div
              v-for="(item, idx) in listOf(block.key)"
              :key="idx"
              class="entry-row"
              :class="{ active: isActive(block.key, idx, 'entry') }"
              @click="selectEntry(block.key, idx)"
            >
              <a-select
                :value="item.type || 'label'"
                size="small"
                class="entry-type"
                @change="(v: any) => changeFlowType(block.key, idx, v)"
                @click.stop
              >
                <a-select-option value="label">
                  文字
                </a-select-option>
                <a-select-option value="field">
                  字段
                </a-select-option>
                <a-select-option value="pageNumber">
                  页码
                </a-select-option>
                <a-select-option value="barcode">
                  条码
                </a-select-option>
                <a-select-option value="qrcode">
                  二维码
                </a-select-option>
                <a-select-option value="image">
                  图片
                </a-select-option>
              </a-select>

              <a-input
                v-if="(item.type || 'label') === 'label'"
                v-model:value="item.content"
                size="small"
                placeholder="要打印的文字"
                @change="emitChange"
                @click.stop
              />
              <template v-else-if="item.type === 'field'">
                <a-input
                  v-model:value="item.label"
                  size="small"
                  class="entry-label"
                  placeholder="显示名称（可改）"
                  @change="emitChange"
                  @click.stop
                />
                <a-auto-complete
                  v-model:value="item.field"
                  :options="headOptions"
                  :filter-option="filterOption"
                  size="small"
                  class="entry-field"
                  placeholder="选择或输入字段"
                  @change="emitChange"
                  @click.stop
                />
              </template>
              <template v-else-if="item.type === 'barcode' || item.type === 'qrcode'">
                <a-auto-complete
                  v-model:value="item.field"
                  :options="headOptions"
                  :filter-option="filterOption"
                  size="small"
                  class="entry-field"
                  :placeholder="item.type === 'barcode' ? '条码内容字段' : '二维码内容字段'"
                  @change="emitChange"
                  @click.stop
                />
                <a-select
                  v-if="item.type === 'barcode'"
                  v-model:value="item.barcodeFormat"
                  size="small"
                  class="entry-label"
                  @change="emitChange"
                  @click.stop
                >
                  <a-select-option
                    v-for="fmt in BARCODE_FORMATS"
                    :key="fmt"
                    :value="fmt"
                  >
                    {{ fmt }}
                  </a-select-option>
                </a-select>
              </template>
              <template v-else-if="item.type === 'image'">
                <a-input
                  v-model:value="item.src"
                  size="small"
                  placeholder="图片地址 http://…"
                  @change="emitChange"
                  @click.stop
                />
              </template>
              <span
                v-else
                class="entry-note"
              >自动填「第几页 / 共几页」</span>

              <a-button aria-label="上移"
                size="small"
                type="text"
                :disabled="idx === 0"
                @click.stop="moveEntry(block.key, idx, -1)"
              >
                <template #icon>
                  <ArrowUpOutlined />
                </template>
              </a-button>
              <a-button aria-label="下移"
                size="small"
                type="text"
                :disabled="idx === listOf(block.key).length - 1"
                @click.stop="moveEntry(block.key, idx, 1)"
              >
                <template #icon>
                  <ArrowDownOutlined />
                </template>
              </a-button>
              <a-button aria-label="删除"
                size="small"
                type="text"
                danger
                @click.stop="removeEntry(block.key, idx)"
              >
                <template #icon>
                  <DeleteOutlined />
                </template>
              </a-button>
            </div>

            <a-button
              type="dashed"
              block
              size="small"
              @click="addFlowEntry(block.key)"
            >
              + 添加条目
            </a-button>
          </template>

          <!-- 单据信息 / 合计：栅格排布的条目（文字、字段） -->
          <template v-else-if="block.kind === 'grid'">
            <div
              v-for="(item, idx) in listOf(block.key)"
              :key="idx"
              class="entry-row"
              :class="{ active: isActive(block.key, idx, 'entry') }"
              @click="selectEntry(block.key, idx)"
            >
              <a-select
                :value="item.type || 'field'"
                size="small"
                class="entry-type"
                @change="(v: any) => changeGridType(block.key, idx, v)"
                @click.stop
              >
                <a-select-option value="field">
                  字段
                </a-select-option>
                <a-select-option value="label">
                  文字
                </a-select-option>
              </a-select>

              <a-input
                v-if="item.type === 'label'"
                v-model:value="item.content"
                size="small"
                placeholder="要打印的文字"
                @change="emitChange"
                @click.stop
              />
              <template v-else>
                <a-input
                  v-model:value="item.label"
                  size="small"
                  class="entry-label"
                  placeholder="显示名称（可改）"
                  @change="emitChange"
                  @click.stop
                />
                <a-auto-complete
                  v-model:value="item.field"
                  :options="headOptions"
                  :filter-option="filterOption"
                  size="small"
                  class="entry-field"
                  placeholder="选择或输入字段"
                  @change="emitChange"
                  @click.stop
                />
              </template>

              <a-input-number
                :value="item.span || 1"
                :min="1"
                :max="99"
                size="small"
                class="entry-span"
                @change="(v: any) => setSpan(block.key, idx, v)"
                @click.stop
              />

              <a-button aria-label="上移"
                size="small"
                type="text"
                :disabled="idx === 0"
                @click.stop="moveEntry(block.key, idx, -1)"
              >
                <template #icon>
                  <ArrowUpOutlined />
                </template>
              </a-button>
              <a-button aria-label="下移"
                size="small"
                type="text"
                :disabled="idx === listOf(block.key).length - 1"
                @click.stop="moveEntry(block.key, idx, 1)"
              >
                <template #icon>
                  <ArrowDownOutlined />
                </template>
              </a-button>
              <a-button aria-label="删除"
                size="small"
                type="text"
                danger
                @click.stop="removeEntry(block.key, idx)"
              >
                <template #icon>
                  <DeleteOutlined />
                </template>
              </a-button>
            </div>

            <a-button
              type="dashed"
              block
              size="small"
              @click="addGridEntry(block.key)"
            >
              + 添加条目
            </a-button>
          </template>

          <!-- 明细：一行一个列定义 -->
          <template v-else>
            <div
              ref="widthBarRef"
              class="cw-preview"
            >
              <div
                v-for="(col, idx) in columnsOf()"
                :key="'cw' + idx"
                class="cw-cell"
                :style="{ width: colWidthPercent(idx) }"
                :title="`${col.header || '列' + (idx + 1)}：拖动右侧边界调整列宽`"
              >
                <span class="cw-label">{{ col.header || '列' + (idx + 1) }}</span>
                <span
                  v-if="idx < columnsOf().length - 1"
                  class="cw-handle"
                  @mousedown.stop.prevent="startResize(idx, $event)"
                />
              </div>
            </div>
            <div class="entry-list-head">
              拖动上方列边界调整宽度（自动保持总宽）；也可直接填写列宽 px。列顺序就是打印顺序，留空则自动分配。
            </div>
            <div
              v-for="(col, idx) in columnsOf()"
              :key="idx"
              class="entry-row col-row"
              :class="{ active: isActive('items', idx, 'column') }"
              @click="selectColumn(idx)"
            >
              <a-input
                v-model:value="col.header"
                size="small"
                class="col-header"
                placeholder="列标题"
                @change="emitChange"
                @click.stop
              />
              <a-auto-complete
                v-model:value="col.field"
                :options="itemOptions"
                :filter-option="filterOption"
                size="small"
                class="col-field"
                placeholder="选择或输入字段"
                @change="emitChange"
                @click.stop
              />
              <a-input
                v-model:value="col.width"
                size="small"
                class="col-width"
                placeholder="列宽"
                @change="emitChange"
                @click.stop
              />
              <a-select
                v-model:value="col.align"
                size="small"
                class="col-align"
                placeholder="对齐"
                allow-clear
                @change="emitChange"
                @click.stop
              >
                <a-select-option value="left">
                  左
                </a-select-option>
                <a-select-option value="center">
                  中
                </a-select-option>
                <a-select-option value="right">
                  右
                </a-select-option>
              </a-select>
              <a-select
                v-model:value="col.agg"
                size="small"
                class="col-agg"
                placeholder="汇总"
                allow-clear
                @change="emitChange"
                @click.stop
              >
                <a-select-option value="sum">
                  求和
                </a-select-option>
              </a-select>
              <a-input-number
                v-model:value="col.digits"
                :min="0"
                :max="6"
                size="small"
                class="col-digits"
                placeholder="小数位"
                @change="emitChange"
                @click.stop
              />

              <a-button aria-label="上移"
                size="small"
                type="text"
                :disabled="idx === 0"
                @click.stop="moveColumn(idx, -1)"
              >
                <template #icon>
                  <ArrowUpOutlined />
                </template>
              </a-button>
              <a-button aria-label="下移"
                size="small"
                type="text"
                :disabled="idx === columnsOf().length - 1"
                @click.stop="moveColumn(idx, 1)"
              >
                <template #icon>
                  <ArrowDownOutlined />
                </template>
              </a-button>
              <a-button aria-label="删除"
                size="small"
                type="text"
                danger
                @click.stop="removeColumn(idx)"
              >
                <template #icon>
                  <DeleteOutlined />
                </template>
              </a-button>
            </div>

            <a-button
              type="dashed"
              block
              size="small"
              @click="addColumn"
            >
              + 添加列
            </a-button>
            <div class="entry-list-foot">
              有任意一列选了「求和」，末页会自动打印合计行（按全部明细汇总）。
            </div>
          </template>
        </div>
      </a-collapse-panel>
    </a-collapse>
  </div>
</template>

<script setup lang="ts">
import { ref, onUnmounted } from 'vue'
import {
  ArrowUpOutlined,
  ArrowDownOutlined,
  DeleteOutlined,
} from '@ant-design/icons-vue'

/** 分区条目/列的选择位置，与父级设计器共享 */
export interface SelectedEntryRef {
  section: string
  index: number
  kind: 'entry' | 'column'
}

const props = defineProps<{
  /** templateJson.sections */
  sections: any
  /** 五个区的元信息（标题、说明、类型），由设计器统一定义 */
  blocks: Array<{ key: string; title: string; hint: string; kind: string }>
  /** 单据头字段下拉 */
  headOptions: Array<{ value: string }>
  /** 明细列字段下拉 */
  itemOptions: Array<{ value: string }>
  selected: SelectedEntryRef | null
}>()

const emit = defineEmits<{
  (e: 'select', payload: SelectedEntryRef | null): void
  (e: 'change'): void
}>()

// 默认全部展开：各区的条目一眼可见，不用逐个点开找
const activeKeys = ref<string[]>(props.blocks.map((b) => b.key))

function listOf(key: string): any[] {
  return props.sections?.[key]?.items || []
}

function columnsOf(): any[] {
  return props.sections?.items?.columns || []
}

function emitChange() {
  emit('change')
}

// ── 列宽拖拽（可视化条） ────────────────────────────────
const widthBarRef = ref<HTMLElement | null>(null)
const resizing = ref<{
  idx: number
  startX: number
  startWidths: number[]
  barWidth: number
} | null>(null)

function widthPxOf(col: any): number {
  const raw = col?.width
  const value = typeof raw === 'number' ? raw : parseFloat(String(raw || ''))
  return Number.isFinite(value) && value > 0 ? value : 90
}

function colWidthPercent(idx: number): string {
  const widths = columnsOf().map(widthPxOf)
  const total = widths.reduce((sum, w) => sum + w, 0) || 1
  return `${(widths[idx] / total) * 100}%`
}

function startResize(idx: number, event: MouseEvent) {
  const bar = widthBarRef.value
  if (!bar) return
  // 拖动开始时记一次快照（撤销点），拖动过程中不再逐帧 emit，避免把撤销栈刷爆
  emitChange()
  resizing.value = {
    idx,
    startX: event.clientX,
    startWidths: columnsOf().map(widthPxOf),
    barWidth: Math.max(1, bar.getBoundingClientRect().width),
  }
  window.addEventListener('mousemove', onResizeMove)
  window.addEventListener('mouseup', stopResize)
}

/** 拖右边框：本列加宽、右邻列收窄，保持总宽不变（生产级表格设计器的常规行为） */
function onResizeMove(event: MouseEvent) {
  const state = resizing.value
  if (!state) return
  const cols = columnsOf()
  if (!cols[state.idx]) return

  const total = state.startWidths.reduce((sum, w) => sum + w, 0) || 1
  const delta = ((event.clientX - state.startX) / state.barWidth) * total
  const min = 30
  const current = state.startWidths[state.idx]
  let nextWidth = 0

  if (state.idx + 1 < cols.length) {
    const pair = current + state.startWidths[state.idx + 1]
    nextWidth = Math.min(pair - min, Math.max(min, current + delta))
    const right = pair - nextWidth
    cols[state.idx + 1].width = `${Math.round(right)}px`
    cols[state.idx].width = `${Math.round(nextWidth)}px`
  } else {
    nextWidth = Math.max(min, current + delta)
    cols[state.idx].width = `${Math.round(nextWidth)}px`
  }
}

function stopResize() {
  resizing.value = null
  window.removeEventListener('mousemove', onResizeMove)
  window.removeEventListener('mouseup', stopResize)
  // 撤销点已在拖动开始时记录，结束时不再重复入栈
}

onUnmounted(stopResize)

/** 值为空（含未填）时给个空串兜底，好让输入框是受控的 */
function isBlank(value: any) {
  return value === null || value === undefined
}

function isActive(section: string, index: number, kind: 'entry' | 'column') {
  const s = props.selected
  return !!s && s.section === section && s.index === index && s.kind === kind
}

function selectEntry(section: string, index: number) {
  emit('select', { section, index, kind: 'entry' })
}

function selectColumn(index: number) {
  emit('select', { section: 'items', index, kind: 'column' })
}

/** 条码码制：与后端 BarcodeImageRenderer 支持的取值保持一致，写错会退回文字 */
const BARCODE_FORMATS = ['CODE128', 'CODE39', 'EAN13', 'ITF', 'UPCA']

/** 下拉按子串过滤，同时允许输入清单外的字段名（兼容历史模板） */
function filterOption(input: string, option: { value: string }) {
  return option.value.toLowerCase().includes(input.toLowerCase())
}

// ── 页眉 / 页脚条目 ────────────────────────────────────

function addFlowEntry(section: string) {
  const list = props.sections?.[section]?.items
  if (!list) return
  list.push({ type: 'label', content: '新文字' })
  emit('select', { section, index: list.length - 1, kind: 'entry' })
  emitChange()
}

function changeFlowType(section: string, idx: number, type: string) {
  const item = listOf(section)[idx]
  if (!item) return
  item.type = type
  if (type === 'pageNumber') {
    if (!item.format) item.format = '第{0}页 / 共{1}页'
    delete item.field
    delete item.label
    delete item.content
  } else if (type === 'barcode' || type === 'qrcode') {
    // 码图内容来自字段值，需要一个字段名
    if (isBlank(item.field)) item.field = ''
    if (type === 'barcode') {
      if (isBlank(item.barcodeFormat)) item.barcodeFormat = 'CODE128'
    } else {
      delete item.barcodeFormat
    }
    delete item.content
    delete item.label
    delete item.format
  } else if (type === 'image') {
    if (isBlank(item.src)) item.src = ''
    delete item.field
    delete item.label
    delete item.content
    delete item.format
    delete item.barcodeFormat
  } else if (type === 'field') {
    if (isBlank(item.field)) item.field = ''
    delete item.content
    delete item.format
    delete item.src
    delete item.barcodeFormat
  } else {
    if (isBlank(item.content)) item.content = ''
    delete item.field
    delete item.label
    delete item.format
    delete item.src
    delete item.barcodeFormat
  }
  emitChange()
}

// ── 单据信息 / 合计条目 ────────────────────────────────

function addGridEntry(section: string) {
  const list = props.sections?.[section]?.items
  if (!list) return
  list.push({ type: 'field', label: '标签', field: '', span: 6 })
  emit('select', { section, index: list.length - 1, kind: 'entry' })
  emitChange()
}

function changeGridType(section: string, idx: number, type: string) {
  const item = listOf(section)[idx]
  if (!item) return
  item.type = type
  if (type === 'label') {
    if (isBlank(item.content)) item.content = ''
    delete item.field
    delete item.label
  } else {
    if (isBlank(item.field)) item.field = ''
    delete item.content
  }
  emitChange()
}

function setSpan(section: string, idx: number, span: number) {
  const item = listOf(section)[idx]
  if (!item) return
  item.span = span || 1
  emitChange()
}

// ── 明细列 ──────────────────────────────────────────────

function addColumn() {
  const section = props.sections?.items
  if (!section) return
  if (!section.columns) section.columns = []
  section.columns.push({ header: '新列', field: '', width: '' })
  emit('select', { section: 'items', index: section.columns.length - 1, kind: 'column' })
  emitChange()
}

function removeColumn(idx: number) {
  const list = columnsOf()
  if (idx < 0 || idx >= list.length) return
  list.splice(idx, 1)
  emit('select', null)
  emitChange()
}

function moveColumn(idx: number, dir: number) {
  moveAt(columnsOf(), idx, dir)
}

// ── 通用 ────────────────────────────────────────────────

function removeEntry(section: string, idx: number) {
  const list = listOf(section)
  if (idx < 0 || idx >= list.length) return
  list.splice(idx, 1)
  emit('select', null)
  emitChange()
}

function moveEntry(section: string, idx: number, dir: number) {
  moveAt(listOf(section), idx, dir)
  emitChange()
}

function moveAt(list: any[], idx: number, dir: number) {
  const target = idx + dir
  if (idx < 0 || idx >= list.length || target < 0 || target >= list.length) return
  const [item] = list.splice(idx, 1)
  list.splice(target, 0, item)
}
</script>

<style scoped>
.section-editor {
  width: 100%;
}

.section-tip {
  margin-bottom: 8px;
}

.block-title {
  font-weight: 600;
  font-size: 13px;
}

.block-hint {
  margin-left: 8px;
  font-size: 12px;
  color: var(--text-3);
}

.entry-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.entry-list-head,
.entry-list-foot {
  font-size: 12px;
  color: var(--text-3);
}

.entry-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  padding: 4px 6px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-xs);
  background: var(--surface-sunken);
  cursor: pointer;
}

.entry-row:hover {
  border-color: #c2d3ff;
}

.entry-row.active {
  border-color: var(--brand-500);
  background: var(--brand-50);
}

.entry-type {
  width: 76px;
}

.entry-label {
  width: 110px;
}

.entry-field {
  width: 140px;
}

.entry-span {
  width: 72px;
}

.entry-note {
  flex: 1;
  font-size: 12px;
  color: var(--text-3);
}

.col-header {
  width: 100px;
}

.col-field {
  width: 120px;
}

.col-width {
  width: 80px;
}

.col-align {
  width: 68px;
}

.col-agg {
  width: 72px;
}

.col-digits {
  width: 76px;
}

/* 列宽可视化条：拖动列边界调整宽度，比例与打印表格一致 */
.cw-preview {
  display: flex;
  width: 100%;
  height: 30px;
  margin-bottom: 4px;
  overflow: hidden;
  user-select: none;
  background: var(--surface-sunken);
  border: 1px solid var(--border-default);
  border-radius: var(--radius-xs);
}

.cw-cell {
  position: relative;
  display: flex;
  flex: 0 0 auto;
  align-items: center;
  justify-content: center;
  min-width: 0;
  font-size: 12px;
  color: var(--text-2);
  border-right: 1px dashed var(--border-strong);
}

.cw-cell:last-child {
  border-right: 0;
}

.cw-label {
  padding: 0 6px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cw-handle {
  position: absolute;
  top: 0;
  right: -4px;
  z-index: 2;
  width: 8px;
  height: 100%;
  cursor: col-resize;
}

.cw-handle:hover {
  background: rgb(47 107 255 / 25%);
}

:deep(.ant-collapse-header) {
  padding: 6px 8px !important;
}

:deep(.ant-collapse-content-box) {
  padding: 8px !important;
}
</style>
