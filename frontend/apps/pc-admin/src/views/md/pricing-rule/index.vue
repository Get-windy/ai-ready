<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <!--
        价格规则（资料 → 商品管理 → 价格规则，后端 /api/erp/pricing/rules，D1-B1 结构化定价规则引擎）
        · 容器沿用资料模块口径：CategoryListLayout + BillDetailTable + StandardPagination
        · 工具栏：新增价格规则 ｜ 取价预览 + 刷新
        · 列表：业务类型 / 适用范围 / 条件 / 动作 / 优先级 / 生效期 / 启停
        · 编辑抽屉：适用范围（多行 OR）+ 条件行（多行 AND）+ 动作 + 优先级 + 生效期，表单式、不见裸表达式
        · 保存前后端会做冲突/重叠预检（warning 不阻断），前端用弹窗明确展示
      -->
      <CategoryListLayout :show-category-panel="false">
        <!-- ═══ 工具栏左侧：新增价格规则 ═══ -->
        <template #toolbar-left>
          <a-button
            v-permission="'pricing:rule:create'"
            type="primary"
            class="btn-add"
            @click="openCreate"
          >
            <PlusOutlined /> 新增价格规则
          </a-button>
        </template>

        <!-- ═══ 工具栏右侧：取价预览 + 刷新 ═══ -->
        <template #toolbar-right>
          <a-space :size="8">
            <a-button
              v-permission="'pricing:rule:list'"
              size="small"
              @click="openPreview"
            >
              <SearchOutlined /> 取价预览
            </a-button>
            <a-button
              size="small"
              :loading="loading"
              @click="fetchData"
            >
              <ReloadOutlined /> 刷新
            </a-button>
          </a-space>
        </template>

        <!-- ═══ 查询区（横向 flex，与银行账户/币种页一致） ═══ -->
        <template #search-fields>
          <div class="search-row">
            <span class="search-label">筛选条件</span>
            <a-input
              v-model:value="searchForm.keyword"
              placeholder="请输入规则编码/名称"
              size="small"
              style="width: 220px"
              allow-clear
              @press-enter="handleSearch"
            />
            <a-select
              v-model:value="searchForm.bizType"
              :options="BIZ_TYPE_OPTIONS"
              placeholder="业务类型"
              size="small"
              style="width: 120px"
              allow-clear
            />
            <a-select
              v-model:value="searchForm.status"
              :options="STATUS_OPTIONS"
              placeholder="状态"
              size="small"
              style="width: 100px"
              allow-clear
            />
            <a-button
              type="primary"
              size="small"
              class="btn-search"
              @click="handleSearch"
            >
              查询
            </a-button>
          </div>
        </template>

        <!-- ═══ 数据表格 ═══ -->
        <template #table>
          <BillDetailTable
            :columns="columns"
            :data-source="rows"
            :loading="loading"
            :view-mode="true"
            :storage-key="storageKey"
            :global-config-key="`${storageKey}-global`"
          >
            <!-- 业务类型 -->
            <template #bizTypeCell="{ record }">
              <a-tag
                v-if="!record.__ghost"
                color="blue"
              >
                {{ BIZ_TYPE_MAP[record.bizType] || record.bizType || '-' }}
              </a-tag>
            </template>

            <!-- 适用范围（OR 语义摘要） -->
            <template #scopeCell="{ record }">
              <span v-if="!record.__ghost">{{ record.scopeText || '通用' }}</span>
            </template>

            <!-- 条件（AND 语义摘要） -->
            <template #conditionCell="{ record }">
              <span v-if="!record.__ghost">{{ record.conditionText || '无条件' }}</span>
            </template>

            <!-- 动作 -->
            <template #ruleActionCell="{ record }">
              <span v-if="!record.__ghost">{{ actionText(record) }}</span>
            </template>

            <!-- 生效期 -->
            <template #effectiveCell="{ record }">
              <span v-if="!record.__ghost">{{ effectiveText(record) }}</span>
            </template>

            <!-- 状态 -->
            <template #statusCell="{ record }">
              <a-tag
                v-if="!record.__ghost"
                :color="record.status === 1 ? 'green' : 'default'"
              >
                {{ record.status === 1 ? '启用' : '停用' }}
              </a-tag>
            </template>

            <!-- 操作列 -->
            <template #actionCell="{ record }">
              <a-space
                v-if="!record.__ghost"
                :size="0"
              >
                <a-button
                  v-permission="'pricing:rule:update'"
                  type="link"
                  size="small"
                  @click="openEdit(record)"
                >
                  修改
                </a-button>
                <a-button
                  v-permission="'pricing:rule:delete'"
                  type="link"
                  size="small"
                  danger
                  @click="handleDelete(record)"
                >
                  删除
                </a-button>
                <a-dropdown>
                  <a-button
                    type="link"
                    size="small"
                  >
                    更多
                  </a-button>
                  <template #overlay>
                    <a-menu>
                      <a-menu-item
                        v-permission="'pricing:rule:update'"
                        @click="handleToggleStatus(record)"
                      >
                        {{ record.status === 1 ? '停用' : '启用' }}
                      </a-menu-item>
                    </a-menu>
                  </template>
                </a-dropdown>
              </a-space>
            </template>
          </BillDetailTable>
        </template>

        <!-- ═══ 分页（资料模块经典形态） ═══ -->
        <template #table-footer>
          <StandardPagination
            variant="classic"
            :current="pagination.current"
            :page-size="pagination.pageSize"
            :total="pagination.total"
            :page-size-options="[20, 50, 100]"
            @change="handlePageChange"
          />
        </template>
      </CategoryListLayout>
    </PageContainer>

    <!-- ═══ 新增 / 修改：规则编辑抽屉（表单式，不见裸表达式） ═══ -->
    <a-drawer
      v-model:open="formVisible"
      :title="formTitle"
      :width="920"
      destroy-on-close
    >
      <a-form
        :label-col="{ span: 5 }"
        :wrapper-col="{ span: 18 }"
      >
        <a-row :gutter="0">
          <a-col :span="12">
            <a-form-item
              label="规则编码"
              required
            >
              <a-input
                v-model:value="form.code"
                placeholder="租户内唯一，如 SALE-VIP-01"
                :maxlength="64"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="规则名称"
              required
            >
              <a-input
                v-model:value="form.name"
                placeholder="命中来源展示文案"
                :maxlength="200"
              />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="业务类型">
              <a-select
                v-model:value="form.bizType"
                :options="BIZ_TYPE_OPTIONS"
              />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="优先级">
              <a-input-number
                v-model:value="form.priority"
                :min="0"
                style="width: 100%"
              />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="排序号">
              <a-input-number
                v-model:value="form.sortNo"
                :min="0"
                style="width: 100%"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="生效期">
              <a-range-picker
                v-model:value="form.effectiveRange"
                show-time
                value-format="YYYY-MM-DD HH:mm:ss"
                :placeholder="['生效起始', '生效截止']"
                style="width: 100%"
              />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="命中即短路">
              <a-switch
                :checked="form.stopOnMatch === 1"
                checked-children="是"
                un-checked-children="否"
                @change="(v: any) => (form.stopOnMatch = v ? 1 : 0)"
              />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="状态">
              <a-switch
                :checked="form.status === 1"
                checked-children="启用"
                un-checked-children="停用"
                @change="(v: any) => (form.status = v ? 1 : 0)"
              />
            </a-form-item>
          </a-col>

          <!-- ── 动作 ── -->
          <a-col :span="24">
            <a-divider orientation="left">动作</a-divider>
          </a-col>
          <a-col :span="10">
            <a-form-item label="动作类型">
              <a-select
                v-model:value="form.actionType"
                :options="ACTION_TYPE_OPTIONS"
              />
            </a-form-item>
          </a-col>
          <a-col :span="14">
            <a-form-item label="动作参数">
              <a-input-number
                v-model:value="form.actionValue"
                :min="0"
                :precision="4"
                style="width: 100%"
                :placeholder="ACTION_VALUE_HINT[form.actionType] || '按动作类型填写'"
              />
            </a-form-item>
          </a-col>

          <!-- ── 适用范围（多行 OR） ── -->
          <a-col :span="24">
            <a-divider orientation="left">适用范围（多行任一命中即匹配；不填 = 通用）</a-divider>
          </a-col>
          <a-col :span="24">
            <div
              v-for="(t, i) in form.targets"
              :key="`t-${i}`"
              class="row-line"
            >
              <a-select
                v-model:value="t.targetType"
                :options="TARGET_TYPE_OPTIONS"
                placeholder="范围类型"
                style="width: 160px"
              />
              <a-input
                v-model:value="t.targetValue"
                placeholder="取值（id 或名称，ID 填商品/客户/分类的 id）"
                style="flex: 1"
              />
              <a-button
                type="link"
                danger
                @click="removeTarget(i)"
              >
                删除
              </a-button>
            </div>
            <a-button
              type="dashed"
              block
              class="add-line"
              @click="addTarget"
            >
              <PlusOutlined /> 添加适用范围
            </a-button>
          </a-col>

          <!-- ── 条件行（多行 AND） ── -->
          <a-col :span="24">
            <a-divider orientation="left">条件（多行同时满足才命中；不填 = 无条件）</a-divider>
          </a-col>
          <a-col :span="24">
            <div
              v-for="(c, i) in form.conditions"
              :key="`c-${i}`"
              class="row-line"
            >
              <a-select
                v-model:value="c.field"
                :options="CONDITION_FIELD_OPTIONS"
                placeholder="字段"
                style="width: 130px"
              />
              <a-select
                v-model:value="c.operator"
                :options="CONDITION_OPERATOR_OPTIONS"
                placeholder="运算符"
                style="width: 120px"
              />
              <a-input
                v-model:value="c.value"
                :placeholder="c.operator === 'BETWEEN' ? '区间下界' : (c.operator === 'IN' ? '逗号分隔，如 1,2,3' : '比较值')"
                style="flex: 1"
              />
              <a-input
                v-if="c.operator === 'BETWEEN'"
                v-model:value="c.value2"
                placeholder="区间上界"
                style="flex: 1"
              />
              <a-button
                type="link"
                danger
                @click="removeCondition(i)"
              >
                删除
              </a-button>
            </div>
            <a-button
              type="dashed"
              block
              class="add-line"
              @click="addCondition"
            >
              <PlusOutlined /> 添加条件
            </a-button>
          </a-col>

          <a-col :span="24">
            <a-form-item
              label="备注"
              :label-col="{ span: 3 }"
              :wrapper-col="{ span: 20 }"
            >
              <a-textarea
                v-model:value="form.remark"
                :rows="2"
                placeholder="请输入备注"
              />
            </a-form-item>
          </a-col>
        </a-row>
      </a-form>

      <template #footer>
        <a-space>
          <a-button @click="formVisible = false">
            取消(Esc)
          </a-button>
          <a-button
            type="primary"
            :loading="saving"
            @click="handleSave"
          >
            保存(Enter)
          </a-button>
        </a-space>
      </template>
    </a-drawer>

    <!-- ═══ 取价预览：命中链 ═══ -->
    <a-modal
      v-model:open="previewVisible"
      title="取价预览（命中链）"
      :width="1040"
      :footer="null"
    >
      <div class="search-row preview-form">
        <span class="search-label">业务类型</span>
        <a-select
          v-model:value="previewForm.bizType"
          :options="BIZ_TYPE_OPTIONS"
          size="small"
          style="width: 110px"
        />
        <span class="search-label">商品 ID</span>
        <a-input-number
          v-model:value="previewForm.productId"
          :min="1"
          size="small"
          placeholder="必填"
          style="width: 130px"
        />
        <span class="search-label">客户 ID</span>
        <a-input-number
          v-model:value="previewForm.customerId"
          :min="1"
          size="small"
          placeholder="散客可空"
          style="width: 130px"
        />
        <span class="search-label">数量</span>
        <a-input-number
          v-model:value="previewForm.quantity"
          :min="0"
          size="small"
          style="width: 100px"
        />
        <a-button
          type="primary"
          size="small"
          class="btn-search"
          :loading="previewLoading"
          @click="runPreview"
        >
          预览
        </a-button>
      </div>

      <a-empty
        v-if="!previewResult"
        :description="previewTip"
        class="preview-empty"
      />

      <template v-else>
        <a-descriptions
          :column="3"
          size="small"
          bordered
          class="preview-summary"
        >
          <a-descriptions-item label="基准价">
            {{ previewResult?.basePrice ?? '-' }}
          </a-descriptions-item>
          <a-descriptions-item label="最终价">
            {{ previewResult?.finalPrice ?? '无命中（回落默认价）' }}
          </a-descriptions-item>
          <a-descriptions-item label="取值策略">
            {{ previewResult?.pickStrategy || '-' }}
          </a-descriptions-item>
          <a-descriptions-item
            label="命中规则"
            :span="3"
          >
            {{ previewResult?.chosenRuleCode ? `${previewResult?.chosenRuleCode} ${previewResult?.chosenRuleName || ''}` : '无' }}
          </a-descriptions-item>
          <a-descriptions-item
            label="结论"
            :span="3"
          >
            {{ previewResult?.note || '-' }}
          </a-descriptions-item>
        </a-descriptions>

        <table class="preview-table">
          <thead>
            <tr>
              <th>规则</th>
              <th>动作</th>
              <th>具体度</th>
              <th>优先级</th>
              <th>有效期</th>
              <th>范围</th>
              <th>条件</th>
              <th>结果</th>
              <th>单价</th>
              <th>说明</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="(e, i) in previewResult?.entries || []"
              :key="i"
              :class="{ 'row-chosen': e.chosen }"
            >
              <td>{{ e.ruleCode }} {{ e.ruleName }}</td>
              <td>{{ actionText(e) }}</td>
              <td>{{ e.specificity }}</td>
              <td>{{ e.priority ?? 0 }}</td>
              <td>{{ e.windowActive ? '在期内' : '不在期' }}</td>
              <td>{{ e.targetMatched ? '匹配' : '不匹配' }}</td>
              <td>{{ e.conditionMatched ? '满足' : '不满足' }}</td>
              <td>
                <a-tag :color="e.matched ? 'green' : 'default'">
                  {{ e.matched ? '命中' : '未命中' }}
                </a-tag>
              </td>
              <td>{{ e.price ?? '-' }}</td>
              <td>{{ e.note || '-' }}</td>
            </tr>
            <tr v-if="!(previewResult?.entries || []).length">
              <td
                colspan="10"
                class="preview-none"
              >
                当前业务类型下没有任何启用规则
              </td>
            </tr>
          </tbody>
        </table>
      </template>
    </a-modal>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted, h } from 'vue'
import { message, Modal } from 'ant-design-vue'
import dayjs from 'dayjs'
import { PlusOutlined, ReloadOutlined, SearchOutlined } from '@ant-design/icons-vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import CategoryListLayout from '@/components/CategoryListLayout/CategoryListLayout.vue'
import BillDetailTable from '@/components/BillFormPage/BillDetailTable/index.vue'
import type { DetailColumnConfig } from '@/components/BillFormPage/BillDetailTable/types'
import StandardPagination from '@/components/Pagination/Pagination.vue'
import {
  pricingRuleApi,
  type MdPricingRuleInfo,
  type MdPricingRuleTarget,
  type MdPricingRuleCondition,
  type MdPricingRuleSavePayload,
  type MdPricingRulePreview,
} from '@/api/md'

defineOptions({ name: 'MdPricingRule' })

const storageKey = 'md-pricing-rule-columns'
const handleError = (e: any) => console.warn('[价格规则] ErrorBoundary:', e)

// ═══ 字典（与后端枚举/迁移列注释逐字对齐） ═══
const BIZ_TYPE_MAP: Record<string, string> = {
  SALE: '销售',
  RETAIL: '零售',
  PURCHASE: '采购',
}
const BIZ_TYPE_OPTIONS = Object.entries(BIZ_TYPE_MAP).map(([value, label]) => ({ value, label }))
const STATUS_OPTIONS = [
  { value: 1, label: '启用' },
  { value: 0, label: '停用' },
]

const ACTION_TYPE_MAP: Record<string, string> = {
  FIXED_PRICE: '固定价',
  DISCOUNT_RATE: '折扣率',
  DISCOUNT_AMOUNT: '直减额',
  MARKUP: '加价率',
  ROUND: '取整',
}
const ACTION_TYPE_OPTIONS = Object.entries(ACTION_TYPE_MAP).map(([value, label]) => ({ value, label }))
const ACTION_VALUE_HINT: Record<string, string> = {
  FIXED_PRICE: '最终单价（不依赖基准价）',
  DISCOUNT_RATE: '折扣率百分数，如 10 表示 9 折',
  DISCOUNT_AMOUNT: '直减金额（基准价 - 该值）',
  MARKUP: '加价率百分数，如 5 表示基准价 × 1.05',
  ROUND: '取整步长，如 1 表示取整到元',
}

const TARGET_TYPE_MAP: Record<string, string> = {
  CUSTOMER: '客户',
  CUSTOMER_GRADE: '客户等级',
  CUSTOMER_GROUP: '客户分组',
  PRODUCT: '商品',
  PRODUCT_CATEGORY: '商品分类',
  BRAND: '品牌',
  CHANNEL: '渠道',
  REGION: '区域',
}
const TARGET_TYPE_OPTIONS = Object.entries(TARGET_TYPE_MAP).map(([value, label]) => ({ value, label }))

const CONDITION_FIELD_MAP: Record<string, string> = {
  QTY: '数量',
  AMOUNT: '金额',
  DATE: '业务日期',
  WEEKDAY: '星期',
}
const CONDITION_FIELD_OPTIONS = Object.entries(CONDITION_FIELD_MAP).map(([value, label]) => ({ value, label }))
const CONDITION_OPERATOR_OPTIONS = ['>=', '<=', '>', '<', '=', 'IN', 'BETWEEN'].map(v => ({ value: v, label: v }))

/** 合并后的列表行（规则头 + 子表 + 派生展示文案） */
type RuleRow = MdPricingRuleInfo & {
  targets?: MdPricingRuleTarget[]
  conditions?: MdPricingRuleCondition[]
  scopeText?: string
  conditionText?: string
  __ghost?: boolean
}

// ═══ 查询区 ═══
const searchForm = reactive({
  keyword: '',
  bizType: undefined as string | undefined,
  status: undefined as number | undefined,
})

const columns: DetailColumnConfig[] = [
  { key: 'rowNo', title: '', type: 'rowNo', width: 50, fixed: 'left' },
  { key: 'action', title: '操作', type: 'action', slotName: 'actionCell', width: 170, fixed: 'left' },
  { key: 'code', title: '规则编码', width: 140 },
  { key: 'name', title: '规则名称', width: 180 },
  { key: 'bizType', title: '业务类型', type: 'slot', slotName: 'bizTypeCell', width: 100 },
  { key: 'scopeText', title: '适用范围', type: 'slot', slotName: 'scopeCell', width: 220 },
  { key: 'conditionText', title: '条件', type: 'slot', slotName: 'conditionCell', width: 220 },
  { key: 'ruleAction', title: '动作', type: 'slot', slotName: 'ruleActionCell', width: 170 },
  { key: 'priority', title: '优先级', width: 80, align: 'right' },
  { key: 'effective', title: '生效期', type: 'slot', slotName: 'effectiveCell', width: 210 },
  { key: 'status', title: '状态', type: 'slot', slotName: 'statusCell', width: 90 },
  { key: 'sortNo', title: '排序', width: 80, align: 'right', defaultHidden: true },
  { key: 'remark', title: '备注', width: 180, defaultHidden: true },
]

// ═══ 数据状态 ═══
const loading = ref(false)
const rows = ref<RuleRow[]>([])
const pagination = reactive({ current: 1, pageSize: 20, total: 0 })

/** 适用范围摘要：类型:取值，多行逗号分隔 */
function formatScope(targets?: MdPricingRuleTarget[]): string {
  if (!targets || !targets.length) return ''
  return targets
    .map(t => `${TARGET_TYPE_MAP[t.targetType] || t.targetType}:${t.targetValue}`)
    .join('，')
}

/** 条件摘要：字段 运算符 值 [且 ...] */
function formatConditions(conditions?: MdPricingRuleCondition[]): string {
  if (!conditions || !conditions.length) return ''
  return conditions
    .map(c => {
      const field = CONDITION_FIELD_MAP[c.field] || c.field
      const value = c.operator === 'BETWEEN' ? `${c.value}~${c.value2}` : c.value
      return `${field} ${c.operator} ${value}`
    })
    .join(' 且 ')
}

/** 动作文案：类型 + 参数 */
function actionText(rule: any): string {
  const type = rule?.actionType || ''
  const label = ACTION_TYPE_MAP[type] || type
  const value = rule.actionValue
  if (type === 'FIXED_PRICE') return `${label} ${value ?? '-'}`
  if (type === 'DISCOUNT_RATE' || type === 'MARKUP') return `${label} ${value ?? '-'}%`
  if (type === 'ROUND') return `${label} 步长 ${value ?? 1}`
  return `${label} ${value ?? '-'}`
}

/** 生效期文案 */
function effectiveText(rule: Partial<MdPricingRuleInfo>): string {
  const from = rule.effectiveFrom ? dayjs(rule.effectiveFrom).format('YYYY-MM-DD HH:mm') : '不限'
  const to = rule.effectiveTo ? dayjs(rule.effectiveTo).format('YYYY-MM-DD HH:mm') : '不限'
  return `${from} ~ ${to}`
}

// ═══ 数据加载：分页取规则头，再批量取子表拼展示文案（避免逐行 N+1） ═══
async function fetchData() {
  loading.value = true
  try {
    const params: Record<string, any> = {
      pageNum: pagination.current,
      pageSize: pagination.pageSize,
    }
    if (searchForm.keyword) params.keyword = searchForm.keyword.trim()
    if (searchForm.bizType) params.bizType = searchForm.bizType
    if (searchForm.status !== undefined && searchForm.status !== null) params.status = searchForm.status

    const res: any = await pricingRuleApi.page(params)
    const page: any = res?.records ? res : { records: [], total: 0 }
    const records = (page.records || []) as MdPricingRuleInfo[]
    pagination.total = Number(page.total) || 0

    const ids = records.map(r => r.id).filter((id): id is number => typeof id === 'number')
    let detailMap = new Map<number, { targets: MdPricingRuleTarget[]; conditions: MdPricingRuleCondition[] }>()
    if (ids.length) {
      try {
        const detailRes: any = await pricingRuleApi.details(ids)
        const list: any[] = Array.isArray(detailRes) ? detailRes : (detailRes?.data || [])
        detailMap = new Map(
          list
            .filter(v => v && v.rule && typeof v.rule.id === 'number')
            .map(v => [v.rule.id as number, { targets: v.targets || [], conditions: v.conditions || [] }])
        )
      } catch (e) {
        console.warn('[价格规则] 规则子表加载失败（列表仍可展示规则头）', e)
      }
    }

    rows.value = records.map(r => {
      const detail = detailMap.get(r.id)
      const targets = detail?.targets || []
      const conditions = detail?.conditions || []
      return { ...r, targets, conditions, scopeText: formatScope(targets), conditionText: formatConditions(conditions) }
    })
  } catch (e) {
    console.warn('[价格规则] 加载失败', e)
    rows.value = []
    pagination.total = 0
    message.error('查询失败，请检查网络后重试')
  } finally {
    loading.value = false
  }
}

function handleSearch() {
  pagination.current = 1
  fetchData()
}

function handlePageChange(page: number, pageSize: number) {
  pagination.current = page
  pagination.pageSize = pageSize
  fetchData()
}

// ═══ 编辑抽屉 ═══
const formVisible = ref(false)
const saving = ref(false)
const formMode = ref<'create' | 'edit'>('create')

const emptyForm = () => ({
  id: undefined as number | undefined,
  code: '',
  name: '',
  bizType: 'SALE',
  priority: 0,
  sortNo: 0,
  stopOnMatch: 0,
  status: 1,
  actionType: 'FIXED_PRICE',
  actionValue: undefined as number | undefined,
  effectiveRange: undefined as any,
  remark: '',
  targets: [] as MdPricingRuleTarget[],
  conditions: [] as MdPricingRuleCondition[],
})
const form = reactive(emptyForm())

const formTitle = computed(() => (formMode.value === 'create' ? '新增价格规则' : '修改价格规则'))

function addTarget() {
  form.targets.push({ targetType: 'CUSTOMER', targetValue: '' })
}
function removeTarget(i: number) {
  form.targets.splice(i, 1)
}
function addCondition() {
  form.conditions.push({ field: 'QTY', operator: '>=', value: '', value2: '' })
}
function removeCondition(i: number) {
  form.conditions.splice(i, 1)
}

function openCreate() {
  formMode.value = 'create'
  Object.assign(form, emptyForm())
  formVisible.value = true
}

function openEdit(row: RuleRow) {
  formMode.value = 'edit'
  const range = row.effectiveFrom
    ? [dayjs(row.effectiveFrom), row.effectiveTo ? dayjs(row.effectiveTo) : null]
    : undefined
  Object.assign(form, emptyForm(), {
    id: row.id,
    code: row.code || '',
    name: row.name || '',
    bizType: row.bizType || 'SALE',
    priority: row.priority ?? 0,
    sortNo: row.sortNo ?? 0,
    stopOnMatch: row.stopOnMatch ?? 0,
    status: row.status ?? 1,
    actionType: row.actionType || 'FIXED_PRICE',
    actionValue: row.actionValue ?? undefined,
    effectiveRange: range,
    remark: row.remark || '',
    targets: (row.targets || []).map(t => ({ targetType: t.targetType, targetValue: t.targetValue })),
    conditions: (row.conditions || []).map(c => ({
      field: c.field,
      operator: c.operator,
      value: c.value || '',
      value2: c.value2 || '',
    })),
  })
  formVisible.value = true
}

/** 表单校验（范围/条件为动态行，手工校验，不引入裸表达式） */
function validateForm(): boolean {
  if (!form.code.trim()) {
    message.warning('请输入规则编码')
    return false
  }
  if (!form.name.trim()) {
    message.warning('请输入规则名称')
    return false
  }
  if (!form.actionType) {
    message.warning('请选择动作类型')
    return false
  }
  for (let i = 0; i < form.targets.length; i++) {
    const t = form.targets[i]
    if (!t.targetType || !String(t.targetValue || '').trim()) {
      message.warning(`第 ${i + 1} 行适用范围需同时选择类型并填写取值`)
      return false
    }
  }
  for (let i = 0; i < form.conditions.length; i++) {
    const c = form.conditions[i]
    if (!c.field || !c.operator || String(c.value ?? '').trim() === '') {
      message.warning(`第 ${i + 1} 行条件需选择字段/运算符并填写值`)
      return false
    }
    if (c.operator === 'BETWEEN' && String(c.value2 ?? '').trim() === '') {
      message.warning(`第 ${i + 1} 行 BETWEEN 需填写区间上界`)
      return false
    }
  }
  return true
}

function buildPayload(): MdPricingRuleSavePayload {
  return {
    rule: {
      id: form.id,
      code: form.code.trim(),
      name: form.name.trim(),
      bizType: form.bizType,
      priority: form.priority,
      sortNo: form.sortNo,
      stopOnMatch: form.stopOnMatch,
      status: form.status,
      actionType: form.actionType,
      actionValue: form.actionValue === undefined ? null : form.actionValue,
      effectiveFrom: form.effectiveRange?.[0] || null,
      effectiveTo: form.effectiveRange?.[1] || null,
      remark: form.remark || '',
    },
    targets: form.targets.map(t => ({
      targetType: t.targetType,
      targetValue: String(t.targetValue || '').trim(),
    })),
    conditions: form.conditions.map(c => ({
      field: c.field,
      operator: c.operator,
      value: String(c.value ?? '').trim(),
      value2: c.operator === 'BETWEEN' ? String(c.value2 ?? '').trim() : null,
    })),
  }
}

/** 冲突/重叠预检警告：不阻断保存，保存后用弹窗明确展示 */
function showConflictWarnings(warnings: string[]) {
  Modal.warning({
    title: '规则已保存，但检测到冲突/重叠提示（仅提示，不阻断）',
    width: 640,
    content: h(
      'div',
      warnings.map((w, i) => h('div', { key: i, style: 'margin-bottom:6px;line-height:1.6' }, `• ${w}`))
    ),
  })
}

async function handleSave() {
  if (!validateForm()) return
  const payload = buildPayload()
  saving.value = true
  let warnings: string[] = []
  try {
    // 冲突预检（需要 pricing:rule:check 权限；失败不阻断保存）
    try {
      const previewRes: any = await pricingRuleApi.conflictCheck(payload)
      warnings = Array.isArray(previewRes) ? previewRes : (previewRes?.data || [])
    } catch (e) {
      console.warn('[价格规则] 冲突预检失败，跳过', e)
    }

    if (formMode.value === 'edit' && form.id) {
      await pricingRuleApi.update(form.id, payload)
    } else {
      await pricingRuleApi.create(payload)
    }
    formVisible.value = false
    message.success('保存成功')
    fetchData()
    if (warnings.length) showConflictWarnings(warnings)
  } catch (e: any) {
    console.warn('[价格规则] 保存失败', e)
    message.error(e?.message || '保存失败')
  } finally {
    saving.value = false
  }
}

// ═══ 行操作 ═══
function handleDelete(row: RuleRow) {
  Modal.confirm({
    title: '删除价格规则',
    content: `确认删除「${row.code || ''} ${row.name || ''}」吗？此操作不可恢复。`,
    okText: '确认删除',
    okType: 'danger',
    cancelText: '取消',
    onOk: async () => {
      try {
        await pricingRuleApi.remove(row.id)
        message.success('删除成功')
        fetchData()
      } catch (e: any) {
        message.error(e?.message || '删除失败')
      }
    },
  })
}

async function handleToggleStatus(row: RuleRow) {
  const target = row.status === 1 ? 0 : 1
  const payload: MdPricingRuleSavePayload = {
    rule: {
      id: row.id,
      code: row.code,
      name: row.name,
      bizType: row.bizType,
      priority: row.priority,
      sortNo: row.sortNo,
      stopOnMatch: row.stopOnMatch,
      status: target,
      actionType: row.actionType,
      actionValue: row.actionValue ?? null,
      effectiveFrom: row.effectiveFrom ?? null,
      effectiveTo: row.effectiveTo ?? null,
      remark: row.remark || '',
    },
    targets: (row.targets || []).map(t => ({ targetType: t.targetType, targetValue: t.targetValue })),
    conditions: (row.conditions || []).map(c => ({
      field: c.field,
      operator: c.operator,
      value: c.value || '',
      value2: c.value2 || null,
    })),
  }
  try {
    await pricingRuleApi.update(row.id, payload)
    message.success(target === 1 ? '已启用' : '已停用')
    fetchData()
  } catch (e: any) {
    message.error(e?.message || '操作失败')
  }
}

// ═══ 取价预览 ═══
const previewVisible = ref(false)
const previewLoading = ref(false)
const previewTip = ref('填写商品 / 客户 / 数量 / 业务类型后点击「预览」')
const previewForm = reactive({
  bizType: 'SALE',
  productId: undefined as number | undefined,
  customerId: undefined as number | undefined,
  quantity: 1,
})
const previewResult = ref<MdPricingRulePreview | null>(null)

function openPreview() {
  previewResult.value = null
  previewTip.value = '填写商品 / 客户 / 数量 / 业务类型后点击「预览」'
  previewVisible.value = true
}

async function runPreview() {
  if (!previewForm.productId) {
    message.warning('请输入商品 ID')
    return
  }
  previewLoading.value = true
  try {
    const res: any = await pricingRuleApi.preview({
      productId: previewForm.productId,
      customerId: previewForm.customerId || undefined,
      bizType: previewForm.bizType,
      quantity: previewForm.quantity,
    })
    previewResult.value = (res?.entries ? res : (res?.data || null)) as MdPricingRulePreview | null
    if (!previewResult.value) {
      previewTip.value = '未返回预览结果'
    }
  } catch (e: any) {
    console.warn('[价格规则] 取价预览失败', e)
    previewResult.value = null
    previewTip.value = e?.message || '取价预览失败'
    message.error(e?.message || '取价预览失败')
  } finally {
    previewLoading.value = false
  }
}

onMounted(fetchData)
</script>

<style scoped>
.search-row {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}
.search-label {
  font-size: 13px;
  color: var(--text-2);
  white-space: nowrap;
}
.btn-search {
  margin-left: 4px;
}
.btn-add {
  background: var(--accent-orange) !important;
  border-color: var(--accent-orange-700) !important;
  color: #fff !important;
}
.btn-add:hover {
  background: var(--accent-orange-600) !important;
  border-color: var(--accent-orange-600) !important;
}
.row-line {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}
.add-line {
  margin-bottom: 8px;
}
.preview-form {
  margin-bottom: 12px;
}
.preview-empty {
  padding: 24px 0;
}
.preview-summary {
  margin-bottom: 12px;
}
.preview-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
}
.preview-table th,
.preview-table td {
  border: 1px solid var(--border-subtle);
  padding: 6px 8px;
  text-align: left;
  vertical-align: top;
}
.preview-table th {
  background: var(--surface-sunken);
  color: var(--text-2);
  font-weight: 500;
  white-space: nowrap;
}
.preview-table .row-chosen {
  background: var(--success-50);
}
.preview-none {
  text-align: center;
  color: var(--text-3);
}
</style>
