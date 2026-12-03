<template>
  <div
    class="section-canvas-outer"
    :style="outerStyle"
  >
    <div
      class="section-paper"
      :style="paperStyle"
      @click.self="emit('select', null)"
    >
      <!-- 页眉 -->
      <div
        v-if="flowItems('pageHeader').length"
        class="sc-flow"
        :style="flowBoxStyle('pageHeader')"
        @dragover.prevent
        @drop="onFieldDrop($event, 'pageHeader')"
      >
        <div
          v-for="(item, idx) in flowItems('pageHeader')"
          :key="'ph' + idx"
          class="sc-entry"
          :class="{ 'is-selected': isSelected('pageHeader', idx, 'entry') }"
          :style="entryStyle(item)"
          @click.stop="selectEntry('pageHeader', idx)"
        >
          {{ displayValue(item) }}
        </div>
      </div>
      <div
        v-else
        class="sc-drop-placeholder"
        @dragover.prevent
        @drop="onFieldDrop($event, 'pageHeader')"
      >
        拖入字段到页头
      </div>

      <!-- 单据头 -->
      <div
        v-if="gridItems('docHeader').length"
        class="sc-grid"
        :class="{ bordered: isGridBordered('docHeader') }"
        :style="gridStyle('docHeader')"
        @dragover.prevent
        @drop="onFieldDrop($event, 'docHeader')"
      >
        <div
          v-for="(item, idx) in gridItems('docHeader')"
          :key="'dh' + idx"
          class="sc-grid-cell"
          :class="{ 'is-selected': isSelected('docHeader', idx, 'entry') }"
          :style="{ gridColumn: `span ${Math.max(1, Number(item.span) || 1)}` }"
          @click.stop="selectEntry('docHeader', idx)"
        >
          <span
            v-if="item.type !== 'label' && item.label"
            class="sc-label"
          >{{ item.label }}：</span>
          <span class="sc-value">{{ displayValue(item) }}</span>
        </div>
      </div>
      <div
        v-else
        class="sc-drop-placeholder"
        @dragover.prevent
        @drop="onFieldDrop($event, 'docHeader')"
      >
        拖入字段到单据信息
      </div>

      <!-- 明细表 -->
      <div
        v-if="columns.length"
        class="sc-items-wrap"
        :class="{ 'is-selected-section': selected?.section === 'items' && selected?.kind !== 'column' }"
        @dragover.prevent
        @drop="onFieldDrop($event, 'items')"
      >
        <table
          ref="tableRef"
          class="sc-items"
          :class="{ 'is-bordered': itemsBordered }"
          :style="itemsTableStyle"
        >
          <colgroup>
            <col
              v-for="(col, idx) in columns"
              :key="'c' + idx"
              :style="colStyle(col)"
            >
          </colgroup>
          <thead>
            <tr>
              <th
                v-for="(col, idx) in columns"
                :key="'h' + idx"
                :class="{ 'is-selected': isSelected('items', idx, 'column') }"
                :style="cellStyleFor(col)"
                @click.stop="selectColumn(idx)"
              >
                {{ col.header || '列' + (idx + 1) }}
                <span
                  v-if="col.formatConfig?.type === 'expression'"
                  class="fn-col-mark"
                  title="函数列"
                >ƒ</span>
                <span
                  v-if="idx < columns.length - 1"
                  class="sc-col-handle"
                  @mousedown.stop.prevent="startResize(idx, $event)"
                />
              </th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="(row, rIdx) in previewRows"
              :key="'r' + rIdx"
            >
              <td
                v-for="(col, cIdx) in columns"
                :key="'d' + cIdx"
                :class="{ 'is-selected-cell': isSelected('items', cIdx, 'column') }"
                :style="cellStyleFor(col)"
                @click.stop="selectColumn(cIdx)"
              >
                {{ cellText(col, row) }}
              </td>
            </tr>
          </tbody>
          <tfoot v-if="showTotal">
            <tr>
              <td
                v-for="(col, idx) in columns"
                :key="'t' + idx"
                :style="{ ...cellStyleFor(col), fontWeight: 'bold' }"
              >
                {{ totalText(col, idx) }}
              </td>
            </tr>
          </tfoot>
        </table>
        <div class="sc-drag-tip">
          拖动表头右侧边界调整列宽
        </div>
      </div>
      <div
        v-else
        class="sc-drop-placeholder"
        @dragover.prevent
        @drop="onFieldDrop($event, 'items')"
      >
        拖入字段到明细表
      </div>

      <!-- 合计区 -->
      <div
        v-if="gridItems('summary').length"
        class="sc-grid sc-summary"
        :class="{ bordered: isGridBordered('summary') }"
        :style="gridStyle('summary')"
        @dragover.prevent
        @drop="onFieldDrop($event, 'summary')"
      >
        <div
          v-for="(item, idx) in gridItems('summary')"
          :key="'sm' + idx"
          class="sc-grid-cell"
          :class="{ 'is-selected': isSelected('summary', idx, 'entry') }"
          :style="{ gridColumn: `span ${Math.max(1, Number(item.span) || 1)}` }"
          @click.stop="selectEntry('summary', idx)"
        >
          <span
            v-if="item.type !== 'label' && item.label"
            class="sc-label"
          >{{ item.label }}：</span>
          <span class="sc-value">{{ displayValue(item) }}</span>
        </div>
      </div>
      <div
        v-else
        class="sc-drop-placeholder"
        @dragover.prevent
        @drop="onFieldDrop($event, 'summary')"
      >
        拖入字段到合计
      </div>

      <!-- 页脚 -->
      <div
        v-if="flowItems('pageFooter').length"
        class="sc-flow sc-footer"
        :style="flowBoxStyle('pageFooter')"
        @dragover.prevent
        @drop="onFieldDrop($event, 'pageFooter')"
      >
        <div
          v-for="(item, idx) in flowItems('pageFooter')"
          :key="'pf' + idx"
          class="sc-entry"
          :class="{ 'is-selected': isSelected('pageFooter', idx, 'entry') }"
          :style="entryStyle(item)"
          @click.stop="selectEntry('pageFooter', idx)"
        >
          {{ displayValue(item) }}
        </div>
      </div>
      <div
        v-else
        class="sc-drop-placeholder"
        @dragover.prevent
        @drop="onFieldDrop($event, 'pageFooter')"
      >
        拖入字段到页脚
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, onUnmounted, type CSSProperties } from 'vue'
import { printFieldLabel } from '@/utils/printFieldLabels'

export interface SectionSelected {
  section: string
  index: number
  kind: 'entry' | 'column'
}

const props = defineProps<{
  sections: any
  paperWidth: number
  paperHeight: number
  margin: { top: number; right: number; bottom: number; left: number }
  scale: number
  sampleData: Record<string, any>
  selected: SectionSelected | null
}>()

const emit = defineEmits<{
  (e: 'select', payload: SectionSelected | null): void
  (e: 'change'): void
  (e: 'field-drop', payload: { field: string; sourceSection: string; targetSection: string }): void
}>()

const PX_PER_MM = 3.75
const tableRef = ref<HTMLTableElement | null>(null)

const outerStyle = computed(() => ({
  width: `${props.paperWidth * PX_PER_MM * props.scale}px`,
  height: `${props.paperHeight * PX_PER_MM * props.scale}px`,
}))

const paperStyle = computed(() => {
  const m = props.margin
  return {
    width: `${props.paperWidth * PX_PER_MM}px`,
    height: `${props.paperHeight * PX_PER_MM}px`,
    padding: `${m.top * PX_PER_MM}px ${m.right * PX_PER_MM}px ${m.bottom * PX_PER_MM}px ${m.left * PX_PER_MM}px`,
    transform: `scale(${props.scale})`,
    transformOrigin: 'top left',
  }
})

function sectionOf(key: string): any {
  return props.sections?.[key] || {}
}

function flowItems(key: string): any[] {
  return sectionOf(key)?.items || []
}

function gridItems(key: string): any[] {
  return sectionOf(key)?.items || []
}

const itemsSection = computed(() => sectionOf('items'))
/** 明细表「显示边框」开关；引擎默认 true（只有显式 false 才不画） */
const itemsBordered = computed(() => itemsSection.value?.border !== false)
const columns = computed<any[]>(() => itemsSection.value?.columns || [])
const showTotal = computed(() => itemsSection.value?.showTotal !== false)
const totalLabel = computed(() => itemsSection.value?.totalLabel || '合计')

/** 画布按「每页行数」展示，用户能直接看到 8 行是什么效果；未设置时给 3 行 */
const previewRowLimit = computed(() => {
  const n = Number(itemsSection.value?.rowsPerPage)
  return Number.isFinite(n) && n > 0 ? Math.max(1, Math.min(n, 20)) : 3
})

const sampleRows = computed<Record<string, any>[]>(() => {
  const field = itemsSection.value?.field || 'items'
  const raw = props.sampleData?.[field]
  if (Array.isArray(raw) && raw.length) return raw.slice(0, previewRowLimit.value)
  return []
})

const previewRows = computed<Record<string, any>[]>(() => {
  if (sampleRows.value.length) return sampleRows.value
  // 没有样例数据也要看得出表格结构
  return Array.from({ length: previewRowLimit.value }, (_, i) => {
    const row: Record<string, any> = {}
    for (const col of columns.value) {
      if (col.field) row[col.field] = `${col.header || col.field}${i + 1}`
    }
    return row
  })
})

const itemsTableStyle = computed(() => ({
  fontSize: normalizeFontSize(itemsSection.value?.fontSize),
}))

const cellStyle = computed(() => ({
  padding: String(itemsSection.value?.cellPadding || '2px 4px'),
}))

function cellStyleFor(col: any): CSSProperties {
  const rowHeight = Number(itemsSection.value?.rowHeight)
  return {
    ...cellStyle.value,
    height: Number.isFinite(rowHeight) && rowHeight > 0 ? `${rowHeight * PX_PER_MM}px` : undefined,
    // 列对齐/字号在设计器里要立刻可见；否则属性面板改了，纸面没变化
    textAlign: (col?.align || 'center') as CSSProperties['textAlign'],
    fontSize: col?.style?.fontSize,
    fontWeight: col?.style?.fontWeight,
    color: col?.style?.color,
    whiteSpace: (col?.nowrap ? 'nowrap' : 'normal') as CSSProperties['whiteSpace'],
    wordBreak: (col?.nowrap ? 'normal' : 'break-all') as CSSProperties['wordBreak'],
  }
}

function normalizeFontSize(value: any): string {
  if (value === undefined || value === null || value === '') return '12px'
  return /^\d+(\.\d+)?$/.test(String(value)) ? `${value}px` : String(value)
}

function isGridBordered(key: string): boolean {
  return sectionOf(key)?.border === true
}

function gridStyle(key: string) {
  const cols = Math.max(1, Number(sectionOf(key)?.columns) || 12)
  return { gridTemplateColumns: `repeat(${cols}, minmax(0, 1fr))` }
}

function flowBoxStyle(key: string) {
  const height = Number(sectionOf(key)?.height)
  return Number.isFinite(height) && height > 0
    ? { minHeight: `${height * PX_PER_MM}px` }
    : {}
}

function entryStyle(item: any) {
  const style = item?.style || {}
  return {
    fontSize: style.fontSize,
    fontWeight: style.fontWeight,
    textAlign: style.textAlign,
    // 栅格单元是 flex 容器，text-align 不生效；按对齐方式补 justify-content
    justifyContent: style.textAlign === 'center'
      ? 'center'
      : style.textAlign === 'right' ? 'flex-end' : 'flex-start',
    color: style.color,
    lineHeight: style.lineHeight,
  }
}

/** 从字段勾选面板拖入纸面：按目标区添加到页头/单据信息/明细/合计/页脚 */
function onFieldDrop(event: DragEvent, targetSection: string) {
  event.preventDefault()
  const raw = event.dataTransfer?.getData('text/plain') || ''
  if (!raw) return
  let parsed: any = {}
  try {
    parsed = JSON.parse(raw)
  } catch {
    parsed = { field: raw }
  }
  if (!parsed?.field) return
  emit('field-drop', {
    field: String(parsed.field),
    sourceSection: String(parsed.sourceSection || ''),
    targetSection,
  })
}

function displayValue(item: any): string {
  const type = item?.type || 'label'
  if (type === 'label') return item?.content || ''
  if (type === 'pageNumber') {
    return String(item?.format || '第{0}页 / 共{1}页').replace('{0}', '1').replace('{1}', '1')
  }
  if (type === 'barcode') return '[条码]'
  if (type === 'qrcode') return '[二维码]'
  if (type === 'image') return '[图片]'
  const field = item?.field
  if (!field) return '[字段]'
  const value = props.sampleData?.[field]
  return value === undefined || value === null || value === ''
    ? `[${printFieldLabel(field)}]`
    : formatValue(value, item)
}

function formatValue(value: any, item: any): string {
  const cfg = item?.formatConfig
  if (!cfg) return String(value)
  if (cfg.type === 'expression') {
    // 设计器不做 SpEL 求值；常量表达式直接显示，其余用 ƒ 标示，真实结果看「预览」
    const expr = String(cfg.expression || '').trim()
    return /^-?\d+(\.\d+)?$/.test(expr) ? expr : 'ƒ'
  }
  if (cfg.type === 'date') return String(value)
  if (cfg.type === 'number') {
    const n = Number(value)
    if (!Number.isFinite(n)) return String(value)
    return n.toLocaleString('zh-CN', {
      minimumFractionDigits: Number(cfg.decimals) || 0,
      maximumFractionDigits: Number(cfg.decimals) || 0,
    })
  }
  if (cfg.type === 'rmbUpper') return '（金额大写）'
  return String(value)
}

function cellText(col: any, row: Record<string, any>): string {
  const field = col?.field
  const value = field ? row?.[field] : undefined
  // 函数列即使没有绑定字段也要显示；常量表达式（如 0）直接预览
  if (col?.formatConfig?.type === 'expression') return formatValue(value, col)
  if (!field) return ''
  if (value === undefined || value === null || value === '') return `[${field}]`
  return formatValue(value, col)
}

function sumOf(field: string): number {
  return sampleRows.value.reduce((sum, row) => {
    const n = Number(row?.[field])
    return Number.isFinite(n) ? sum + n : sum
  }, 0)
}

function totalText(col: any, idx: number): string {
  if (col?.formatConfig?.type === 'expression') {
    const expr = String(col.formatConfig.expression || '').trim()
    if (/^-?\d+(\.\d+)?$/.test(expr)) return expr
    return col?.agg === 'sum' ? 'ƒ(合计)' : 'ƒ'
  }
  if (col?.agg === 'sum' && col?.field) {
    return sumOf(col.field).toLocaleString('zh-CN', {
      minimumFractionDigits: Number(col.digits) || 2,
      maximumFractionDigits: Number(col.digits) || 2,
    })
  }
  return idx === 0 ? totalLabel.value : ''
}

function colStyle(col: any) {
  const width = String(col?.width ?? '').trim()
  if (!width || width === 'auto') return {}
  return { width: /^\d+(\.\d+)?$/.test(width) ? `${width}px` : width }
}

function isSelected(section: string, index: number, kind: 'entry' | 'column'): boolean {
  const s = props.selected
  return !!s && s.section === section && s.index === index && s.kind === kind
}

function selectEntry(section: string, index: number) {
  emit('select', { section, index, kind: 'entry' })
}

function selectColumn(index: number) {
  emit('select', { section: 'items', index, kind: 'column' })
}

// ── 列宽拖拽：直接拖表头右侧边界，右邻列联动，保持总宽 ──
const resizing = ref<{
  idx: number
  startX: number
  startWidths: number[]
  total: number
} | null>(null)

function startResize(idx: number, event: MouseEvent) {
  const table = tableRef.value
  if (!table) return
  const ths = Array.from(table.querySelectorAll('thead th')) as HTMLElement[]
  const widths = ths.map(th => th.getBoundingClientRect().width / props.scale)
  emit('change') // 拖动前记一次撤销点
  resizing.value = {
    idx,
    startX: event.clientX,
    startWidths: widths,
    total: widths.reduce((sum, w) => sum + w, 0) || 1,
  }
  window.addEventListener('mousemove', onResizeMove)
  window.addEventListener('mouseup', stopResize)
}

function onResizeMove(event: MouseEvent) {
  const state = resizing.value
  if (!state) return
  const cols = columns.value
  if (!cols[state.idx]) return

  const delta = (event.clientX - state.startX) / props.scale
  const min = 30
  const current = state.startWidths[state.idx] || 60
  let next = current

  if (state.idx + 1 < cols.length) {
    const rightStart = state.startWidths[state.idx + 1] || 60
    const pair = current + rightStart
    next = Math.min(pair - min, Math.max(min, current + delta))
    cols[state.idx + 1].width = `${Math.round(pair - next)}px`
  } else {
    next = Math.max(min, current + delta)
  }
  cols[state.idx].width = `${Math.round(next)}px`
}

function stopResize() {
  resizing.value = null
  window.removeEventListener('mousemove', onResizeMove)
  window.removeEventListener('mouseup', stopResize)
  // 撤销点在拖动开始时已经记录，结束时不再重复入栈
}

onUnmounted(stopResize)
</script>

<style scoped>
.section-canvas-outer {
  position: relative;
  flex-shrink: 0;
}

.section-paper {
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--surface);
  box-shadow: 0 2px 8px rgb(0 0 0 / 15%);
}

.sc-flow {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.sc-footer {
  margin-top: auto;
}

.sc-entry {
  padding: 1px 4px;
  white-space: pre-wrap;
  border: 1px dashed transparent;
  cursor: pointer;
}

.sc-entry:hover,
.sc-grid-cell:hover,
.sc-items th:hover,
.sc-items td:hover {
  outline: 1px dashed #c2d3ff;
  outline-offset: -1px;
}

.sc-entry.is-selected,
.sc-grid-cell.is-selected,
.sc-items th.is-selected {
  outline: 2px dashed #2f6bff;
  outline-offset: -1px;
}

.sc-items td.is-selected-cell {
  background: #eef3ff;
}

.sc-grid {
  display: grid;
  gap: 2px 10px;
  margin-top: 4px;
}

.sc-grid.bordered {
  border-top: 1px solid #333;
  border-left: 1px solid #333;
}

.sc-grid.bordered .sc-grid-cell {
  border-right: 1px solid #333;
  border-bottom: 1px solid #333;
}

.sc-grid-cell {
  display: flex;
  align-items: baseline;
  gap: 2px;
  min-width: 0;
  padding: 2px 4px;
  overflow: hidden;
  font-size: 12px;
  line-height: 1.5;
  word-break: break-word;
  /* 非打印的辅助框线：浅色虚线，和真正会打印的 #333 实线区分开 */
  border: 1px dashed #e6edf6;
  cursor: pointer;
}

.sc-label {
  flex: 0 0 auto;
  color: #555;
  text-align: right;
  white-space: nowrap;
}

.sc-value {
  flex: 1;
  min-width: 0;
  color: #111;
}

.sc-items-wrap {
  margin-top: 6px;
}

.sc-items {
  width: 100%;
  border-collapse: collapse;
  table-layout: fixed;
}

.sc-items th,
.sc-items td {
  overflow: hidden;
  text-align: center;
  /* 未开「显示边框」时只是设计辅助线，不打印；开时才是 #333 实线 */
  border: 1px dashed #dce5f0;
}

.sc-items.is-bordered th,
.sc-items.is-bordered td {
  border: 1px solid #333;
}

.sc-items th {
  position: relative;
  overflow: hidden;
  font-weight: 700;
  white-space: nowrap;
  text-overflow: ellipsis;
  background: #f2f2f2;
  cursor: pointer;
}

.sc-items tfoot td {
  background: #fafafa;
}

.fn-col-mark {
  display: inline-block;
  margin-left: 2px;
  padding: 0 2px;
  border-radius: 2px;
  background: #eef2ff;
  color: #4f46e5;
  font-size: 10px;
  line-height: 1.2;
}

.sc-col-handle {
  position: absolute;
  top: 0;
  right: 0;
  z-index: 3;
  width: 7px;
  height: 100%;
  cursor: col-resize;
}

.sc-col-handle:hover {
  background: rgb(47 107 255 / 25%);
}

.sc-drop-placeholder {
  margin: 4px 0;
  padding: 6px;
  border: 1px dashed var(--border-strong);
  border-radius: 3px;
  color: var(--text-4);
  font-size: 11px;
  text-align: center;
}

.sc-drag-tip {
  margin-top: 4px;
  font-size: 11px;
  color: var(--text-4);
}

.sc-summary {
  margin-top: 8px;
}
</style>
