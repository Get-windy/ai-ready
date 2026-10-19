<template>
  <!--
    会计科目选择（对话框）

    对标 ql361 的 `accountlistEditor`：明细里点「费用编号 / 费用名称」（或点「付款账户」）
    弹出的是**同一个**「会计科目选择」对话框，标题固定为「会计科目选择」，里面是科目树 + 搜索，
    由调用方给出过滤范围：
      · `subjectType` 科目类型（5 = 损益类，与「费用类型 / 其他收入」页同口径）
      · `direction`   余额方向（1 = 借方费用类 / -1 = 贷方收入类）
      · `underCodes`  只允许某几个科目**及其下级**（ql361 的 `underpnode`
                      `'0000100001,0000100002'` → 我们的「1001 库存现金 / 1002 银行存款」）

    数据源：`GET /erp/finance/subject/tree`（AccountSubjectQuery 支持
    subjectType / direction / keyword / hierarchical）。
  -->
  <a-modal
    :open="open"
    :title="title || '会计科目选择'"
    :width="720"
    :footer="null"
    :mask-closable="true"
    @cancel="close"
  >
    <div class="subject-picker">
      <div class="picker-toolbar">
        <a-input
          v-model:value="keyword"
          placeholder="输入科目编码 / 名称 / 助记码搜索"
          allow-clear
        >
          <template #prefix>
            <SearchOutlined />
          </template>
        </a-input>
        <span class="picker-hint">{{ hintText }}</span>
      </div>

      <a-spin :spinning="loading">
        <div class="picker-tree">
          <a-tree
            v-if="filteredTree.length"
            v-model:expanded-keys="expandedKeys"
            :tree-data="filteredTree"
            :field-names="treeFieldNames"
            :selected-keys="[]"
            block-node
            @select="onSelect"
          >
            <template #title="{ subjectCode, subjectName, isLeaf, disabled }">
              <span :class="{ 'is-leaf': isLeaf, 'is-parent': !isLeaf, 'is-disabled': disabled }">
                <span class="subject-code">{{ subjectCode }}</span>
                <span class="subject-name">{{ subjectName }}</span>
                <a-tag
                  v-if="!isLeaf"
                  class="parent-tag"
                  color="default"
                >
                  汇总
                </a-tag>
              </span>
            </template>
          </a-tree>
          <a-empty
            v-else
            :description="loading ? '加载中…' : '没有符合条件的科目'"
          />
        </div>
      </a-spin>
    </div>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { message } from 'ant-design-vue'
import { SearchOutlined } from '@ant-design/icons-vue'
import { accountSubjectApi } from '@/api/finance'

/** 选中的科目（对外只暴露落库需要的几个字段） */
export interface PickedSubject {
  id?: number
  subjectCode: string
  subjectName: string
  fullName?: string
}

const props = withDefaults(defineProps<{
  open: boolean
  title?: string
  /** 科目类型：5 = 损益类（费用 / 收入类科目都在这一档） */
  subjectType?: number
  /** 余额方向：1 = 借方（费用、付款账户的方向与之相反）／ -1 = 贷方 */
  direction?: number
  /** 只允许这些科目**及其下级**（编码前缀，如 ['1001','1002']） */
  underCodes?: string[]
  /** 是否只允许选叶子科目（默认 true；非叶子只用于展开） */
  leafOnly?: boolean
}>(), {
  title: '会计科目选择',
  leafOnly: true,
})

const emit = defineEmits<{
  (e: 'update:open', v: boolean): void
  (e: 'select', subject: PickedSubject): void
}>()

const loading = ref(false)
const keyword = ref('')
const expandedKeys = ref<string[]>([])
const rawTree = ref<any[]>([])

const treeFieldNames = { title: 'subjectName', key: 'subjectCode', children: 'children' }

const hintText = computed(() => {
  const parts: string[] = []
  if (props.underCodes?.length) parts.push(`范围：${props.underCodes.join(' / ')} 及下级`)
  if (props.direction === 1) parts.push('借方科目')
  else if (props.direction === -1) parts.push('贷方科目')
  return parts.join('　')
})

/** 按编码前缀判断是否在限定范围内（自身或以某个前缀开头） */
function inRange(code: string): boolean {
  if (!props.underCodes?.length) return true
  return props.underCodes.some(p => code === p || code.startsWith(p))
}

/**
 * 过滤：范围 → 关键词。**保留祖先节点**，否则子科目会因为父级被滤掉而消失。
 * 非叶子节点只要有一个后代命中就保留（树要能展开）。
 */
const filteredTree = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  const match = (node: any): boolean => {
    const code = String(node.subjectCode || '')
    const name = String(node.subjectName || '')
    const mnemonic = String(node.mnemonicCode || '')
    if (!kw) return true
    return code.toLowerCase().includes(kw)
      || name.toLowerCase().includes(kw)
      || mnemonic.toLowerCase().includes(kw)
  }
  const walk = (nodes: any[]): any[] => {
    const out: any[] = []
    for (const n of nodes) {
      const code = String(n.subjectCode || '')
      const children = walk(n.children || [])
      const selfOk = inRange(code) && match(n)
      // 自身命中（且不在限定范围外的祖先），或后代有命中
      if (children.length || (selfOk && inRange(code))) {
        out.push({ ...n, children })
      }
    }
    return out
  }
  return walk(rawTree.value)
})

async function loadTree(): Promise<void> {
  loading.value = true
  try {
    const res: any = await accountSubjectApi.getTree({
      subjectType: props.subjectType,
      direction: props.direction,
      hierarchical: true,
      includeDisabled: false,
    } as any)
    const list = Array.isArray(res) ? res : (res?.records || res?.data || [])
    rawTree.value = list || []
    // 默认展开前两层，省得用户一层层点
    const keys: string[] = []
    const collect = (nodes: any[], depth: number) => {
      for (const n of nodes) {
        if (depth < 2 && n.children?.length) keys.push(String(n.subjectCode))
        collect(n.children || [], depth + 1)
      }
    }
    collect(rawTree.value, 0)
    expandedKeys.value = keys
  } catch {
    rawTree.value = []
  } finally {
    loading.value = false
  }
}

function close() {
  emit('update:open', false)
}

function onSelect(_keys: any[], info: any) {
  const node = info?.node?.dataRef ?? info?.node
  const code = String(node?.subjectCode || '')
  const name = String(node?.subjectName || '')
  const isLeaf = node?.isLeaf !== false
  if (!code) return
  if (props.leafOnly && !isLeaf) {
    message.info('这是汇总科目，请选择它下面的明细科目')
    return
  }
  emit('select', {
    id: node?.id,
    subjectCode: code,
    subjectName: name,
    fullName: node?.fullName || name,
  })
  close()
}

watch(() => props.open, (v) => {
  if (v) {
    keyword.value = ''
    loadTree()
  }
})
</script>

<style scoped>
.subject-picker {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.picker-toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
}
.picker-hint {
  font-size: 12px;
  color: var(--text-3, #64748b);
  white-space: nowrap;
}
.picker-tree {
  height: 380px;
  overflow: auto;
  border: 1px solid var(--border-subtle, #eef2f7);
  border-radius: 4px;
  padding: 6px 8px;
}
.subject-code {
  color: var(--text-3, #64748b);
  margin-right: 8px;
  font-family: monospace;
}
.is-parent .subject-name {
  color: var(--text-2, #475569);
}
.parent-tag {
  margin-left: 8px;
  transform: scale(0.85);
}
</style>
