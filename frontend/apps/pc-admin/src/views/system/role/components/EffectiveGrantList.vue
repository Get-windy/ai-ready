<template>
  <div class="grant-list">
    <div class="grant-list__toolbar">
      <a-input
        v-model:value="keyword"
        size="small"
        allow-clear
        placeholder="过滤：名称 / 编码 / 说明"
        style="width: 220px"
      />
      <a-radio-group
        v-model:value="sourceFilter"
        size="small"
      >
        <a-radio-button value="all">
          全部 {{ grants.length }}
        </a-radio-button>
        <a-radio-button value="self">
          本角色 {{ selfCount }}
        </a-radio-button>
        <a-radio-button value="inherited">
          继承 {{ inheritedCount }}
        </a-radio-button>
      </a-radio-group>
      <a-button
        v-if="inheritedCount > 0"
        size="small"
        type="link"
        @click="sourceFilter = 'inherited'"
      >
        只看继承来的（{{ inheritedCount }} 条）
      </a-button>
      <span class="grant-list__count">显示 {{ filtered.length }} / {{ grants.length }} 条</span>
    </div>

    <ArVxeTable
      size="small"
      :columns="columns"
      :data-source="filtered"
      :pagination="PAGINATION"
      :row-key="rowKey"
      :scroll="{ x: 'max-content' }"
    >
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'source'">
          <a-tag
            v-if="isSelfSource(record)"
            color="green"
          >
            本角色
          </a-tag>
          <a-tag
            v-else
            color="geekblue"
          >
            {{ props.sourceMode === 'user' ? '来自' : '继承' }}：{{ record.sourceRoleName || record.sourceRoleId }}
          </a-tag>
          <a-tag
            v-if="record.inheritedIneffective"
            color="orange"
          >
            运行时未生效
          </a-tag>
        </template>
        <template v-else-if="column.key === 'level'">
          {{ levelLabel(record.level) }}
        </template>
        <template v-else-if="column.key === 'visible'">
          <a-tag :color="record.visible === 0 ? 'red' : 'default'">
            {{ record.visible === 0 ? '隐藏' : '可见' }}
          </a-tag>
        </template>
        <template v-else-if="column.key === 'ruleType'">
          {{ ruleTypeLabel(record.code) }}
        </template>
        <template v-else-if="column.key === 'maskType'">
          {{ maskTypeLabel(record.code) }}
        </template>
        <template v-else-if="column.key === 'extra'">
          <span :class="{ 'grant-list__muted': !record.extra }">
            {{ record.extra || '-' }}
          </span>
        </template>
        <template v-else>
          {{ cellText(record, column.dataIndex) }}
        </template>
      </template>
    </ArVxeTable>
  </div>
</template>

<script setup lang="ts">
import ArVxeTable from '@/components/ArVxeTable/index.vue'
/**
 * EffectiveGrantList - 「有效权限」清单表格（只读，逐条标注来源）
 *
 * <p>被 `views/system/role/effective.vue` 用于五个维度（功能权限 / 菜单 / 单据类型 /
 * 数据范围 / 字段权限）。五个维度的列不同，但「过滤 + 来源标注」这套交互完全相同，
 * 故按 `variant` 切换列定义，避免页面里把同一张表抄五遍。</p>
 *
 * <p>来源标注有两种口径：`sourceMode = 'role'`（看某个角色：无 sourceRoleId 即「本角色」，
 * 否则是「继承：X」）与 `sourceMode = 'user'`（看某个用户：统一显示「来自 X」）。</p>
 */
import { computed, ref } from 'vue'
import type { EffectiveGrant } from '@/api/role'
import { PERMISSION_LEVEL_OPTIONS } from '@/api/roleBillType'
import { RULE_TYPE_OPTIONS } from '@/api/dataScope'
import { MASK_TYPE_OPTIONS } from '@/api/fieldPermission'

defineOptions({ name: 'EffectiveGrantList' })

const props = withDefaults(
  defineProps<{
    grants: EffectiveGrant[]
    /** 维度：决定列定义 */
    variant: 'permission' | 'menu' | 'billType' | 'dataScope' | 'field'
    /** 来源标注口径：'role' = 本角色/继承，'user' = 来自某角色 */
    sourceMode?: 'role' | 'user'
  }>(),
  { sourceMode: 'role' },
)

const LEVEL_OPTIONS = PERMISSION_LEVEL_OPTIONS
const RULE_TYPE_LABELS = RULE_TYPE_OPTIONS
const MASK_TYPE_LABELS = MASK_TYPE_OPTIONS

const PAGINATION = { pageSize: 10, size: 'small' as const, showSizeChanger: false, showTotal: (t: number) => `共 ${t} 条` }

const keyword = ref('')
const sourceFilter = ref<'all' | 'self' | 'inherited'>('all')

function isSelfSource(record: EffectiveGrant) {
  return !record.sourceRoleId
}

/** 继承判定：有来源角色即算继承（在用户视图里「来自某角色」同样计入，便于核对聚合口径） */
const selfCount = computed(() => props.grants.filter(isSelfSource).length)
const inheritedCount = computed(() => props.grants.length - selfCount.value)

const filtered = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return props.grants.filter((g) => {
    if (sourceFilter.value === 'self' && !isSelfSource(g)) return false
    if (sourceFilter.value === 'inherited' && isSelfSource(g)) return false
    if (!kw) return true
    return [g.name, g.code, g.extra, g.moduleCode, g.sourceRoleName]
      .some(v => String(v ?? '').toLowerCase().includes(kw))
  })
})

const columns = computed(() => {
  switch (props.variant) {
    case 'menu':
      return [
        { title: '菜单名', dataIndex: 'name', key: 'name', width: 220 },
        { title: '菜单编码', dataIndex: 'code', key: 'code', width: 180 },
        { title: '说明', dataIndex: 'extra', key: 'extra' },
        { title: '来源', dataIndex: 'source', key: 'source', width: 210 },
      ]
    case 'billType':
      return [
        { title: '单据类型', dataIndex: 'name', key: 'name', width: 200 },
        { title: '编码', dataIndex: 'code', key: 'code', width: 100 },
        { title: '授权级别', dataIndex: 'level', key: 'level', width: 120 },
        { title: '来源', dataIndex: 'source', key: 'source', width: 210 },
      ]
    case 'dataScope':
      return [
        { title: '目标对象', dataIndex: 'name', key: 'name', width: 220 },
        { title: '规则', dataIndex: 'code', key: 'ruleType', width: 140 },
        { title: '条件', dataIndex: 'extra', key: 'extra' },
        { title: '来源', dataIndex: 'source', key: 'source', width: 210 },
      ]
    case 'field':
      return [
        { title: '字段', dataIndex: 'name', key: 'name', width: 200 },
        { title: '所属表', dataIndex: 'extra', key: 'extra', width: 200 },
        { title: '可见性', dataIndex: 'visible', key: 'visible', width: 110 },
        { title: '打码', dataIndex: 'code', key: 'maskType', width: 140 },
        { title: '来源', dataIndex: 'source', key: 'source', width: 210 },
      ]
    default:
      return [
        { title: '权限名', dataIndex: 'name', key: 'name', width: 220 },
        { title: '权限码', dataIndex: 'code', key: 'code', width: 260 },
        { title: '所属模块', dataIndex: 'moduleCode', key: 'moduleCode', width: 140 },
        { title: '来源', dataIndex: 'source', key: 'source', width: 210 },
      ]
  }
})

function rowKey(record: EffectiveGrant) {
  return `${record.id ?? ''}::${record.code ?? ''}`
}

/** 模板里一律走下面这几个取值函数：模板表达式不做 TS 断言，避免类型/运行期口径不一致 */
function levelLabel(level?: number) {
  if (level === undefined || level === null) return '-'
  // 级别/规则类型/打码方式的中文名一律复用各自的选项表，避免此处再抄一份口径
  return LEVEL_OPTIONS.find(o => o.value === level)?.label ?? String(level)
}

function ruleTypeLabel(code?: string) {
  if (!code) return '-'
  return RULE_TYPE_LABELS.find(o => o.value === code)?.label ?? code
}

function maskTypeLabel(code?: string) {
  if (!code) return '-'
  return MASK_TYPE_LABELS.find(o => o.value === code)?.label ?? code
}

/** key 取 antd 列的 dataIndex（string | number | 数组），此处统一转字符串 */
function cellText(record: EffectiveGrant, key?: unknown) {
  const value = key != null ? (record as unknown as Record<string, unknown>)[String(key)] : undefined
  return value === undefined || value === null || value === '' ? '-' : String(value)
}
</script>

<style scoped>
.grant-list__toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 8px;
  flex-wrap: wrap;
}

.grant-list__count {
  margin-left: auto;
  font-size: 12px;
  color: var(--text-3);
}

.grant-list__muted {
  color: var(--text-4);
}
</style>
