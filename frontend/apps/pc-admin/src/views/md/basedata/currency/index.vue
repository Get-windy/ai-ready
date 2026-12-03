<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <!--
        币种档案（基础档案 → 币种，后端 /api/erp/basedata/currencies）
        · 单入口；无左侧分类树。容器沿用资料模块口径：CategoryListLayout + BillDetailTable + StandardPagination
        · 工具栏：新增币种 ｜ 刷新
        · 查询区：筛选条件（编码/名称）+ 查询 + ☐显示停用（默认不勾，只看启用）
        · 行内操作：修改 / 删除 / 更多（启用停用）
        · 编码为 ISO 4217（如 CNY）；被汇率引用时后端拒绝删除，仅可停用
      -->
      <CategoryListLayout :show-category-panel="false">
        <!-- ═══ 工具栏左侧：新增币种 ═══ -->
        <template #toolbar-left>
          <a-button
            v-permission="'md:currency:create'"
            type="primary"
            class="btn-add"
            @click="openCreate"
          >
            <PlusOutlined /> 新增币种
          </a-button>
        </template>

        <!-- ═══ 工具栏右侧：刷新 ═══ -->
        <template #toolbar-right>
          <a-button
            size="small"
            :loading="loading"
            @click="fetchData"
          >
            <ReloadOutlined /> 刷新
          </a-button>
        </template>

        <!-- ═══ 查询区（横向 flex，与银行账户页一致） ═══ -->
        <template #search-fields>
          <div class="search-row">
            <span class="search-label">筛选条件</span>
            <a-input
              v-model:value="searchForm.keyword"
              placeholder="请输入币种编码/名称"
              size="small"
              style="width: 220px"
              allow-clear
              @press-enter="handleSearch"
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
                  v-permission="'md:currency:update'"
                  type="link"
                  size="small"
                  @click="openEdit(record)"
                >
                  修改
                </a-button>
                <a-button
                  v-permission="'md:currency:delete'"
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
                        v-permission="'md:currency:update'"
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
              label="币种编码"
              name="code"
            >
              <a-input
                v-model:value="form.code"
                placeholder="ISO 4217，如 CNY"
                :maxlength="10"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="币种名称"
              name="name"
            >
              <a-input
                v-model:value="form.name"
                placeholder="如 人民币"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="货币符号"
              name="symbol"
            >
              <a-input
                v-model:value="form.symbol"
                placeholder="如 ¥"
                :maxlength="8"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="小数位数"
              name="decimalPlaces"
            >
              <a-input-number
                v-model:value="form.decimalPlaces"
                :min="0"
                :max="6"
                style="width: 100%"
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
import { mdCurrencyApi, type MdCurrencyInfo } from '@/api/md'

defineOptions({ name: 'MdBasedataCurrency' })

const storageKey = 'md-basedata-currency-columns'
const handleError = (e: any) => console.warn('[币种档案] ErrorBoundary:', e)

// ═══ 查询区 ═══
const searchForm = reactive({
  keyword: '',
  showDisabled: false
})

const columns: DetailColumnConfig[] = [
  { key: 'rowNo', title: '', type: 'rowNo', width: 50, fixed: 'left' },
  { key: 'action', title: '操作', type: 'action', slotName: 'actionCell', width: 150, fixed: 'left' },
  { key: 'code', title: '币种编码', width: 120 },
  { key: 'name', title: '币种名称', width: 200 },
  { key: 'symbol', title: '货币符号', width: 100 },
  { key: 'decimalPlaces', title: '小数位数', width: 100, align: 'right' },
  { key: 'status', title: '状态', type: 'slot', slotName: 'statusCell', width: 90 },
  { key: 'sortOrder', title: '排序', width: 80, align: 'right', defaultHidden: true },
  { key: 'remark', title: '备注', width: 200, defaultHidden: true }
]

// ═══ 数据状态 ═══
const loading = ref(false)
const rows = ref<MdCurrencyInfo[]>([])
const pagination = reactive({ current: 1, pageSize: 20, total: 0 })

async function fetchData() {
  loading.value = true
  try {
    const params: Record<string, any> = {
      pageNum: pagination.current,
      pageSize: pagination.pageSize
    }
    if (searchForm.keyword) params.keyword = searchForm.keyword.trim()
    // 未勾选「显示停用」时只看启用（后端 status 为空则返回全部）
    if (!searchForm.showDisabled) params.status = 1

    const res: any = await mdCurrencyApi.page(params)
    const page: any = res?.records ? res : { records: [], total: 0 }
    rows.value = (page.records || []) as MdCurrencyInfo[]
    pagination.total = Number(page.total) || 0
  } catch (e) {
    console.warn('[币种档案] 加载失败', e)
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
  symbol: '',
  decimalPlaces: 2,
  sortOrder: 0,
  status: 1,
  remark: ''
})
const form = reactive(emptyForm())

const formRules: Record<string, any> = {
  code: [{ required: true, message: '请输入币种编码', trigger: 'blur' }],
  name: [{ required: true, message: '请输入币种名称', trigger: 'blur' }]
}

const formTitle = computed(() => (formMode.value === 'create' ? '新增币种' : '修改币种'))

function openCreate() {
  formMode.value = 'create'
  Object.assign(form, emptyForm())
  formVisible.value = true
}

function openEdit(record: MdCurrencyInfo) {
  formMode.value = 'edit'
  Object.assign(form, emptyForm(), {
    id: record.id,
    code: record.code || '',
    name: record.name || '',
    symbol: record.symbol || '',
    decimalPlaces: record.decimalPlaces ?? 2,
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
    const payload: Partial<MdCurrencyInfo> = {
      code: form.code.trim(),
      name: form.name.trim(),
      symbol: form.symbol || '',
      decimalPlaces: form.decimalPlaces,
      sortOrder: form.sortOrder,
      status: form.status,
      remark: form.remark || ''
    }
    if (formMode.value === 'edit' && form.id) {
      await mdCurrencyApi.update(form.id, payload)
      message.success('修改成功')
    } else {
      await mdCurrencyApi.create(payload)
      message.success('新增成功')
    }
    formVisible.value = false
    fetchData()
  } catch (e: any) {
    console.warn('[币种档案] 保存失败', e)
    message.error(e?.message || '保存失败')
  } finally {
    saving.value = false
  }
}

// ═══ 行操作 ═══
function handleDelete(record: MdCurrencyInfo) {
  Modal.confirm({
    title: '删除币种',
    content: `确认删除「${record.code} ${record.name}」吗？此操作不可恢复。`,
    okText: '确认删除',
    okType: 'danger',
    cancelText: '取消',
    onOk: async () => {
      try {
        await mdCurrencyApi.remove(record.id)
        message.success('删除成功')
        fetchData()
      } catch (e: any) {
        message.error(e?.message || '删除失败')
      }
    }
  })
}

async function handleToggleStatus(record: MdCurrencyInfo) {
  const target = record.status === 1 ? 0 : 1
  try {
    await mdCurrencyApi.updateStatus(record.id, target)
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
