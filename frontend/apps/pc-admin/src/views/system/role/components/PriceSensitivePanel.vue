<template>
  <div class="price-panel">
    <a-alert
      type="info"
      show-icon
      class="price-panel__intro"
    >
      <template #message>
        <div class="price-panel__intro-title">
          价格与敏感信息：这些开关决定「这个岗位能看到多少钱、能不能改钱」
        </div>
        <div class="price-panel__intro-body">
          它们本来分散在「资料 / 销售 / 采购 / 财务 / 设置」各自的功能矩阵里，
          这里按业务名称聚到一处。<b>勾选效果与在功能矩阵里勾选完全一致</b>（同一批权限码），
          只是换了个业务管理员找得到的入口。
        </div>
      </template>
    </a-alert>

    <!-- 预设登记了、但当前权限数据里没有的码（已被清理迁移软删 / 已经下线）：
         必须报出来，否则管理员会以为「本来就没这项能力」 -->
    <a-alert
      v-if="missingCodes.length"
      type="warning"
      show-icon
      class="price-panel__missing"
      :message="`预设中有 ${missingCodes.length} 项在当前权限数据里不存在，已跳过：${missingCodes.join('、')}`"
      description="这些权限码可能已被清理迁移软删。若确认还需要该能力，请先在权限表里补码。"
    />

    <a-card
      v-for="g in resolvedGroups"
      :key="g.key"
      size="small"
      class="price-panel__group"
    >
      <template #title>
        <span class="price-panel__group-title">{{ g.label }}</span>
        <span class="price-panel__group-hint">{{ g.hint }}</span>
      </template>
      <template #extra>
        <a-checkbox
          :checked="g.allChecked"
          :indeterminate="g.indeterminate"
          @change="(e: any) => emit('toggle', { ids: g.rows.map(r => r.id), checked: !!e.target.checked })"
        >
          本组全选
        </a-checkbox>
      </template>

      <ul class="price-panel__list">
        <li
          v-for="r in g.rows"
          :key="r.code"
          class="price-panel__row"
        >
          <div class="price-panel__row-main">
            <a-checkbox
              :checked="r.checked"
              @change="(e: any) => emit('toggle', { ids: [r.id], checked: !!e.target.checked })"
            >
              <span class="price-panel__row-label">{{ r.label }}</span>
            </a-checkbox>
            <!-- 该权限码没有任何后端接口 / 前端按钮消费方：勾了不会控制任何功能 -->
            <a-tag
              v-if="r.ineffective"
              class="price-panel__stale"
              title="该权限码没有任何后端接口或前端按钮使用，勾选不会控制任何功能（可能是尚未接线的新功能）"
            >
              未生效
            </a-tag>
          </div>
          <div class="price-panel__row-sub">
            <span class="price-panel__row-hint">{{ r.hint }}</span>
            <span class="price-panel__row-meta">
              {{ r.code }}<template v-if="r.moduleLabel"> · 原属{{ r.moduleLabel }}</template>
            </span>
          </div>
        </li>
      </ul>
    </a-card>
  </div>
</template>

<script setup lang="ts">
/**
 * 「价格与敏感信息」面板：单列开关式的敏感权限清单。
 *
 * 为什么是**单列**而不是功能矩阵那样的 7 列：ql361 的「价格权限 / 特殊权限」两类
 * 就是只有一列「允许」—— 查看/打印/增加/删除/修改/导出 这 6 列表达不了
 * 「成本价查看」「单据红冲」这类语义，硬塞进去只会让管理员看不懂（我方原来是
 * 兜底塞进「允许」列，业务名被技术前缀盖住）。
 *
 * 本组件**只负责展示与勾选**：不取数、不保存。数据与保存都留在 permission.vue，
 * 与功能矩阵共用同一个 `permCheckedIds`，因此不存在「两处勾选不同步」的可能。
 */
import { computed } from 'vue'
import { PRICE_SENSITIVE_GROUPS } from '../permissionPresets'

const props = defineProps<{
  /** 全量权限池（来自 permission.vue 的 permPool） */
  pool: Array<{ id: string; code: string; name: string; moduleCode: string }>
  /** 当前已勾选的权限 id 集合（字符串，规避雪花 ID 精度丢失） */
  checkedIds: string[]
  /** 无消费方的权限码（来自 GET /permission/effectivity） */
  ineffectiveCodes: string[]
  /** module_code → 中文模块名，用于显示「原属哪个模块」 */
  moduleLabels: Record<string, string>
}>()

const emit = defineEmits<{
  (e: 'toggle', payload: { ids: string[]; checked: boolean }): void
}>()

/** code → 权限池条目（同一个码可能同时存在于 tenant 0 与租户自身，取第一条即可） */
const poolByCode = computed(() => {
  const map = new Map<string, { id: string; code: string; name: string; moduleCode: string }>()
  for (const p of props.pool) {
    if (p.code && !map.has(p.code)) map.set(p.code, p)
  }
  return map
})

const checkedIdSet = computed(() => new Set(props.checkedIds))
const ineffectiveSet = computed(() => new Set(props.ineffectiveCodes))

/** 预设里登记、但权限池里查不到的码 */
const missingCodes = computed(() =>
  PRICE_SENSITIVE_GROUPS
    .flatMap(g => g.items.map(i => i.code))
    .filter(code => !poolByCode.value.has(code)),
)

/**
 * 预设 + 权限池 + 勾选态 → 可渲染的分组。
 *
 * 查不到 id 的条目**整行丢掉**（不能渲染一个勾了也提交不上去的空行）。
 */
const resolvedGroups = computed(() => PRICE_SENSITIVE_GROUPS.map(g => {
  const rows = g.items
    .map(item => {
      const hit = poolByCode.value.get(item.code)
      if (!hit) return null
      return {
        id: hit.id,
        code: item.code,
        label: item.label,
        hint: item.hint,
        moduleLabel: props.moduleLabels[hit.moduleCode] || hit.moduleCode || '',
        checked: checkedIdSet.value.has(hit.id),
        ineffective: ineffectiveSet.value.has(item.code),
      }
    })
    .filter((r): r is NonNullable<typeof r> => r !== null)
  const hitCount = rows.filter(r => r.checked).length
  return {
    key: g.key,
    label: g.label,
    hint: g.hint,
    rows,
    allChecked: rows.length > 0 && hitCount === rows.length,
    indeterminate: hitCount > 0 && hitCount < rows.length,
  }
}).filter(g => g.rows.length > 0))
</script>

<style scoped>
.price-panel__intro {
  margin-bottom: 12px;
}

.price-panel__intro-title {
  font-weight: 600;
}

.price-panel__intro-body {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.7;
  color: rgba(0, 0, 0, 0.65);
}

.price-panel__missing {
  margin-bottom: 12px;
}

.price-panel__group {
  margin-bottom: 12px;
}

.price-panel__group-title {
  font-weight: 600;
}

.price-panel__group-hint {
  margin-left: 8px;
  font-size: 12px;
  font-weight: 400;
  color: rgba(0, 0, 0, 0.45);
}

.price-panel__list {
  margin: 0;
  padding: 0;
  list-style: none;
}

.price-panel__row {
  padding: 8px 0;
  border-bottom: 1px solid var(--border-subtle, #eef2f7);
}

.price-panel__row:last-child {
  border-bottom: none;
}

.price-panel__row-main {
  display: flex;
  gap: 8px;
  align-items: center;
}

.price-panel__row-label {
  font-weight: 500;
}

.price-panel__stale {
  color: rgba(0, 0, 0, 0.45);
  background: var(--surface-sunken, #f5f7fb);
  border-color: var(--border-default, #e2e8f0);
}

.price-panel__row-sub {
  display: flex;
  gap: 12px;
  align-items: baseline;
  margin: 2px 0 0 24px;
  font-size: 12px;
  color: rgba(0, 0, 0, 0.45);
}

.price-panel__row-hint {
  flex: 0 1 auto;
}

.price-panel__row-meta {
  flex: 0 0 auto;
  margin-left: auto;
  color: rgba(0, 0, 0, 0.35);
}
</style>
