<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <!--
        成本中心档案（基础档案 → 成本中心，后端 /api/erp/basedata/cost-centers）
        · 树形结构：parentId 指向同表父节点，顶层为 0；有子节点时后端拒绝删除
        · 取数用 GET /tree（返回嵌套 children），前端扁平化后按展开态渲染树形表格
        · 查询区：筛选条件（编码/名称，前端过滤树）+ 查询 + ☐显示停用
      -->
      <CategoryListLayout :show-category-panel="false">
        <template #toolbar-left>
          <a-button
            v-permission="'md:cost-center:create'"
            type="primary"
            class="btn-add"
            @click="openCreate"
          >
            <PlusOutlined /> 新增成本中心
          </a-button>
        </template>

        <template #toolbar-right>
          <a-space :size="8">
            <a-button
              size="small"
              @click="expandAll"
            >
              全部展开
            </a-button>
            <a-button
              size="small"
              @click="collapseAll"
            >
              全部收起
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

        <!-- ═══ 查询区（横向 flex） ═══ -->
        <template #search-fields>
          <div class="search-row">
            <span class="search-label">筛选条件</span>
            <a-input
              v-model:value="searchForm.keyword"
              placeholder="请输入成本中心编码/名称"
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

        <template #table>
          <BillDetailTable
            :columns="columns"
            :data-source="tableData"
            :loading="loading"
            :view-mode="true"
            :storage-key="storageKey"
            :global-config-key="`${storageKey}-global`"
          >
            <!-- 成本中心名称：层级缩进 + 展开/收起 -->
            <template #nameCell="{ record }">
              <span
                v-if="!record.__ghost"
                class="name-cell"
                :style="{ paddingLeft: `${(record._depth || 0) * 16}px` }"
              >
                <a
                  v-if="hasChildren(record)"
                  class="tree-toggle"
                  :title="record._expanded ? '收起' : '展开'"
                  @click.stop="toggleExpand(record)"
                >
                  {{ record._expanded ? '▾' : '▸' }}
                </a>
                <span
                  v-else
                  class="tree-toggle-placeholder"
                />
                <a
                  class="cell-link"
                  @click="openEdit(record)"
                >{{ record.name }}</a>
              </span>
            </template>

            <!-- 类型 -->
            <template #centerTypeCell="{ record }">
              <a-tag
                v-if="!record.__ghost && record.centerType"
                :color="CENTER_TYPE_MAP[record.centerType]?.color"
              >
                {{ CENTER_TYPE_MAP[record.centerType]?.label || record.centerType }}
              </a-tag>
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
                  v-permission="'md:cost-center:update'"
                  type="link"
                  size="small"
                  @click="openEdit(record)"
                >
                  修改
                </a-button>
                <a-button
                  v-permission="'md:cost-center:delete'"
                  type="link"
                  size="small"
                  :disabled="hasChildren(record)"
                  :title="hasChildren(record) ? '该成本中心下有子节点，无法删除' : ''"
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
                        v-permission="'md:cost-center:create'"
                        @click="openAddChild(record)"
                      >
                        新增下级
                      </a-menu-item>
                      <a-menu-item
                        v-permission="'md:cost-center:update'"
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
              label="编码"
              name="code"
            >
              <a-input
                v-model:value="form.code"
                placeholder="如 CC-SALES"
                :maxlength="30"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="名称"
              name="name"
            >
              <a-input
                v-model:value="form.name"
                placeholder="如 销售中心"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="上级成本中心"
              name="parentId"
            >
              <a-tree-select
                v-model:value="form.parentId"
                :tree-data="parentTreeData"
                :field-names="{ children: 'children', label: 'label', value: 'id' }"
                placeholder="不选则为顶级"
                allow-clear
                tree-default-expand-all
                :dropdown-style="{ maxHeight: '260px', overflow: 'auto' }"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="类型"
              name="centerType"
            >
              <a-select
                v-model:value="form.centerType"
                placeholder="请选择类型"
                allow-clear
                :options="centerTypeOptions"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item
              label="负责人"
              name="manager"
            >
              <a-input
                v-model:value="form.manager"
                placeholder="请输入负责人"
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
import { mdCostCenterApi, type MdCostCenterInfo } from '@/api/md'

defineOptions({ name: 'MdBasedataCostCenter' })

const storageKey = 'md-basedata-cost-center-columns'
const handleError = (e: any) => console.warn('[成本中心档案] ErrorBoundary:', e)

// ═══ 类型字典（与后端 BasCostCenter 注释一致） ═══
const CENTER_TYPE_MAP: Record<string, { label: string; color: string }> = {
  PRODUCTION: { label: '生产', color: 'blue' },
  SALES: { label: '销售', color: 'green' },
  ADMIN: { label: '管理', color: 'purple' }
}
const centerTypeOptions = Object.entries(CENTER_TYPE_MAP).map(([value, v]) => ({ value, label: v.label }))

// ═══ 查询区 ═══
const searchForm = reactive({
  keyword: '',
  showDisabled: false
})

const columns: DetailColumnConfig[] = [
  { key: 'rowNo', title: '', type: 'rowNo', width: 50, fixed: 'left' },
  { key: 'action', title: '操作', type: 'action', slotName: 'actionCell', width: 150, fixed: 'left' },
  { key: 'code', title: '成本中心编码', width: 160 },
  { key: 'name', title: '成本中心名称', type: 'slot', slotName: 'nameCell', width: 280 },
  { key: 'centerType', title: '类型', type: 'slot', slotName: 'centerTypeCell', width: 110 },
  { key: 'manager', title: '负责人', width: 120 },
  { key: 'status', title: '状态', type: 'slot', slotName: 'statusCell', width: 90 },
  { key: 'sortOrder', title: '排序', width: 80, align: 'right', defaultHidden: true },
  { key: 'remark', title: '备注', width: 200, defaultHidden: true }
]

// ═══ 数据状态（树形，前端扁平化 + 客户端分页，成本中心为少量层级数据） ═══
const loading = ref(false)
const treeData = ref<MdCostCenterInfo[]>([])
const tableData = ref<any[]>([])
const expandedKeys = ref<Set<string>>(new Set())
const pagination = reactive({ current: 1, pageSize: 20, total: 0 })

function hasChildren(record: any): boolean {
  return Array.isArray(record?.children) && record.children.length > 0
}

/** 关键字过滤：命中节点保留其祖先链（后端 /tree 不支持 keyword） */
function filterTree(nodes: MdCostCenterInfo[], kw: string): MdCostCenterInfo[] {
  const out: MdCostCenterInfo[] = []
  for (const node of nodes) {
    const children = filterTree(node.children || [], kw)
    const hit = !kw
      || (node.code || '').toLowerCase().includes(kw)
      || (node.name || '').toLowerCase().includes(kw)
    if (hit || children.length > 0) {
      out.push({ ...node, children })
    }
  }
  return out
}

function flattenTree(nodes: any[], depth = 0, out: any[] = []): any[] {
  for (const node of nodes) {
    const hasChild = hasChildren(node)
    const expanded = !hasChild || expandedKeys.value.has(String(node.id))
    out.push({ ...node, _depth: depth, _expanded: expanded })
    if (hasChild && expanded) {
      flattenTree(node.children, depth + 1, out)
    }
  }
  return out
}

const flatRows = computed<any[]>(() => flattenTree(filterTree(treeData.value, searchForm.keyword.trim().toLowerCase())))

function syncPagedRows() {
  const all = flatRows.value
  pagination.total = all.length
  const maxPage = Math.max(1, Math.ceil(all.length / pagination.pageSize))
  if (pagination.current > maxPage) pagination.current = maxPage
  const start = (pagination.current - 1) * pagination.pageSize
  tableData.value = all.slice(start, start + pagination.pageSize)
}

function collectExpandableIds(nodes: any[], out: string[] = []): string[] {
  for (const n of nodes) {
    if (hasChildren(n)) {
      out.push(String(n.id))
      collectExpandableIds(n.children, out)
    }
  }
  return out
}

function expandAll() {
  expandedKeys.value = new Set(collectExpandableIds(treeData.value))
  syncPagedRows()
}

function collapseAll() {
  expandedKeys.value = new Set()
  syncPagedRows()
}

function toggleExpand(record: any) {
  const key = String(record.id)
  if (expandedKeys.value.has(key)) expandedKeys.value.delete(key)
  else expandedKeys.value.add(key)
  expandedKeys.value = new Set(expandedKeys.value)
  syncPagedRows()
}

async function fetchData() {
  loading.value = true
  try {
    const params: Record<string, any> = {}
    if (!searchForm.showDisabled) params.status = 1

    const res: any = await mdCostCenterApi.tree(params)
    const data = res?.data ?? res ?? []
    treeData.value = Array.isArray(data) ? data : []
    // 刷新后默认展开全部层级
    expandedKeys.value = new Set(collectExpandableIds(treeData.value))
    syncPagedRows()
  } catch (e) {
    console.warn('[成本中心档案] 加载失败', e)
    treeData.value = []
    tableData.value = []
    pagination.total = 0
    message.error('查询失败，请检查网络后重试')
  } finally {
    loading.value = false
  }
}

function handleSearch() {
  pagination.current = 1
  syncPagedRows()
}

function handlePageChange(page: number, pageSize: number) {
  pagination.current = page
  pagination.pageSize = pageSize
  syncPagedRows()
}

// ═══ 上级下拉树（排除自身及其子树，避免形成环） ═══
function buildParentTree(nodes: MdCostCenterInfo[], excludeId?: number): any[] {
  const out: any[] = []
  for (const n of nodes) {
    if (excludeId !== undefined && n.id === excludeId) continue
    out.push({
      id: n.id,
      label: `${n.code || ''} ${n.name || ''}`.trim(),
      children: buildParentTree(n.children || [], excludeId)
    })
  }
  return out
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
  parentId: undefined as number | undefined,
  centerType: undefined as string | undefined,
  manager: '',
  sortOrder: 0,
  status: 1,
  remark: ''
})
const form = reactive(emptyForm())

/** 上级下拉树数据（编辑时排除自身及其子树） */
const parentTreeData = computed<any[]>(() => buildParentTree(treeData.value, form.id))

const formRules: Record<string, any> = {
  code: [{ required: true, message: '请输入成本中心编码', trigger: 'blur' }],
  name: [{ required: true, message: '请输入成本中心名称', trigger: 'blur' }]
}

const formTitle = computed(() => (formMode.value === 'create' ? '新增成本中心' : '修改成本中心'))

function openCreate() {
  formMode.value = 'create'
  Object.assign(form, emptyForm())
  formVisible.value = true
}

function openAddChild(record: MdCostCenterInfo) {
  formMode.value = 'create'
  Object.assign(form, emptyForm(), { parentId: record.id })
  // 展开父节点以便看到新下级
  expandedKeys.value.add(String(record.id))
  expandedKeys.value = new Set(expandedKeys.value)
  syncPagedRows()
  formVisible.value = true
}

function openEdit(record: MdCostCenterInfo) {
  formMode.value = 'edit'
  Object.assign(form, emptyForm(), {
    id: record.id,
    code: record.code || '',
    name: record.name || '',
    parentId: record.parentId && record.parentId !== 0 ? record.parentId : undefined,
    centerType: record.centerType || undefined,
    manager: record.manager || '',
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
    const payload: Partial<MdCostCenterInfo> = {
      code: form.code.trim(),
      name: form.name.trim(),
      // 顶层显式传 0（清空上级时后端需要 0 覆盖旧值，null 会被 MyBatis-Plus 跳过）
      parentId: form.parentId ?? 0,
      centerType: form.centerType || '',
      manager: form.manager || '',
      sortOrder: form.sortOrder,
      status: form.status,
      remark: form.remark || ''
    }
    if (formMode.value === 'edit' && form.id) {
      await mdCostCenterApi.update(form.id, payload)
      message.success('修改成功')
    } else {
      await mdCostCenterApi.create(payload)
      message.success('新增成功')
    }
    formVisible.value = false
    fetchData()
  } catch (e: any) {
    console.warn('[成本中心档案] 保存失败', e)
    message.error(e?.message || '保存失败')
  } finally {
    saving.value = false
  }
}

// ═══ 行操作 ═══
function handleDelete(record: MdCostCenterInfo) {
  Modal.confirm({
    title: '删除成本中心',
    content: `确认删除「${record.code} ${record.name}」吗？此操作不可恢复。`,
    okText: '确认删除',
    okType: 'danger',
    cancelText: '取消',
    onOk: async () => {
      try {
        await mdCostCenterApi.remove(record.id)
        message.success('删除成功')
        fetchData()
      } catch (e: any) {
        message.error(e?.message || '删除失败')
      }
    }
  })
}

async function handleToggleStatus(record: MdCostCenterInfo) {
  const target = record.status === 1 ? 0 : 1
  try {
    await mdCostCenterApi.updateStatus(record.id, target)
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
.name-cell {
  display: inline-block;
}
.tree-toggle {
  color: var(--text-2);
  cursor: pointer;
  font-size: 12px;
  width: 14px;
  display: inline-block;
  text-align: center;
}
.tree-toggle-placeholder {
  display: inline-block;
  width: 14px;
}
.cell-link {
  color: var(--brand-500);
  cursor: pointer;
}
.cell-link:hover {
  text-decoration: underline;
}
</style>
