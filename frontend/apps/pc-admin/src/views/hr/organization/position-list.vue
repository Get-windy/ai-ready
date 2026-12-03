<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <!--
        职位管理（人力资源 → 组织管理 → 职位管理，菜单 90006 / hr:position）
        · 左：部门分类树（数据源 sys_department，HR 只读引用，不在此维护部门主数据）
        · 列配置齿轮在数据表表头 rowNo 列（个人配置 / 全局配置）
        · 工具栏：新增岗位 ｜ 页面配置 / 刷新 / 打印(F8) / 导出
        · 查询区（受页面配置控制）：岗位编码 · 岗位名称 · 岗位级别 · 状态
        · 行内：修改 / 删除（有在岗员工时后端拒绝并返回明确 message）
        · 表单：抽屉 + 分区卡片 + 两列栅格（岗位属主数据，非单据，不用 BillFormPage）
        · 编制/在岗两列为后端回填的派生口径，表单不提供「在岗人数」输入入口
      -->
      <CategoryListLayout
        :tabs="[]"
        :show-category-panel="true"
        category-title="部门"
        :category-editable="false"
        :category-tree-data="categoryTreeData"
        :category-loading="categoryLoading"
        :selected-category-id="selectedDeptId"
        :category-expanded-keys="expandedKeys"
        :current-path="currentDeptPath"
        :show-table-footer="true"
        @category-select="handleDeptSelect"
        @category-expand="handleDeptExpand"
      >
        <!-- ═══ 工具栏左侧 ═══ -->
        <template #toolbar-left>
          <a-button
            v-if="isButtonEnabled('add')"
            type="primary"
            size="small"
            class="btn-add"
            @click="handleAdd"
          >
            <PlusOutlined /> 新增岗位
          </a-button>
        </template>

        <!-- ═══ 工具栏右侧 ═══ -->
        <template #toolbar-right>
          <a-space :size="8">
            <a-button aria-label="设置"
              size="small"
              title="页面配置"
              @click="showPageConfig = true"
            >
              <SettingOutlined />
            </a-button>
            <a-button
              v-if="isButtonEnabled('refresh')"
              size="small"
              :loading="loading"
              @click="fetchList"
            >
              <ReloadOutlined /> 刷新
            </a-button>
            <a-button
              v-if="isButtonEnabled('printF8')"
              size="small"
              @click="handlePrint"
            >
              <PrinterOutlined /> 打印(F8)
            </a-button>
            <a-button
              v-if="isButtonEnabled('export')"
              size="small"
              :loading="exporting"
              @click="handleExport"
            >
              <DownloadOutlined /> 导出
            </a-button>
          </a-space>
        </template>

        <!-- ═══ 查询区（字段显隐由页面配置控制） ═══ -->
        <template #search-fields>
          <div class="search-area">
            <div class="search-row">
              <div
                v-if="isQueryVisible('positionCode')"
                class="search-item"
              >
                <span class="search-label">岗位编码</span>
                <a-input
                  v-model:value="searchForm.positionCode"
                  placeholder="请输入岗位编码"
                  size="small"
                  style="width: 160px"
                  allow-clear
                  @press-enter="handleSearch"
                />
              </div>
              <div
                v-if="isQueryVisible('positionName')"
                class="search-item"
              >
                <span class="search-label">岗位名称</span>
                <a-input
                  v-model:value="searchForm.positionName"
                  placeholder="请输入岗位名称"
                  size="small"
                  style="width: 180px"
                  allow-clear
                  @press-enter="handleSearch"
                />
              </div>
              <div
                v-if="isQueryVisible('positionLevel')"
                class="search-item"
              >
                <span class="search-label">岗位级别</span>
                <a-select
                  v-model:value="searchForm.positionLevel"
                  placeholder="全部级别"
                  size="small"
                  style="width: 120px"
                  allow-clear
                  :options="levelOptions"
                  @change="handleSearch"
                />
              </div>
              <div
                v-if="isQueryVisible('status')"
                class="search-item"
              >
                <span class="search-label">状态</span>
                <a-select
                  v-model:value="searchForm.status"
                  placeholder="全部状态"
                  size="small"
                  style="width: 120px"
                  allow-clear
                  :options="statusOptions"
                  @change="handleSearch"
                />
              </div>
              <a-button
                type="primary"
                size="small"
                @click="handleSearch"
              >
                查询
              </a-button>
              <a-button
                size="small"
                @click="handleReset"
              >
                重置
              </a-button>
            </div>
          </div>
        </template>

        <!-- ═══ 数据表 ═══ -->
        <template #table>
          <div class="table-area">
            <BillDetailTable
              v-model:data-source="tableData"
              :columns="columns"
              :loading="loading"
              :view-mode="true"
              :min-rows="20"
              row-key="id"
              storage-key="hr-position-table-columns"
              global-config-key="hr-position-table-columns"
            >
              <template #nameCell="{ record, column }">
                <a
                  v-if="!record.__ghost"
                  class="cell-link"
                  @click="handleEdit(record)"
                >{{ record[column?.key ?? 'positionName'] }}</a>
              </template>

              <template #levelCell="{ record, column }">
                <span v-if="!record.__ghost">{{ textOf(POSITION_LEVEL_MAP, record[column?.key ?? 'positionLevel']) }}</span>
              </template>

              <template #vacancyCell="{ record }">
                <span v-if="!record.__ghost">{{ vacancyOf(record) }}</span>
              </template>

              <template #overQuotaCell="{ record }">
                <a-tag
                  v-if="!record.__ghost"
                  :color="record.overQuota ? 'error' : 'success'"
                >
                  {{ record.overQuota ? '超编' : '正常' }}
                </a-tag>
              </template>

              <template #statusCell="{ record }">
                <a-tag
                  v-if="!record.__ghost"
                  :color="record.status === 1 ? 'success' : 'error'"
                >
                  {{ record.status === 1 ? '启用' : '停用' }}
                </a-tag>
              </template>

              <template #actionCell="{ record }">
                <a-space
                  v-if="!record.__ghost"
                  :size="0"
                >
                  <a-button
                    type="link"
                    size="small"
                    @click="handleEdit(record)"
                  >
                    修改
                  </a-button>
                  <a-button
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
          </div>
        </template>

        <!-- ═══ 底部：经典分页栏 ═══ -->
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

      <!-- ═══ 岗位档案抽屉（主数据：分区卡片 + 两列栅格） ═══ -->
      <a-drawer
        v-model:open="formOpen"
        :title="formState.id ? '修改岗位' : '新增岗位'"
        :width="680"
        :mask-closable="false"
        :destroy-on-close="true"
        placement="right"
      >
        <a-form
          ref="formRef"
          :model="formState"
          :rules="rules"
          :label-col="{ span: 7 }"
          :wrapper-col="{ span: 16 }"
          size="small"
        >
          <FormSection
            title="基本信息"
            tip="岗位编码留空时由号段自动生成；岗位名称必填"
          >
            <a-row :gutter="24">
              <a-col :span="12">
                <a-form-item label="岗位编码">
                  <a-input
                    v-model:value="formState.positionCode"
                    placeholder="留空自动生成"
                    :disabled="!!formState.id"
                    :maxlength="50"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="12">
                <a-form-item
                  label="岗位名称"
                  name="positionName"
                >
                  <a-input
                    v-model:value="formState.positionName"
                    placeholder="请输入岗位名称"
                    :maxlength="100"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="12">
                <a-form-item label="所属部门">
                  <a-tree-select
                    v-model:value="formState.deptId"
                    :tree-data="deptTreeSelectData"
                    placeholder="请选择所属部门"
                    allow-clear
                    tree-default-expand-all
                    :field-names="{ label: 'categoryName', value: 'id', children: 'children' }"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="12">
                <a-form-item label="岗位级别">
                  <a-select
                    v-model:value="formState.positionLevel"
                    placeholder="请选择岗位级别"
                    :options="levelOptions"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="12">
                <a-form-item label="状态">
                  <a-select
                    v-model:value="formState.status"
                    :options="statusOptions"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="12">
                <a-form-item label="排序">
                  <a-input-number
                    v-model:value="formState.sort"
                    :min="0"
                    :precision="0"
                    style="width: 100%"
                    placeholder="数字越小越靠前"
                  />
                </a-form-item>
              </a-col>
            </a-row>
          </FormSection>

          <FormSection
            title="编制管理"
            tip="在岗人数由员工在职情况派生，此处只读"
          >
            <a-row :gutter="24">
              <a-col :span="12">
                <a-form-item label="编制人数">
                  <a-input-number
                    v-model:value="formState.quotaCount"
                    :min="0"
                    :precision="0"
                    style="width: 100%"
                  />
                </a-form-item>
              </a-col>
              <a-col
                v-if="formState.id"
                :span="12"
              >
                <a-form-item label="在岗人数">
                  <span class="readonly-text">{{ formState.currentCount ?? 0 }}</span>
                </a-form-item>
              </a-col>
              <a-col
                v-if="formState.id"
                :span="12"
              >
                <a-form-item label="编制缺口">
                  <span class="readonly-text">{{ Math.max(0, (formState.quotaCount || 0) - (formState.currentCount || 0)) }}</span>
                </a-form-item>
              </a-col>
            </a-row>
          </FormSection>

          <FormSection title="职责说明">
            <a-row :gutter="24">
              <a-col :span="24">
                <a-form-item label="岗位职责">
                  <a-textarea
                    v-model:value="formState.responsibility"
                    placeholder="请输入岗位职责"
                    :rows="3"
                    :maxlength="2000"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="24">
                <a-form-item label="备注">
                  <a-textarea
                    v-model:value="formState.remark"
                    placeholder="请输入备注"
                    :rows="2"
                    :maxlength="500"
                  />
                </a-form-item>
              </a-col>
            </a-row>
          </FormSection>
        </a-form>

        <template #footer>
          <a-space>
            <a-button @click="formOpen = false">
              取消
            </a-button>
            <a-button
              type="primary"
              :loading="saving"
              @click="handleSave"
            >
              保存
            </a-button>
          </a-space>
        </template>
      </a-drawer>

      <!-- ═══ 页面配置（查询条件 / 功能按钮） ═══ -->
      <PageConfigPanel
        :open="showPageConfig"
        :query-fields-config="queryFields"
        :function-buttons-config="functionButtons"
        :default-query-fields-config="DEFAULT_QUERY_FIELDS"
        :default-function-buttons-config="DEFAULT_FUNCTION_BUTTONS"
        storage-key="hr-position-page-config"
        hide-print-config
        @update:open="showPageConfig = $event"
        @change="handlePageConfigChange"
      />
    </PageContainer>
    <!-- 打印：结果集打印 -->
    <PrintDialog
      ref="printDialogRef"
      page-code="hr-organization-position-list"
      :print-data="printData"
    />
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted, onBeforeUnmount } from 'vue'
import { message, Modal } from 'ant-design-vue'
import dayjs from 'dayjs'
import {
  PlusOutlined,
  ReloadOutlined,
  PrinterOutlined,
  DownloadOutlined,
  SettingOutlined,
} from '@ant-design/icons-vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import CategoryListLayout from '@/components/CategoryListLayout/CategoryListLayout.vue'
import BillDetailTable from '@/components/BillFormPage/BillDetailTable/index.vue'
import type { DetailColumnConfig } from '@/components/BillFormPage/BillDetailTable/types'
import StandardPagination from '@/components/Pagination/Pagination.vue'
import PageConfigPanel from '@/components/PageConfigPanel/index.vue'
import FormSection from '@/components/FormSection/index.vue'
import { departmentApi } from '@/api/department'
import { hrPositionApi, POSITION_LEVEL_MAP, type HrPosition } from '@/api/hr'
import PrintDialog from '@/components/PrintDialog/index.vue'
import { useListPrint } from '@/composables/useListPrint'
import type { RuleObject } from 'ant-design-vue/es/form'

defineOptions({ name: 'HrPositionList' })

// ═══ 状态 ═══
const loading = ref(false)
const exporting = ref(false)
const saving = ref(false)
const tableData = ref<HrPosition[]>([])
const pagination = reactive({ current: 1, pageSize: 20, total: 0 })

const levelOptions = Object.entries(POSITION_LEVEL_MAP).map(([k, v]) => ({ label: v, value: Number(k) }))
const statusOptions = [
  { label: '启用', value: 1 },
  { label: '停用', value: 0 },
]

// ═══ 数据表列（默认显示 11 列 + 序号；3 列默认隐藏） ═══
const columns: DetailColumnConfig[] = [
  { key: 'rowNo', title: '', type: 'rowNo', width: 40, fixed: 'left' },
  { key: 'positionCode', title: '岗位编码', type: 'input', width: 140 },
  { key: 'positionName', title: '岗位名称', type: 'slot', slotName: 'nameCell', width: 160 },
  { key: 'deptName', title: '部门', type: 'input', width: 140 },
  { key: 'positionLevel', title: '岗位级别', type: 'slot', slotName: 'levelCell', width: 100 },
  { key: 'quotaCount', title: '编制人数', type: 'input', width: 100, align: 'right' },
  { key: 'currentCount', title: '在岗人数', type: 'input', width: 100, align: 'right' },
  { key: 'vacancy', title: '空缺', type: 'slot', slotName: 'vacancyCell', width: 90, align: 'right' },
  { key: 'overQuota', title: '是否超编', type: 'slot', slotName: 'overQuotaCell', width: 100 },
  { key: 'status', title: '状态', type: 'slot', slotName: 'statusCell', width: 90 },
  { key: 'action', title: '操作', type: 'action', slotName: 'actionCell', width: 130, fixed: 'right' },
  // ── 默认隐藏 ──
  { key: 'sort', title: '排序', type: 'input', width: 80, defaultHidden: true },
  { key: 'responsibility', title: '岗位职责', type: 'input', width: 240, defaultHidden: true },
  { key: 'remark', title: '备注', type: 'input', width: 200, defaultHidden: true },
]

// ═══ 查询条件 ═══
const searchForm = reactive({
  positionCode: '',
  positionName: '',
  positionLevel: undefined as number | undefined,
  status: undefined as number | undefined,
})

// ═══ 部门分类树（数据源 sys_department，HR 只读） ═══
const ROOT_DEPT_ID = '0'
const selectedDeptId = ref<string | number>(ROOT_DEPT_ID)
const categoryTreeData = ref<any[]>([])
const deptNodes = ref<any[]>([])
const categoryLoading = ref(false)
const expandedKeys = ref<(string | number)[]>([])
const deptMap = ref<Record<string, string>>({})

const currentDeptPath = computed(() => {
  if (String(selectedDeptId.value) === ROOT_DEPT_ID) return '全部部门'
  return deptMap.value[String(selectedDeptId.value)] || '全部部门'
})
// 表单里的「所属部门」不提供「全部部门」伪根节点
const deptTreeSelectData = computed(() => deptNodes.value)

function flattenDept(nodes: any[], map: Record<string, string>) {
  for (const n of nodes || []) {
    map[String(n.id)] = n.categoryName
    if (n.children?.length) flattenDept(n.children, map)
  }
}

async function loadDeptTree() {
  categoryLoading.value = true
  try {
    const res: any = await departmentApi.getTree()
    const list: any[] = Array.isArray(res) ? res : res?.data || []
    // 递归映射：子节点同样需要 departmentName → categoryName（否则下级全是空白节点）
    const mapDeptTree = (nodes: any[]): any[] => (nodes || []).map((d: any) => ({
      id: d.id,
      categoryName: d.departmentName,
      children: mapDeptTree(d.children),
    }))
    const mapped = mapDeptTree(list)
    deptNodes.value = mapped
    categoryTreeData.value = [{ id: ROOT_DEPT_ID, categoryName: '全部部门', children: mapped }]
    const map: Record<string, string> = {}
    flattenDept(mapped, map)
    deptMap.value = map
    expandedKeys.value = [ROOT_DEPT_ID]
  } catch (error) {
    console.warn('[职位管理] 部门树加载失败', error)
    deptNodes.value = []
    categoryTreeData.value = [{ id: ROOT_DEPT_ID, categoryName: '全部部门' }]
  } finally {
    categoryLoading.value = false
  }
}

function handleDeptSelect(keys: any[]) {
  const key = keys?.[0]
  selectedDeptId.value = key === undefined || key === null ? ROOT_DEPT_ID : key
  handleSearch()
}

function handleDeptExpand(keys: any[]) {
  expandedKeys.value = keys || []
}

// ═══ 数据加载 ═══
function buildParams(): Record<string, any> {
  const params: Record<string, any> = {
    pageNum: pagination.current,
    pageSize: pagination.pageSize,
  }
  if (String(selectedDeptId.value) !== ROOT_DEPT_ID) params.deptId = selectedDeptId.value
  if (searchForm.positionCode) params.positionCode = searchForm.positionCode.trim()
  if (searchForm.positionName) params.positionName = searchForm.positionName.trim()
  if (searchForm.positionLevel !== undefined) params.positionLevel = searchForm.positionLevel
  if (searchForm.status !== undefined) params.status = searchForm.status
  return params
}

async function fetchList() {
  loading.value = true
  try {
    const res: any = await hrPositionApi.page(buildParams())
    tableData.value = res?.records || []
    pagination.total = Number(res?.total) || 0
  } catch (error: any) {
    console.error('[职位管理] 加载列表失败', error)
    message.error(error?.response?.data?.message || '加载列表失败')
    tableData.value = []
    pagination.total = 0
  } finally {
    loading.value = false
  }
}

function handleSearch() {
  pagination.current = 1
  fetchList()
}

function handleReset() {
  searchForm.positionCode = ''
  searchForm.positionName = ''
  searchForm.positionLevel = undefined
  searchForm.status = undefined
  handleSearch()
}

function handlePageChange(page: number, pageSize: number) {
  pagination.current = page
  pagination.pageSize = pageSize
  fetchList()
}

// ═══ 展示辅助 ═══
function textOf(map: Record<any, string>, value: any): string {
  if (value === null || value === undefined) return '-'
  return map[value] || '-'
}

/** 空缺 = 编制人数 - 在岗人数（负数按 0 显示） */
function vacancyOf(record: any): number {
  return Math.max(0, (record?.quotaCount || 0) - (record?.currentCount || 0))
}

// ═══ 岗位表单 ═══
const formOpen = ref(false)
const formRef = ref()
const emptyForm = () => ({
  id: null as number | string | null,
  positionCode: '',
  positionName: '',
  // deptId 是后端 Long 序列化的字符串（雪花 ID 超 2^53），放宽为 string 以免 Number() 丢精度
  deptId: undefined as number | string | undefined,
  positionLevel: 3 as number,
  quotaCount: 1 as number,
  currentCount: 0 as number,
  sort: 0 as number,
  status: 1 as number,
  responsibility: '',
  remark: '',
})
const formState = reactive(emptyForm())

const rules: Record<string, RuleObject | RuleObject[]> = {
  positionName: [{ required: true, message: '请输入岗位名称', trigger: 'blur' }],
}

function resetForm() {
  Object.assign(formState, emptyForm())
}

async function handleAdd() {
  resetForm()
  // 列表左树已选部门时作为默认所属部门
  if (String(selectedDeptId.value) !== ROOT_DEPT_ID) formState.deptId = selectedDeptId.value
  formOpen.value = true
  // 编码留空由后端生成，这里预取号段做提示（失败不阻塞）
  try {
    const code: any = await hrPositionApi.nextCode()
    if (!formState.positionCode && code) formState.positionCode = String(code)
  } catch (error) {
    console.warn('[职位管理] 号段获取失败，保存时由后端自动生成', error)
  }
}

async function handleEdit(record: HrPosition) {
  resetForm()
  formOpen.value = true
  try {
    const detail: any = await hrPositionApi.getById(record.id)
    const row: any = detail || record
    formState.id = row.id
    formState.positionCode = row.positionCode || ''
    formState.positionName = row.positionName || ''
    formState.deptId = row.deptId ?? undefined
    formState.positionLevel = row.positionLevel ?? 3
    formState.quotaCount = row.quotaCount ?? 0
    formState.currentCount = row.currentCount ?? 0
    formState.sort = row.sort ?? 0
    formState.status = row.status ?? 1
    formState.responsibility = row.responsibility || ''
    formState.remark = row.remark || ''
  } catch (error: any) {
    message.error(error?.response?.data?.message || '加载岗位详情失败')
  }
}

async function handleSave() {
  try {
    await formRef.value?.validate()
  } catch {
    return
  }
  const payload = {
    positionCode: formState.positionCode?.trim() || null,
    positionName: formState.positionName.trim(),
    deptId: formState.deptId ?? null,
    positionLevel: formState.positionLevel ?? 3,
    quotaCount: formState.quotaCount ?? 0,
    sort: formState.sort ?? 0,
    status: formState.status ?? 1,
    responsibility: formState.responsibility || null,
    remark: formState.remark || null,
  }
  saving.value = true
  try {
    if (formState.id) {
      await hrPositionApi.update(formState.id, payload)
      message.success('修改成功')
    } else {
      await hrPositionApi.create(payload)
      message.success('新增成功')
    }
    formOpen.value = false
    fetchList()
  } catch (error: any) {
    message.error(error?.response?.data?.message || '保存失败')
  } finally {
    saving.value = false
  }
}

// ═══ 删除（后端在有在岗员工时拒绝并返回明确 message） ═══
function handleDelete(record: HrPosition) {
  Modal.confirm({
    title: '确认删除',
    content: `确定要删除岗位「${record.positionName}」吗？删除后不再出现在台账中。`,
    okText: '确认删除',
    okType: 'danger',
    onOk: async () => {
      try {
        await hrPositionApi.remove(record.id)
        message.success('删除成功')
        fetchList()
      } catch (error: any) {
        message.error(error?.response?.data?.message || '删除失败')
      }
    },
  })
}

// ═══ 打印（结果集打印）：岗位台账 ═══
// 原先是自己拼 HTML + 浏览器打印，现在交给 PrintDialog：列与行由页面给，模板负责版式。
// 打印列与原来的表格逐列对齐（# 行号、级别中文、空缺/超编口径都在 formatter 里还原）。
const printColumns: any[] = [
  { title: '#', key: '__seq', width: 40, align: 'center' },
  { title: '岗位编码', key: 'positionCode' },
  { title: '岗位名称', key: 'positionName' },
  { title: '部门', key: 'deptName', formatter: (v: any) => v || '' },
  { title: '岗位级别', key: 'positionLevel', formatter: (_v: any, r: any) => POSITION_LEVEL_MAP[r.positionLevel] || '' },
  { title: '编制人数', key: 'quotaCount', formatter: (_v: any, r: any) => r.quotaCount ?? 0 },
  { title: '在岗人数', key: 'currentCount', formatter: (_v: any, r: any) => r.currentCount ?? 0 },
  { title: '空缺', key: 'vacancy', formatter: (_v: any, r: any) => vacancyOf(r) },
  { title: '是否超编', key: 'overQuota', formatter: (_v: any, r: any) => (r.overQuota ? '超编' : '正常') },
  { title: '状态', key: 'status', formatter: (v: any) => (v === 1 ? '启用' : '停用') },
]

/** 可打印行（去掉树形占位行）——标题里的记录数与表格行同源 */
function printableRows(): any[] {
  return (tableData.value || []).filter((r: any) => !r.__ghost)
}

const { printDialogRef, printData, handlePrint } = useListPrint({
  useDataColumns: true,
  pageCode: 'hr-organization-position-list',
  // 原打印抬头的「部门/记录数」元信息行并入标题；打印时间由引擎按本次打印时间给
  title: () => `岗位台账（部门：${currentDeptPath.value}，记录数：${printableRows().length}）`,
  columns: () => printColumns,
  rows: () => printableRows().map((r: any, i: number) => ({ ...r, __seq: i + 1 })),
  emptyTip: '没有可打印的数据',
})

function handleF8Key(e: KeyboardEvent) {
  if ((e.key === 'F8' || e.code === 'F8') && !e.ctrlKey && !e.altKey && !e.metaKey) {
    e.preventDefault()
    handlePrint()
  }
}

// ═══ 导出（CSV，全量按当前筛选） ═══
async function handleExport() {
  exporting.value = true
  try {
    const params = buildParams()
    delete params.pageNum
    delete params.pageSize
    // 后端单次 pageSize 上限将收紧到 500，改为翻页循环累积导出（500×20 与原 10000 上限等价）
    const PAGE_SIZE = 500
    const MAX_PAGES = 20
    const rows: HrPosition[] = []
    for (let page = 1; page <= MAX_PAGES; page++) {
      const res: any = await hrPositionApi.page({ ...params, pageNum: page, pageSize: PAGE_SIZE })
      const records: HrPosition[] = res?.records || []
      rows.push(...records)
      const total = Number(res?.total) || 0
      if (records.length < PAGE_SIZE || rows.length >= total) break
    }
    if (!rows.length) {
      message.warning('没有可导出的数据')
      return
    }
    const header = ['岗位编码', '岗位名称', '部门', '岗位级别', '编制人数', '在岗人数', '空缺', '是否超编', '排序', '状态', '岗位职责', '备注']
    const lines = rows.map(r => [
      r.positionCode, r.positionName, r.deptName,
      POSITION_LEVEL_MAP[r.positionLevel] || '', r.quotaCount ?? 0, r.currentCount ?? 0,
      vacancyOf(r), r.overQuota ? '超编' : '正常', r.sort ?? 0, r.status === 1 ? '启用' : '停用',
      r.responsibility, r.remark,
    ].map(cell => `"${String(cell ?? '').replace(/"/g, '""')}"`).join(','))
    const csv = `\uFEFF${header.join(',')}\n${lines.join('\n')}`
    const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' })
    const url = window.URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `岗位台账_${dayjs().format('YYYYMMDD_HHmmss')}.csv`
    a.click()
    window.URL.revokeObjectURL(url)
    message.success(`导出成功，共 ${rows.length} 条`)
  } catch (error: any) {
    message.error(error?.response?.data?.message || '导出失败')
  } finally {
    exporting.value = false
  }
}

// ═══ 页面配置 ═══
interface QueryFieldSetting { key: string; label: string; visible: boolean }
interface FunctionButtonSetting { key: string; label: string; enabled: boolean }

const DEFAULT_QUERY_FIELDS: QueryFieldSetting[] = [
  { key: 'positionCode', label: '岗位编码', visible: true },
  { key: 'positionName', label: '岗位名称', visible: true },
  { key: 'positionLevel', label: '岗位级别', visible: true },
  { key: 'status', label: '状态', visible: true },
]

const DEFAULT_FUNCTION_BUTTONS: FunctionButtonSetting[] = [
  { key: 'add', label: '新增岗位', enabled: true },
  { key: 'refresh', label: '刷新', enabled: true },
  { key: 'printF8', label: '打印(F8)', enabled: true },
  { key: 'export', label: '导出', enabled: true },
]

const queryFields = ref<QueryFieldSetting[]>(DEFAULT_QUERY_FIELDS.map(f => ({ ...f })))
const functionButtons = ref<FunctionButtonSetting[]>(DEFAULT_FUNCTION_BUTTONS.map(f => ({ ...f })))
const showPageConfig = ref(false)

function isQueryVisible(key: string): boolean {
  const hit = queryFields.value.find(f => f.key === key)
  return hit ? hit.visible : false
}

function isButtonEnabled(key: string): boolean {
  const hit = functionButtons.value.find(b => b.key === key)
  return hit ? hit.enabled : false
}

function handlePageConfigChange(config: { queryFields: QueryFieldSetting[]; functionButtons: FunctionButtonSetting[] }) {
  if (config?.queryFields) queryFields.value = config.queryFields.map(f => ({ ...f }))
  if (config?.functionButtons) functionButtons.value = config.functionButtons.map(b => ({ ...b }))
}

function handleError(error: Error) {
  console.error('[职位管理] 页面错误', error)
  message.error(`页面错误: ${error.message}`)
}

// ═══ 初始化 ═══
onMounted(() => {
  loadDeptTree()
  fetchList()
  window.addEventListener('keydown', handleF8Key)
})
onBeforeUnmount(() => window.removeEventListener('keydown', handleF8Key))
</script>

<style scoped>
.search-area { padding: 8px 16px; background: var(--surface); border-bottom: 1px solid var(--border-subtle); flex-shrink: 0; }
.search-row { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.search-item { display: flex; align-items: center; gap: 6px; }
.search-label { font-size: 13px; color: var(--text-2); white-space: nowrap; }
/* 必须是 flex 纵向容器：BillDetailTable 根元素为 flex:1，父级非 flex 时表格高度会塌陷为 0 */
.table-area { flex: 1; min-height: 0; overflow: hidden; display: flex; flex-direction: column; }
.cell-link { color: var(--brand-500); cursor: pointer; }
.cell-link:hover { text-decoration: underline; }
.readonly-text { color: var(--text-1); }

.btn-add { background: var(--accent-orange-700) !important; border-color: var(--accent-orange-700) !important; }
.btn-add:hover { background: var(--accent-orange-800) !important; border-color: var(--accent-orange-600) !important; }

:deep(.ant-input-sm),
:deep(.ant-input-number-sm),
:deep(.ant-select-single.ant-select-sm .ant-select-selector),
:deep(.ant-picker-small),
:deep(.ant-btn-sm) { height: 28px; line-height: 28px; }
</style>
