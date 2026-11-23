<template>
  <a-modal
    :open="open"
    :title="title"
    :width="width"
    :footer="null"
    :destroy-on-close="true"
    @cancel="handleClose"
  >
    <div class="master-select-toolbar">
      <a-input-search
        v-model:value="keyword"
        :placeholder="searchPlaceholder"
        allow-clear
        size="small"
        style="width: 260px"
      />
      <a-button size="small" :disabled="!selectedRecord" type="primary" @click="handleConfirm">
        确定
      </a-button>
    </div>
    <ArVxeTable
      :columns="columns"
      :data-source="filteredData"
      :loading="loading"
      :pagination="{ pageSize: 10, showSizeChanger: false, size: 'small' }"
      :row-key="rowKey"
      size="small"
      :row-class-name="rowClassName"
      :scroll="{ x: 'max-content', y: 320  }"
      @cell-click="handleCellClick"
      @cell-dblclick="handleCellDblClick"
    />
  </a-modal>
</template>

<script setup lang="ts">
import ArVxeTable from '@/components/ArVxeTable/index.vue'
/**
 * MasterSelectModal — 通用主数据选择弹窗
 *
 * 用于表单字段的「快速查询」按钮（+Q / Q）：在弹窗中按关键字过滤主数据列表，
 * 选中后回填到表单字段。各业务页复用同一组件，避免每个页面各写一套选择弹窗。
 */
import { ref, computed, watch } from 'vue'

const props = withDefaults(defineProps<{
  open: boolean
  title?: string
  /** 表格列（a-table 列定义） */
  columns: any[]
  /** 候选数据源 */
  dataSource: any[]
  /** 加载中 */
  loading?: boolean
  /** 唯一键字段名 */
  rowKey?: string
  /** 搜索框占位提示 */
  searchPlaceholder?: string
  /** 参与关键字过滤的字段名（默认 name / code / customerName / warehouseName） */
  keywordFields?: string[]
  /** 弹窗宽度 */
  width?: number
}>(), {
  title: '选择',
  loading: false,
  rowKey: 'id',
  searchPlaceholder: '请输入关键字过滤',
  keywordFields: () => ['name', 'code', 'customerName', 'warehouseName', 'contactName'],
  width: 760,
})

const emit = defineEmits<{
  'update:open': [value: boolean]
  'select': [record: any]
}>()

const keyword = ref('')
const selectedRecord = ref<any>(null)

// 弹窗重新打开时清空上一次的搜索与选中
watch(() => props.open, (val) => {
  if (val) {
    keyword.value = ''
    selectedRecord.value = null
  }
})

const filteredData = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return props.dataSource
  return props.dataSource.filter((row: any) =>
    props.keywordFields.some(f => String(row?.[f] ?? '').toLowerCase().includes(kw))
  )
})

/**
 * 单击选中 / 双击选中并确认。
 * 原先通过 a-table 的 `custom-row` 返回 { onClick, onDblclick } 实现；兼容层不支持 customRow（会回退 a-table），
 * 改为 vxe 原生单元格事件：参数 { row, rowIndex, ... }，row 是兼容层代理行，原始 record 挂在 `__ar_row__`。
 */
function pickRecord(row: any) {
  const record = row?.__ar_row__ ?? row
  if (record) selectedRecord.value = record
  return record
}

function handleCellClick({ row }: { row: any }) {
  pickRecord(row)
}

function handleCellDblClick({ row }: { row: any }) {
  if (!pickRecord(row)) return
  handleConfirm()
}

function rowClassName(record: any) {
  return selectedRecord.value && record?.[props.rowKey] === selectedRecord.value?.[props.rowKey]
    ? 'master-select-row-active'
    : ''
}

function handleConfirm() {
  if (!selectedRecord.value) return
  emit('select', selectedRecord.value)
  handleClose()
}

function handleClose() {
  emit('update:open', false)
}
</script>

<style scoped>
.master-select-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
}
:deep(.master-select-row-active) > td {
  background-color: var(--brand-50) !important;
}
/* 行可点击选中：光标提示（原 customRow 里的 style.cursor 改由样式承担，vxe/scoped 均生效） */
:deep(.vxe-body--row) {
  cursor: pointer;
}
</style>
