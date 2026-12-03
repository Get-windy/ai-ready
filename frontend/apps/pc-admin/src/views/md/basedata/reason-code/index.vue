<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <!--
        原因码档案（基础档案 → 原因码，后端 /api/erp/basedata/reason-codes）
        · 供调整/盘盈亏/退货/差异等业务场景统一原因；按 category 分类筛选
        · 容器沿用资料模块口径：CategoryListLayout + BillDetailTable + StandardPagination
        · 查询区：筛选条件（编码/名称）+ 分类 + 查询 + ☐显示停用
        · needRemark = 1 表示选择该原因码时必须补充说明
      -->
      <CategoryListLayout :show-category-panel="false">
        <template #toolbar-left>
          <a-button
            v-permission="'md:reason-code:create'"
            type="primary"
            class="btn-add"
            @click="openCreate"
          >
            <PlusOutlined /> 新增原因码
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

        <!-- ═══ 查询区（横向 flex，含分类筛选） ═══ -->
        <template #search-fields>
          <div class="search-row">
            <span class="search-label">筛选条件</span>
            <a-input
              v-model:value="searchForm.keyword"
              placeholder="请输入原因码编码/名称"
              size="small"
              style="width: 220px"
              allow-clear
              @press-enter="handleSearch"
            />
            <span class="search-label">分类</span>
            <a-select
              v-model:value="searchForm.category"
              placeholder="全部"
              size="small"
              style="width: 140px"
              allow-clear
              :options="categoryOptions"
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
            <!-- 分类 -->
            <template #categoryCell="{ record }">
              <a-tag
                v-if="!record.__ghost && record.category"
                :color="CATEGORY_MAP[record.category]?.color"
              >
                {{ CATEGORY_MAP[record.category]?.label || record.category }}
              </a-tag>
            </template>

            <!-- 是否必填说明 -->
            <template #needRemarkCell="{ record }">
              <span v-if="!record.__ghost">{{ record.needRemark === 1 ? '是' : '否' }}</span>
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
                  v-permission="'md:reason-code:update'"
                  type="link"
                  size="small"
                  @click="openEdit(record)"
                >
                  修改
                </a-button>
                <a-button
                  v-permission="'md:reason-code:delete'"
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
                        v-permission="'md:reason-code:update'"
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
              label="原因码编码"
              name="code"
            >
              <a-input
                v-model:value="form.code"
                placeholder="如 ADJ-OTHER"
                :maxlength="30"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="原因码名称"
              name="name"
            >
              <a-input
                v-model:value="form.name"
                placeholder="如 其他调整"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="分类"
              name="category"
            >
              <a-select
                v-model:value="form.category"
                placeholder="请选择分类"
                :options="categoryOptions"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="必填说明"
              name="needRemark"
            >
              <a-switch
                :checked="form.needRemark === 1"
                checked-children="是"
                un-checked-children="否"
                @change="(v: any) => (form.needRemark = v ? 1 : 0)"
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
import { mdReasonCodeApi, type MdReasonCodeInfo } from '@/api/md'

defineOptions({ name: 'MdBasedataReasonCode' })

const storageKey = 'md-basedata-reason-code-columns'
const handleError = (e: any) => console.warn('[原因码档案] ErrorBoundary:', e)

// ═══ 分类字典（与后端 BasReasonCode 注释一致） ═══
const CATEGORY_MAP: Record<string, { label: string; color: string }> = {
  ADJUST: { label: '调整', color: 'blue' },
  TAKEOVER: { label: '盘盈亏', color: 'green' },
  RETURN: { label: '退货', color: 'orange' },
  VARIANCE: { label: '差异', color: 'purple' }
}
const categoryOptions = Object.entries(CATEGORY_MAP).map(([value, v]) => ({ value, label: v.label }))

// ═══ 查询区 ═══
const searchForm = reactive({
  keyword: '',
  category: undefined as string | undefined,
  showDisabled: false
})

const columns: DetailColumnConfig[] = [
  { key: 'rowNo', title: '', type: 'rowNo', width: 50, fixed: 'left' },
  { key: 'action', title: '操作', type: 'action', slotName: 'actionCell', width: 150, fixed: 'left' },
  { key: 'code', title: '原因码编码', width: 160 },
  { key: 'name', title: '原因码名称', width: 220 },
  { key: 'category', title: '分类', type: 'slot', slotName: 'categoryCell', width: 110 },
  { key: 'needRemark', title: '必填说明', type: 'slot', slotName: 'needRemarkCell', width: 100 },
  { key: 'status', title: '状态', type: 'slot', slotName: 'statusCell', width: 90 },
  { key: 'sortOrder', title: '排序', width: 80, align: 'right', defaultHidden: true },
  { key: 'remark', title: '备注', width: 200, defaultHidden: true }
]

// ═══ 数据状态 ═══
const loading = ref(false)
const rows = ref<MdReasonCodeInfo[]>([])
const pagination = reactive({ current: 1, pageSize: 20, total: 0 })

async function fetchData() {
  loading.value = true
  try {
    const params: Record<string, any> = {
      pageNum: pagination.current,
      pageSize: pagination.pageSize
    }
    if (searchForm.keyword) params.keyword = searchForm.keyword.trim()
    if (searchForm.category) params.category = searchForm.category
    if (!searchForm.showDisabled) params.status = 1

    const res: any = await mdReasonCodeApi.page(params)
    const page: any = res?.records ? res : { records: [], total: 0 }
    rows.value = (page.records || []) as MdReasonCodeInfo[]
    pagination.total = Number(page.total) || 0
  } catch (e) {
    console.warn('[原因码档案] 加载失败', e)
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
  category: 'ADJUST',
  needRemark: 0,
  sortOrder: 0,
  status: 1,
  remark: ''
})
const form = reactive(emptyForm())

const formRules: Record<string, any> = {
  code: [{ required: true, message: '请输入原因码编码', trigger: 'blur' }],
  name: [{ required: true, message: '请输入原因码名称', trigger: 'blur' }],
  category: [{ required: true, message: '请选择分类', trigger: 'change' }]
}

const formTitle = computed(() => (formMode.value === 'create' ? '新增原因码' : '修改原因码'))

function openCreate() {
  formMode.value = 'create'
  Object.assign(form, emptyForm())
  formVisible.value = true
}

function openEdit(record: MdReasonCodeInfo) {
  formMode.value = 'edit'
  Object.assign(form, emptyForm(), {
    id: record.id,
    code: record.code || '',
    name: record.name || '',
    category: record.category || 'ADJUST',
    needRemark: record.needRemark ?? 0,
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
    const payload: Partial<MdReasonCodeInfo> = {
      code: form.code.trim(),
      name: form.name.trim(),
      category: form.category,
      needRemark: form.needRemark,
      sortOrder: form.sortOrder,
      status: form.status,
      remark: form.remark || ''
    }
    if (formMode.value === 'edit' && form.id) {
      await mdReasonCodeApi.update(form.id, payload)
      message.success('修改成功')
    } else {
      await mdReasonCodeApi.create(payload)
      message.success('新增成功')
    }
    formVisible.value = false
    fetchData()
  } catch (e: any) {
    console.warn('[原因码档案] 保存失败', e)
    message.error(e?.message || '保存失败')
  } finally {
    saving.value = false
  }
}

// ═══ 行操作 ═══
function handleDelete(record: MdReasonCodeInfo) {
  Modal.confirm({
    title: '删除原因码',
    content: `确认删除「${record.code} ${record.name}」吗？此操作不可恢复。`,
    okText: '确认删除',
    okType: 'danger',
    cancelText: '取消',
    onOk: async () => {
      try {
        await mdReasonCodeApi.remove(record.id)
        message.success('删除成功')
        fetchData()
      } catch (e: any) {
        message.error(e?.message || '删除失败')
      }
    }
  })
}

async function handleToggleStatus(record: MdReasonCodeInfo) {
  const target = record.status === 1 ? 0 : 1
  try {
    await mdReasonCodeApi.updateStatus(record.id, target)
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
