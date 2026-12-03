<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <!--
        汇率档案（基础档案 → 汇率，后端 /api/erp/basedata/exchange-rates）
        · 自然键：源币种 × 目标币种 × 汇率类型 × 生效日期（同组合只能有一条）
        · 取数端点 GET /latest：按 effective_date <= 指定日期 取最近一条，供单据折算
        · 查询区两行（横向 flex）：①列表筛选 ②「某日汇率」取数
      -->
      <CategoryListLayout :show-category-panel="false">
        <template #toolbar-left>
          <a-button
            v-permission="'md:exchange-rate:create'"
            type="primary"
            class="btn-add"
            @click="openCreate"
          >
            <PlusOutlined /> 新增汇率
          </a-button>
        </template>

        <template #toolbar-right>
          <a-button
            size="small"
            :loading="loading"
            @click="fetchData"
          >
            <ReloadOutlined /> 刷新
          </a-button>
        </template>

        <!-- ═══ 查询区：列表筛选 + 某日汇率 ═══ -->
        <template #search-fields>
          <div class="search-row">
            <span class="search-label">筛选条件</span>
            <a-input
              v-model:value="searchForm.fromCode"
              placeholder="源币种，如 CNY"
              size="small"
              style="width: 140px"
              allow-clear
              @press-enter="handleSearch"
            />
            <span class="search-label">→</span>
            <a-input
              v-model:value="searchForm.toCode"
              placeholder="目标币种，如 USD"
              size="small"
              style="width: 140px"
              allow-clear
              @press-enter="handleSearch"
            />
            <a-select
              v-model:value="searchForm.rateType"
              placeholder="全部类型"
              size="small"
              style="width: 130px"
              allow-clear
              :options="rateTypeOptions"
              @change="handleSearch"
            />
            <a-range-picker
              v-model:value="searchForm.dateRange"
              size="small"
              value-format="YYYY-MM-DD"
              :placeholder="['生效起', '生效止']"
              style="width: 240px"
              @change="handleSearch"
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

          <div class="search-row second-row">
            <span class="search-label">某日汇率</span>
            <a-input
              v-model:value="latestForm.fromCode"
              placeholder="源币种，如 CNY"
              size="small"
              style="width: 140px"
              allow-clear
            />
            <span class="search-label">→</span>
            <a-input
              v-model:value="latestForm.toCode"
              placeholder="目标币种，如 USD"
              size="small"
              style="width: 140px"
              allow-clear
            />
            <a-select
              v-model:value="latestForm.rateType"
              placeholder="默认即期"
              size="small"
              style="width: 130px"
              allow-clear
              :options="rateTypeOptions"
            />
            <a-date-picker
              v-model:value="latestForm.date"
              size="small"
              value-format="YYYY-MM-DD"
              placeholder="取此日期及之前最近一条"
              style="width: 200px"
            />
            <a-button
              size="small"
              :loading="latestLoading"
              @click="handleLatestQuery"
            >
              取汇率
            </a-button>
            <span
              v-if="latestResult"
              class="latest-result"
            >
              {{ latestResult.fromCode }} → {{ latestResult.toCode }}
              {{ RATE_TYPE_MAP[latestResult.rateType] || latestResult.rateType }}
              {{ latestResult.effectiveDate }}：<b>{{ latestResult.rate }}</b>
            </span>
            <span
              v-else-if="latestQueried"
              class="latest-empty"
            >该日期前无匹配汇率</span>
          </div>
        </template>

        <template #table>
          <BillDetailTable
            :columns="columns"
            :data-source="rows"
            :loading="loading"
            :view-mode="true"
            :storage-key="storageKey"
            :global-config-key="`${storageKey}-global`"
          >
            <!-- 汇率类型 -->
            <template #rateTypeCell="{ record }">
              <a-tag
                v-if="!record.__ghost && record.rateType"
                :color="RATE_TYPE_COLOR[record.rateType]"
              >
                {{ RATE_TYPE_MAP[record.rateType] || record.rateType }}
              </a-tag>
            </template>

            <!-- 汇率值 -->
            <template #rateCell="{ record }">
              <span v-if="!record.__ghost">{{ formatRate(record.rate) }}</span>
            </template>

            <!-- 操作列 -->
            <template #actionCell="{ record }">
              <a-space
                v-if="!record.__ghost"
                :size="0"
              >
                <a-button
                  v-permission="'md:exchange-rate:update'"
                  type="link"
                  size="small"
                  @click="openEdit(record)"
                >
                  修改
                </a-button>
                <a-button
                  v-permission="'md:exchange-rate:delete'"
                  type="link"
                  size="small"
                  danger
                  @click="handleDelete(record)"
                >
                  删除
                </a-button>
              </a-space>
            </template>
          </BillDetailTable>
        </template>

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

    <!-- ═══ 新增 / 修改 弹窗 ═══ -->
    <a-modal
      v-model:open="formVisible"
      :title="formTitle"
      :width="640"
      :ok-text="'保存(Enter)'"
      :cancel-text="'关闭(Esc)'"
      :confirm-loading="saving"
      @ok="handleSave"
    >
      <a-form
        ref="formRef"
        :model="form"
        :rules="formRules"
        :label-col="{ span: 6 }"
        :wrapper-col="{ span: 16 }"
      >
        <a-row :gutter="0">
          <a-col :span="12">
            <a-form-item
              label="源币种"
              name="fromCode"
            >
              <a-input
                v-model:value="form.fromCode"
                placeholder="币种编码，如 CNY"
                :maxlength="10"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="目标币种"
              name="toCode"
            >
              <a-input
                v-model:value="form.toCode"
                placeholder="币种编码，如 USD"
                :maxlength="10"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="汇率类型"
              name="rateType"
            >
              <a-select
                v-model:value="form.rateType"
                :options="rateTypeOptions"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="生效日期"
              name="effectiveDate"
            >
              <a-date-picker
                v-model:value="form.effectiveDate"
                value-format="YYYY-MM-DD"
                style="width: 100%"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="汇率值"
              name="rate"
            >
              <a-input-number
                v-model:value="form.rate"
                :min="0"
                :precision="6"
                style="width: 100%"
              />
            </a-form-item>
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
        <div class="form-tip">
          口径：1 单位源币种 = 汇率值 单位目标币种；同一「源币种 × 目标币种 × 类型 × 生效日期」只能保留一条。
        </div>
      </a-form>
    </a-modal>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted } from 'vue'
import { message, Modal } from 'ant-design-vue'
import dayjs from 'dayjs'
import { PlusOutlined, ReloadOutlined } from '@ant-design/icons-vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import CategoryListLayout from '@/components/CategoryListLayout/CategoryListLayout.vue'
import BillDetailTable from '@/components/BillFormPage/BillDetailTable/index.vue'
import type { DetailColumnConfig } from '@/components/BillFormPage/BillDetailTable/types'
import StandardPagination from '@/components/Pagination/Pagination.vue'
import { mdExchangeRateApi, type MdExchangeRateInfo } from '@/api/md'

defineOptions({ name: 'MdBasedataExchangeRate' })

const storageKey = 'md-basedata-exchange-rate-columns'
const handleError = (e: any) => console.warn('[汇率档案] ErrorBoundary:', e)

// ═══ 汇率类型字典（与后端 BasExchangeRate 注释一致） ═══
const RATE_TYPE_MAP: Record<string, string> = { SPOT: '即期', BUY: '买入', SELL: '卖出' }
const RATE_TYPE_COLOR: Record<string, string> = { SPOT: 'blue', BUY: 'green', SELL: 'orange' }
const rateTypeOptions = Object.entries(RATE_TYPE_MAP).map(([value, label]) => ({ value, label }))

// ═══ 查询区 ═══
const searchForm = reactive({
  fromCode: '',
  toCode: '',
  rateType: undefined as string | undefined,
  // a-range-picker 配合 value-format 时值形态为 [string, string]；用 any 兼容清空为 null
  dateRange: null as any
})

const columns: DetailColumnConfig[] = [
  { key: 'rowNo', title: '', type: 'rowNo', width: 50, fixed: 'left' },
  { key: 'action', title: '操作', type: 'action', slotName: 'actionCell', width: 130, fixed: 'left' },
  { key: 'fromCode', title: '源币种', width: 110 },
  { key: 'toCode', title: '目标币种', width: 110 },
  { key: 'rateType', title: '汇率类型', type: 'slot', slotName: 'rateTypeCell', width: 110 },
  { key: 'effectiveDate', title: '生效日期', width: 130 },
  { key: 'rate', title: '汇率值', type: 'slot', slotName: 'rateCell', width: 140, align: 'right' },
  { key: 'remark', title: '备注', width: 200, defaultHidden: true }
]

// ═══ 数据状态 ═══
const loading = ref(false)
const rows = ref<MdExchangeRateInfo[]>([])
const pagination = reactive({ current: 1, pageSize: 20, total: 0 })

function formatRate(v: any): string {
  if (v === null || v === undefined || v === '' || isNaN(Number(v))) return '-'
  return Number(v).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 6 })
}

async function fetchData() {
  loading.value = true
  try {
    const params: Record<string, any> = {
      pageNum: pagination.current,
      pageSize: pagination.pageSize
    }
    if (searchForm.fromCode) params.fromCode = searchForm.fromCode.trim()
    if (searchForm.toCode) params.toCode = searchForm.toCode.trim()
    if (searchForm.rateType) params.rateType = searchForm.rateType
    if (searchForm.dateRange && searchForm.dateRange.length === 2) {
      params.startDate = searchForm.dateRange[0]
      params.endDate = searchForm.dateRange[1]
    }

    const res: any = await mdExchangeRateApi.page(params)
    const page: any = res?.records ? res : { records: [], total: 0 }
    rows.value = (page.records || []) as MdExchangeRateInfo[]
    pagination.total = Number(page.total) || 0
  } catch (e) {
    console.warn('[汇率档案] 加载失败', e)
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

// ═══ 某日汇率取数（GET /latest） ═══
const latestForm = reactive({
  fromCode: '',
  toCode: '',
  rateType: undefined as string | undefined,
  date: undefined as string | undefined
})
const latestLoading = ref(false)
const latestQueried = ref(false)
const latestResult = ref<MdExchangeRateInfo | null>(null)

async function handleLatestQuery() {
  if (!latestForm.fromCode.trim() || !latestForm.toCode.trim()) {
    message.warning('请先填写源币种与目标币种')
    return
  }
  latestLoading.value = true
  latestQueried.value = true
  try {
    const params: { fromCode: string; toCode: string; rateType?: string; date?: string } = {
      fromCode: latestForm.fromCode.trim(),
      toCode: latestForm.toCode.trim()
    }
    if (latestForm.rateType) params.rateType = latestForm.rateType
    if (latestForm.date) params.date = latestForm.date

    const res: any = await mdExchangeRateApi.latest(params)
    latestResult.value = (res && res.id ? res : res?.data) || null
    if (!latestResult.value) {
      message.info('该日期前无匹配汇率')
    }
  } catch (e: any) {
    console.warn('[汇率档案] 取汇率失败', e)
    latestResult.value = null
    message.error(e?.message || '取汇率失败')
  } finally {
    latestLoading.value = false
  }
}

// ═══ 新增 / 修改弹窗 ═══
const formVisible = ref(false)
const saving = ref(false)
const formMode = ref<'create' | 'edit'>('create')
const formRef = ref<any>(null)

const emptyForm = () => ({
  id: undefined as number | undefined,
  fromCode: '',
  toCode: '',
  rateType: 'SPOT',
  effectiveDate: dayjs().format('YYYY-MM-DD'),
  rate: 1,
  remark: ''
})
const form = reactive(emptyForm())

const formRules: Record<string, any> = {
  fromCode: [{ required: true, message: '请输入源币种', trigger: 'blur' }],
  toCode: [{ required: true, message: '请输入目标币种', trigger: 'blur' }],
  rateType: [{ required: true, message: '请选择汇率类型', trigger: 'change' }],
  effectiveDate: [{ required: true, message: '请选择生效日期', trigger: 'change' }],
  rate: [{ required: true, message: '请输入汇率值', trigger: 'blur' }]
}

const formTitle = computed(() => (formMode.value === 'create' ? '新增汇率' : '修改汇率'))

function openCreate() {
  formMode.value = 'create'
  Object.assign(form, emptyForm())
  formVisible.value = true
}

function openEdit(record: MdExchangeRateInfo) {
  formMode.value = 'edit'
  Object.assign(form, emptyForm(), {
    id: record.id,
    fromCode: record.fromCode || '',
    toCode: record.toCode || '',
    rateType: record.rateType || 'SPOT',
    effectiveDate: record.effectiveDate || dayjs().format('YYYY-MM-DD'),
    rate: record.rate ?? 1,
    remark: record.remark || ''
  })
  formVisible.value = true
}

async function handleSave() {
  try {
    await formRef.value?.validate()
  } catch {
    return
  }
  saving.value = true
  try {
    const payload: Partial<MdExchangeRateInfo> = {
      fromCode: form.fromCode.trim(),
      toCode: form.toCode.trim(),
      rateType: form.rateType,
      effectiveDate: form.effectiveDate,
      rate: form.rate,
      remark: form.remark || ''
    }
    if (formMode.value === 'edit' && form.id) {
      await mdExchangeRateApi.update(form.id, payload)
      message.success('修改成功')
    } else {
      await mdExchangeRateApi.create(payload)
      message.success('新增成功')
    }
    formVisible.value = false
    fetchData()
  } catch (e: any) {
    console.warn('[汇率档案] 保存失败', e)
    message.error(e?.message || '保存失败')
  } finally {
    saving.value = false
  }
}

// ═══ 行操作 ═══
function handleDelete(record: MdExchangeRateInfo) {
  Modal.confirm({
    title: '删除汇率',
    content: `确认删除「${record.fromCode} → ${record.toCode} ${RATE_TYPE_MAP[record.rateType] || record.rateType} ${record.effectiveDate}」吗？此操作不可恢复。`,
    okText: '确认删除',
    okType: 'danger',
    cancelText: '取消',
    onOk: async () => {
      try {
        await mdExchangeRateApi.remove(record.id)
        message.success('删除成功')
        fetchData()
      } catch (e: any) {
        message.error(e?.message || '删除失败')
      }
    }
  })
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
.search-row.second-row {
  margin-top: 8px;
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
.latest-result {
  font-size: 13px;
  color: var(--text-1);
}
.latest-result b {
  color: var(--accent-orange);
}
.latest-empty {
  font-size: 13px;
  color: var(--text-3);
}
.form-tip {
  margin: 0 0 4px 24px;
  font-size: 12px;
  color: var(--text-3);
  line-height: 1.6;
}
</style>
