<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <!--
        税码档案（基础档案 → 税码，后端 /api/erp/basedata/tax-codes）
        · 容器沿用资料模块口径：CategoryListLayout + BillDetailTable + StandardPagination
        · 查询区：筛选条件（编码/名称）+ 税种 + 查询 + ☐显示停用
        · 税率 rate 为百分数（0~100，如 13 表示 13%）；税种 VAT/CONSUMPTION；方向 INPUT/OUTPUT
      -->
      <CategoryListLayout :show-category-panel="false">
        <template #toolbar-left>
          <a-button
            v-permission="'md:tax-code:create'"
            type="primary"
            class="btn-add"
            @click="openCreate"
          >
            <PlusOutlined /> 新增税码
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

        <!-- ═══ 查询区（横向 flex） ═══ -->
        <template #search-fields>
          <div class="search-row">
            <span class="search-label">筛选条件</span>
            <a-input
              v-model:value="searchForm.keyword"
              placeholder="请输入税码编码/名称"
              size="small"
              style="width: 220px"
              allow-clear
              @press-enter="handleSearch"
            />
            <span class="search-label">税种</span>
            <a-select
              v-model:value="searchForm.taxType"
              placeholder="全部"
              size="small"
              style="width: 140px"
              allow-clear
              :options="taxTypeOptions"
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
            <a-checkbox
              v-model:checked="searchForm.showDisabled"
              @change="handleSearch"
            >
              显示停用
            </a-checkbox>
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
            <!-- 税种 -->
            <template #taxTypeCell="{ record }">
              <a-tag
                v-if="!record.__ghost && record.taxType"
                :color="record.taxType === 'VAT' ? 'blue' : 'purple'"
              >
                {{ TAX_TYPE_MAP[record.taxType] || record.taxType }}
              </a-tag>
            </template>

            <!-- 方向 -->
            <template #directionCell="{ record }">
              <a-tag
                v-if="!record.__ghost && record.direction"
                :color="record.direction === 'INPUT' ? 'cyan' : 'orange'"
              >
                {{ DIRECTION_MAP[record.direction] || record.direction }}
              </a-tag>
            </template>

            <!-- 税率 -->
            <template #rateCell="{ record }">
              <span v-if="!record.__ghost">{{ formatRate(record.rate) }}</span>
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
                  v-permission="'md:tax-code:update'"
                  type="link"
                  size="small"
                  @click="openEdit(record)"
                >
                  修改
                </a-button>
                <a-button
                  v-permission="'md:tax-code:delete'"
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
                        v-permission="'md:tax-code:update'"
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
              label="税码编码"
              name="code"
            >
              <a-input
                v-model:value="form.code"
                placeholder="如 VAT13"
                :maxlength="20"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="税码名称"
              name="name"
            >
              <a-input
                v-model:value="form.name"
                placeholder="如 增值税13%"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="税率(%)"
              name="rate"
            >
              <a-input-number
                v-model:value="form.rate"
                :min="0"
                :max="100"
                :precision="2"
                style="width: 100%"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="税种"
              name="taxType"
            >
              <a-select
                v-model:value="form.taxType"
                placeholder="请选择税种"
                :options="taxTypeOptions"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="方向"
              name="direction"
            >
              <a-select
                v-model:value="form.direction"
                placeholder="请选择方向"
                :options="directionOptions"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="排序"
              name="sortOrder"
            >
              <a-input-number
                v-model:value="form.sortOrder"
                :min="0"
                style="width: 100%"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="状态"
              name="status"
            >
              <a-switch
                :checked="form.status === 1"
                checked-children="启用"
                un-checked-children="停用"
                @change="(v: any) => (form.status = v ? 1 : 0)"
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
      </a-form>
    </a-modal>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { PlusOutlined, ReloadOutlined } from '@ant-design/icons-vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import CategoryListLayout from '@/components/CategoryListLayout/CategoryListLayout.vue'
import BillDetailTable from '@/components/BillFormPage/BillDetailTable/index.vue'
import type { DetailColumnConfig } from '@/components/BillFormPage/BillDetailTable/types'
import StandardPagination from '@/components/Pagination/Pagination.vue'
import { mdTaxCodeApi, type MdTaxCodeInfo } from '@/api/md'

defineOptions({ name: 'MdBasedataTaxCode' })

const storageKey = 'md-basedata-tax-code-columns'
const handleError = (e: any) => console.warn('[税码档案] ErrorBoundary:', e)

// ═══ 字典（与后端 BasTaxCode 注释一致） ═══
const TAX_TYPE_MAP: Record<string, string> = { VAT: '增值税', CONSUMPTION: '消费税' }
const DIRECTION_MAP: Record<string, string> = { INPUT: '进项', OUTPUT: '销项' }
const taxTypeOptions = Object.entries(TAX_TYPE_MAP).map(([value, label]) => ({ value, label }))
const directionOptions = Object.entries(DIRECTION_MAP).map(([value, label]) => ({ value, label }))

// ═══ 查询区 ═══
const searchForm = reactive({
  keyword: '',
  taxType: undefined as string | undefined,
  showDisabled: false
})

const columns: DetailColumnConfig[] = [
  { key: 'rowNo', title: '', type: 'rowNo', width: 50, fixed: 'left' },
  { key: 'action', title: '操作', type: 'action', slotName: 'actionCell', width: 150, fixed: 'left' },
  { key: 'code', title: '税码编码', width: 140 },
  { key: 'name', title: '税码名称', width: 200 },
  { key: 'rate', title: '税率', type: 'slot', slotName: 'rateCell', width: 100, align: 'right' },
  { key: 'taxType', title: '税种', type: 'slot', slotName: 'taxTypeCell', width: 110 },
  { key: 'direction', title: '方向', type: 'slot', slotName: 'directionCell', width: 100 },
  { key: 'status', title: '状态', type: 'slot', slotName: 'statusCell', width: 90 },
  { key: 'sortOrder', title: '排序', width: 80, align: 'right', defaultHidden: true },
  { key: 'remark', title: '备注', width: 200, defaultHidden: true }
]

// ═══ 数据状态 ═══
const loading = ref(false)
const rows = ref<MdTaxCodeInfo[]>([])
const pagination = reactive({ current: 1, pageSize: 20, total: 0 })

function formatRate(v: any): string {
  if (v === null || v === undefined || v === '' || isNaN(Number(v))) return '-'
  return `${Number(v)}%`
}

async function fetchData() {
  loading.value = true
  try {
    const params: Record<string, any> = {
      pageNum: pagination.current,
      pageSize: pagination.pageSize
    }
    if (searchForm.keyword) params.keyword = searchForm.keyword.trim()
    if (searchForm.taxType) params.taxType = searchForm.taxType
    if (!searchForm.showDisabled) params.status = 1

    const res: any = await mdTaxCodeApi.page(params)
    const page: any = res?.records ? res : { records: [], total: 0 }
    rows.value = (page.records || []) as MdTaxCodeInfo[]
    pagination.total = Number(page.total) || 0
  } catch (e) {
    console.warn('[税码档案] 加载失败', e)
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

// ═══ 新增 / 修改弹窗 ═══
const formVisible = ref(false)
const saving = ref(false)
const formMode = ref<'create' | 'edit'>('create')
const formRef = ref<any>(null)

const emptyForm = () => ({
  id: undefined as number | undefined,
  code: '',
  name: '',
  rate: 0,
  taxType: 'VAT',
  direction: 'OUTPUT',
  sortOrder: 0,
  status: 1,
  remark: ''
})
const form = reactive(emptyForm())

const formRules: Record<string, any> = {
  code: [{ required: true, message: '请输入税码编码', trigger: 'blur' }],
  name: [{ required: true, message: '请输入税码名称', trigger: 'blur' }],
  taxType: [{ required: true, message: '请选择税种', trigger: 'change' }],
  direction: [{ required: true, message: '请选择方向', trigger: 'change' }]
}

const formTitle = computed(() => (formMode.value === 'create' ? '新增税码' : '修改税码'))

function openCreate() {
  formMode.value = 'create'
  Object.assign(form, emptyForm())
  formVisible.value = true
}

function openEdit(record: MdTaxCodeInfo) {
  formMode.value = 'edit'
  Object.assign(form, emptyForm(), {
    id: record.id,
    code: record.code || '',
    name: record.name || '',
    rate: record.rate ?? 0,
    taxType: record.taxType || 'VAT',
    direction: record.direction || 'OUTPUT',
    sortOrder: record.sortOrder ?? 0,
    status: record.status ?? 1,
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
    const payload: Partial<MdTaxCodeInfo> = {
      code: form.code.trim(),
      name: form.name.trim(),
      rate: form.rate,
      taxType: form.taxType,
      direction: form.direction,
      sortOrder: form.sortOrder,
      status: form.status,
      remark: form.remark || ''
    }
    if (formMode.value === 'edit' && form.id) {
      await mdTaxCodeApi.update(form.id, payload)
      message.success('修改成功')
    } else {
      await mdTaxCodeApi.create(payload)
      message.success('新增成功')
    }
    formVisible.value = false
    fetchData()
  } catch (e: any) {
    console.warn('[税码档案] 保存失败', e)
    message.error(e?.message || '保存失败')
  } finally {
    saving.value = false
  }
}

// ═══ 行操作 ═══
function handleDelete(record: MdTaxCodeInfo) {
  Modal.confirm({
    title: '删除税码',
    content: `确认删除「${record.code} ${record.name}」吗？此操作不可恢复。`,
    okText: '确认删除',
    okType: 'danger',
    cancelText: '取消',
    onOk: async () => {
      try {
        await mdTaxCodeApi.remove(record.id)
        message.success('删除成功')
        fetchData()
      } catch (e: any) {
        message.error(e?.message || '删除失败')
      }
    }
  })
}

async function handleToggleStatus(record: MdTaxCodeInfo) {
  const target = record.status === 1 ? 0 : 1
  try {
    await mdTaxCodeApi.updateStatus(record.id, target)
    message.success(target === 1 ? '已启用' : '已停用')
    fetchData()
  } catch (e: any) {
    message.error(e?.message || '操作失败')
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
</style>
