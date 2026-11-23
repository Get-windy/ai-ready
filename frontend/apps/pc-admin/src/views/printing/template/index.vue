<template>
  <PageContainer full-height>
    <template #header>
      <div class="template-page-header">
        <div class="template-page-header-left">
          <a-breadcrumb>
            <a-breadcrumb-item>
              <router-link to="/">
                首页
              </router-link>
            </a-breadcrumb-item>
            <a-breadcrumb-item>打印管理</a-breadcrumb-item>
            <a-breadcrumb-item>打印模板</a-breadcrumb-item>
          </a-breadcrumb>
          <h2 class="template-page-header-title">
            打印模板
          </h2>
        </div>
        <div class="template-page-header-right">
          <span
            v-if="lastUpdateTime"
            class="update-time"
          >更新于 {{ lastUpdateTime }}</span>
          <span
            v-if="autoRefreshCountdown > 0"
            class="auto-refresh-badge"
          >
            <SyncOutlined /> {{ autoRefreshCountdown }}s
          </span>
          <a-button
            size="small"
            :loading="refreshLoading"
            @click="debounceClick('refresh', fetchData)()"
          >
            <template #icon>
              <ReloadOutlined />
            </template>
            刷新
          </a-button>
          <span class="shortcut-hints">
            <span class="shortcut-hint"><kbd>Ctrl+R</kbd> 刷新</span>
            <span class="shortcut-hint"><kbd>Ctrl+N</kbd> 新增</span>
            <span class="shortcut-hint"><kbd>F5</kbd> 刷新</span>
          </span>
          <a-button
            size="small"
            :loading="seeding"
            type="primary"
            @click="openSeedModal"
          >
            <template #icon>
              <PrinterOutlined />
            </template>
            初始化模板
          </a-button>
        </div>
      </div>
    </template>

    <ErrorBoundary>
      <div class="template-management">
        <a-alert
          type="info"
          show-icon
          style="margin: 0 0 12px"
          message="系统为每个业务单据预置了默认模板：租户首次打印时会自动复制一份到本租户；之后可复制、修改、新建自己的模板，所有改动仅影响当前租户。"
        />
        <BillTableList
          ref="tableRef"
          :columns="vxeColumns"
          :data-source="tableDataSource"
          :loading="loading"
          :pagination="pagination"
          :row-key="'templateId'"
          :filter-fields="filterFields"
          :show-search="false"
          :selectable="true"
          add-text="新增模板"
          :min-empty-rows="12"
          @add="handleAdd"
          @edit="handleEdit"
          @delete="handleDeleteConfirm"
          @batch-delete="handleBatchDelete"
          @refresh="debounceClick('refresh', fetchData)()"
          @page-change="handlePageChange"
          @filter-change="handleFilterChange"
          @selection-change="setSelectedRowKeys"
        >
          <template #toolbar-actions>
            <a-tooltip title="当前筛选条件已应用">
              <span
                v-if="hasActiveFilter"
                class="active-filter-badge"
              >
                <FilterOutlined /> 筛选中
              </span>
            </a-tooltip>
            <a-button
              size="small"
              @click="handleExport"
            >
              <template #icon>
                <DownloadOutlined />
              </template>
              导出
            </a-button>
            <a-button
              size="small"
              @click="openImportModal"
            >
              <template #icon>
                <UploadOutlined />
              </template>
              导入
            </a-button>
            <a-button
              size="small"
              @click="goAudit"
            >
              <template #icon>
                <AuditOutlined />
              </template>
              打印审计
            </a-button>
          </template>

          <template #pageCodeCell="{ record }">
            <a-tag color="blue">
              {{ record.pageCode }}
            </a-tag>
          </template>

          <template #sceneCell="{ record }">
            <a-tag :color="sceneColorMap[record.scene] || 'default'">
              {{ sceneLabelMap[record.scene] || record.scene || '单据' }}
            </a-tag>
          </template>

          <template #modeCell="{ record }">
            <a-tag :color="record.templateMode === 'LABEL' ? 'purple' : 'geekblue'">
              {{ modeLabelMap[record.templateMode] || record.templateMode || '整页' }}
            </a-tag>
          </template>

          <template #statusCell="{ record }">
            <a-tag :color="statusColorMap[record.status] || 'default'">
              {{ statusLabelMap[record.status] || '未知' }}
            </a-tag>
          </template>

          <template #action="{ record }">
            <a-space>
              <a-button
                v-permission="'print:template:update'"
                type="link"
                size="small"
                @click="handleEdit(record)"
              >
                编辑
              </a-button>
              <a-button
                v-if="record.status === 'DRAFT'"
                v-permission="'print:template:publish'"
                type="link"
                size="small"
                :style="{ color: '#52c41a' }"
                @click="handlePublish(record)"
              >
                发布
              </a-button>
              <a-button
                v-permission="'print:template:copy'"
                type="link"
                size="small"
                @click="handleCopy(record)"
              >
                复制
              </a-button>
              <a-button
                v-permission="'print:template:list'"
                type="link"
                size="small"
                @click="openVersionDrawer(record)"
              >
                版本
              </a-button>
              <a-button
                v-permission="'print:template:delete'"
                type="link"
                size="small"
                danger
                @click="handleDeleteConfirm(record)"
              >
                删除
              </a-button>
            </a-space>
          </template>

          <template #empty>
            <a-empty
              v-if="!hasError"
              description="暂无模板数据"
            />
            <a-result
              v-else
              status="error"
              title="数据加载失败"
            >
              <template #extra>
                <a-button
                  type="primary"
                  @click="debounceClick('refresh', fetchData)()"
                >
                  <template #icon>
                    <ReloadOutlined />
                  </template>
                  重新加载
                </a-button>
              </template>
            </a-result>
          </template>
        </BillTableList>

        <!-- 模板表单弹窗 -->
        <FullScreenDetail
          :visible="modalVisible"
          :title="modalTitle"
          :save-loading="modalLoading"
          :show-save-and-new="!isEdit"
          @save="handleModalOk"
          @close="handleFormClose"
          @save-and-new="handleFormSaveAndNew"
        >
          <a-form
            ref="formRef"
            :model="formState"
            :rules="formRules"
            :label-col="{ span: 6 }"
            :wrapper-col="{ span: 16 }"
          >
            <a-form-item
              label="模板名称"
              name="templateName"
            >
              <a-input
                v-model:value="formState.templateName"
                placeholder="请输入模板名称，如 出库单模板"
              />
            </a-form-item>

            <a-form-item
              label="页面编码"
              name="pageCode"
            >
              <a-input
                v-model:value="formState.pageCode"
                placeholder="请输入页面编码，如 order.invoice"
                :disabled="isEdit"
              />
            </a-form-item>

            <a-form-item
              label="打印场景"
              name="scene"
            >
              <a-select
                v-model:value="formState.scene"
                :options="sceneOptions"
                @change="handleSceneChange"
              />
            </a-form-item>

            <a-form-item
              label="渲染模式"
              name="templateMode"
            >
              <!-- 模式由场景推导：DOC → PAGE；标签场景 → LABEL（后端同一规则） -->
              <a-select
                v-model:value="formState.templateMode"
                :options="templateModeOptions"
                disabled
              />
            </a-form-item>

            <a-form-item
              label="纸张大小"
              name="paperSize"
            >
              <a-select
                v-model:value="formState.paperSize"
                :options="paperSizeOptions"
                @change="handlePaperSizeChange"
              />
            </a-form-item>

            <template v-if="formState.paperSize === 'CUSTOM'">
              <a-form-item
                label="纸张宽度(mm)"
                name="paperWidth"
              >
                <a-input-number
                  v-model:value="formState.paperWidth"
                  :min="1"
                  :max="2000"
                  :precision="0"
                  placeholder="宽度"
                  style="width: 100%"
                />
              </a-form-item>

              <a-form-item
                label="纸张高度(mm)"
                name="paperHeight"
              >
                <a-input-number
                  v-model:value="formState.paperHeight"
                  :min="1"
                  :max="2000"
                  :precision="0"
                  placeholder="高度"
                  style="width: 100%"
                />
              </a-form-item>

              <div style="margin: -8px 0 16px;">
                <span style="color: var(--text-4); font-size: 12px; margin-right: 8px;">常用针式规格：</span>
                <a-tag
                  v-for="preset in stitchingPaperPresets"
                  :key="preset.label"
                  style="cursor: pointer"
                  @click="applyPaperPreset(preset)"
                >
                  {{ preset.label }}
                </a-tag>
              </div>
            </template>

            <a-divider>页面边距 (mm)</a-divider>

            <a-row :gutter="16">
              <a-col :span="12">
                <a-form-item
                  label="上边距"
                  name="marginTop"
                  :label-col="{ span: 10 }"
                  :wrapper-col="{ span: 14 }"
                >
                  <a-input-number
                    v-model:value="formState.marginTop"
                    :min="0"
                    :max="200"
                    :precision="1"
                    placeholder="0"
                    style="width: 100%"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="12">
                <a-form-item
                  label="下边距"
                  name="marginBottom"
                  :label-col="{ span: 10 }"
                  :wrapper-col="{ span: 14 }"
                >
                  <a-input-number
                    v-model:value="formState.marginBottom"
                    :min="0"
                    :max="200"
                    :precision="1"
                    placeholder="0"
                    style="width: 100%"
                  />
                </a-form-item>
              </a-col>
            </a-row>

            <a-row :gutter="16">
              <a-col :span="12">
                <a-form-item
                  label="左边距"
                  name="marginLeft"
                  :label-col="{ span: 10 }"
                  :wrapper-col="{ span: 14 }"
                >
                  <a-input-number
                    v-model:value="formState.marginLeft"
                    :min="0"
                    :max="200"
                    :precision="1"
                    placeholder="0"
                    style="width: 100%"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="12">
                <a-form-item
                  label="右边距"
                  name="marginRight"
                  :label-col="{ span: 10 }"
                  :wrapper-col="{ span: 14 }"
                >
                  <a-input-number
                    v-model:value="formState.marginRight"
                    :min="0"
                    :max="200"
                    :precision="1"
                    placeholder="0"
                    style="width: 100%"
                  />
                </a-form-item>
              </a-col>
            </a-row>

            <a-divider>套打偏移 (mm)</a-divider>
            <a-row :gutter="16">
              <a-col :span="12">
                <a-form-item
                  label="水平偏移"
                  name="offsetX"
                  :label-col="{ span: 10 }"
                  :wrapper-col="{ span: 14 }"
                >
                  <a-input-number
                    v-model:value="formState.offsetX"
                    :min="-50"
                    :max="50"
                    :precision="1"
                    placeholder="0"
                    style="width: 100%"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="12">
                <a-form-item
                  label="垂直偏移"
                  name="offsetY"
                  :label-col="{ span: 10 }"
                  :wrapper-col="{ span: 14 }"
                >
                  <a-input-number
                    v-model:value="formState.offsetY"
                    :min="-50"
                    :max="50"
                    :precision="1"
                    placeholder="0"
                    style="width: 100%"
                  />
                </a-form-item>
              </a-col>
            </a-row>
            <div style="margin: -8px 0 12px; color: var(--text-4); font-size: 12px;">
              针式打印机走纸有偏差时，用正负毫米值整体平移打印内容（预览与打印同时生效）
            </div>
          </a-form>
        </FullScreenDetail>

        <!-- 初始化内置模板（后端 seed，幂等） -->
        <a-modal
          v-model:open="seedModalVisible"
          title="初始化打印模板"
          ok-text="开始初始化"
          cancel-text="取消"
          :confirm-loading="seeding"
          @ok="handleSeedTemplates"
        >
          <a-alert
            type="info"
            show-icon
            message="平台内置模板按「页面 + 场景 + 模板名」幂等预置；已存在的同名模板默认跳过，不会覆盖租户自定义内容。"
          />
          <a-form
            layout="vertical"
            style="margin-top: 12px"
          >
            <a-form-item label="只初始化指定页面（可选）">
              <a-input
                v-model:value="seedPageCode"
                placeholder="留空表示全部页面，如 sale.outbound"
                allow-clear
              />
            </a-form-item>
            <a-form-item>
              <a-checkbox v-model:checked="seedOverwrite">
                覆盖已存在的同名模板内容（只更新模板正文与纸型，不改发布状态与默认标记）
              </a-checkbox>
            </a-form-item>
          </a-form>
          <a-alert
            v-if="seedReport"
            type="success"
            show-icon
            :message="`上次结果：新增 ${seedReport.inserted}、更新 ${seedReport.updated}、跳过 ${seedReport.skipped}、失败 ${seedReport.failed}（共 ${seedReport.total}）`"
          />
        </a-modal>

        <!-- 模板版本抽屉：列表 / 查看 / 回滚 / 手动快照 -->
        <a-drawer
          v-model:open="versionDrawerVisible"
          title="模板版本"
          width="760"
          :destroy-on-close="true"
        >
          <template #extra>
            <a-button
              size="small"
              :loading="versionSnapshotLoading"
              @click="handleSnapshotVersion"
            >
              创建快照
            </a-button>
          </template>
          <div
            v-if="versionTemplateName"
            class="version-title"
          >
            当前模板：{{ versionTemplateName }}
          </div>
          <ArVxeTable
            :columns="versionColumns"
            :data-source="versions"
            :loading="versionLoading"
            :pagination="false"
            row-key="versionId"
            size="small"
           :scroll="{ x: 'max-content' }">
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'action'">
                <a-space>
                  <a-button
                    type="link"
                    size="small"
                    @click="viewVersion(record)"
                  >
                    查看
                  </a-button>
                  <a-button
                    type="link"
                    size="small"
                    danger
                    @click="rollbackVersion(record)"
                  >
                    回滚
                  </a-button>
                </a-space>
              </template>
            </template>
          </ArVxeTable>
        </a-drawer>

        <!-- 版本正文查看 -->
        <a-modal
          v-model:open="versionDetailVisible"
          :title="versionDetailTitle"
          :footer="null"
          width="820"
        >
          <pre class="version-json">{{ versionJsonText }}</pre>
        </a-modal>

        <!-- 导入模板 -->
        <a-modal
          v-model:open="importModalVisible"
          title="导入打印模板"
          ok-text="开始导入"
          cancel-text="取消"
          :confirm-loading="importing"
          @ok="handleImport"
        >
          <a-form layout="vertical">
            <a-form-item label="冲突策略">
              <a-radio-group v-model:value="importStrategy">
                <a-radio value="skip">
                  跳过重名
                </a-radio>
                <a-radio value="overwrite">
                  覆盖重名
                </a-radio>
                <a-radio value="rename">
                  重名改名新建
                </a-radio>
              </a-radio-group>
            </a-form-item>
            <a-form-item label="模板 JSON">
              <div style="margin-bottom: 8px">
                <a-button
                  size="small"
                  @click="pickImportFile"
                >
                  从文件读取
                </a-button>
              </div>
              <a-textarea
                v-model:value="importJsonText"
                :rows="12"
                placeholder='支持单个模板对象或模板数组，如 {"pageCode":"sale.outbound","scene":"DOC","templateName":"销售出库单"}'
              />
            </a-form-item>
          </a-form>
          <a-alert
            v-if="importResult"
            type="success"
            show-icon
            :message="`导入完成：共 ${importResult.total} 条，新增 ${importResult.imported}、覆盖 ${importResult.updated}、跳过 ${importResult.skipped}、改名 ${importResult.renamed}`"
          />
        </a-modal>
      </div>
    </ErrorBoundary>
  </PageContainer>
</template>

<script setup lang="ts">
import ArVxeTable from '@/components/ArVxeTable/index.vue'
import { ref, reactive, computed, nextTick, onMounted, onUnmounted, h } from 'vue'
import { onBeforeRouteLeave, useRouter } from 'vue-router'
import { message, Modal } from 'ant-design-vue'
import type { FormInstance } from 'ant-design-vue'
import {
  SyncOutlined,
  ReloadOutlined,
  FilterOutlined,
  PrinterOutlined,
  DownloadOutlined,
  UploadOutlined,
  AuditOutlined,
} from '@ant-design/icons-vue'
import BillTableList, { type FilterField } from '@/components/BillTableList/BillTableList.vue'
import {
  printingApi,
  type PrintTemplateVO,
  type PrintTemplateCreateRequest,
  type PrintTemplateVersionVO,
  type PrintTemplateSeedReport,
  type PrintTemplateImportResult,
  type PrintTemplateImportStrategy,
  type PrintScene,
  type PrintTemplateMode,
} from '@/api/printing'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import FullScreenDetail from '@/components/FullScreenDetail/FullScreenDetail.vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'

// ═══════════════════════════════════════════════════════════════
// 常量定义
// ═══════════════════════════════════════════════════════════════

/**
 * 状态枚举映射。
 * ⚠️ 必须与后端 `SysPrintTemplate.status` 一致：该列是 varchar，
 * 后端写入 'DRAFT'（新建）/ 'PUBLISHED'（发布），**不是数字**。
 * 早先这里按 0/1/2 数字比对，导致状态列恒显示「未知」、发布按钮永不出现。
 */
const STATUS_MAP: Record<string, { label: string; color: string }> = {
  DRAFT: { label: '草稿', color: 'orange' },
  PUBLISHED: { label: '已发布', color: 'green' },
  DISABLED: { label: '已禁用', color: 'red' },
}

const statusLabelMap: Record<string, string> = {}
const statusColorMap: Record<string, string> = {}
for (const [key, val] of Object.entries(STATUS_MAP)) {
  statusLabelMap[key] = val.label
  statusColorMap[key] = val.color
}

/**
 * 打印场景：DOC 是单据整页，其余 6 个都是标签场景。
 * 一个 pageCode 允许存在多行模板（不同场景 / 同一场景多套规格）。
 */
const SCENE_MAP: Record<string, { label: string; color: string }> = {
  DOC: { label: '单据', color: 'blue' },
  BOX: { label: '装箱标签', color: 'green' },
  LOGISTICS: { label: '物流标签', color: 'cyan' },
  BARCODE: { label: '条码标签', color: 'purple' },
  COMBO_BARCODE: { label: '组合条码', color: 'geekblue' },
  BATCH_BARCODE: { label: '批次条码', color: 'orange' },
  LOCATION_BARCODE: { label: '库位条码', color: 'gold' },
}
const sceneLabelMap: Record<string, string> = {}
const sceneColorMap: Record<string, string> = {}
for (const [key, val] of Object.entries(SCENE_MAP)) {
  sceneLabelMap[key] = val.label
  sceneColorMap[key] = val.color
}
const sceneOptions = Object.entries(SCENE_MAP).map(([value, val]) => ({
  label: val.label,
  value,
}))

/** 渲染模式：DOC 只能整页，标签场景只能标签画布 */
const MODE_MAP: Record<string, string> = {
  PAGE: '整页',
  LABEL: '标签',
}
const modeLabelMap: Record<string, string> = { ...MODE_MAP }
const templateModeOptions = Object.entries(MODE_MAP).map(([value, label]) => ({
  label,
  value,
}))
/** 场景 → 模式（与后端 PrintTemplateScene 的推导规则一致） */
function modeForScene(scene: PrintScene): PrintTemplateMode {
  return scene === 'DOC' ? 'PAGE' : 'LABEL'
}

/** 纸张大小选项 */
const paperSizeOptions = [
  { label: 'A4 (210 x 297mm)', value: 'A4' },
  { label: 'A5 (148 x 210mm)', value: 'A5' },
  { label: '自定义', value: 'CUSTOM' },
]

/** 状态筛选选项 */
const statusFilterOptions = computed(() => [
  { label: '全部', value: undefined },
  ...Object.entries(STATUS_MAP).map(([key, val]) => ({
    label: val.label,
    value: key,
  })),
])

/** 场景筛选：DOC + 6 个标签场景 */
const sceneFilterOptions = [
  { label: '全部场景', value: undefined },
  ...sceneOptions,
]

/** 模式筛选：PAGE / LABEL */
const modeFilterOptions = [
  { label: '全部模式', value: undefined },
  ...templateModeOptions,
]

const router = useRouter()

/** 默认纸张尺寸 */
const PAPER_DIMENSIONS: Record<string, { width: number; height: number }> = {
  A4: { width: 210, height: 297 },
  A5: { width: 148, height: 210 },
}

// ═══════════════════════════════════════════════════════════════
// 状态
// ═══════════════════════════════════════════════════════════════

// 搜索表单
const searchForm = reactive({
  pageCode: undefined as string | undefined,
  scene: undefined as PrintScene | undefined,
  templateMode: undefined as PrintTemplateMode | undefined,
  status: undefined as string | undefined,
})

// 表格数据
const tableData = ref<PrintTemplateVO[]>([])
const loading = ref(false)
// ⚠️ 勾选必须回填到 .value：原先 `@selection-change` 里写的是 `selectedRowKeys = ids`
//    （给 const ref 本身赋值，TS 非法且运行期不生效）⇒ 勾选永远为空、工具栏「批量删除」
//    点了只提示"请先选择"。见 tools/audit-selection-binding.py
const selectedRowKeys = ref<number[]>([])
/** 勾选回填：模板中 ref 被 vue-tsc 视作已解包，`selectedRowKeys.value = ...` 在模板里类型不通过，故收敛为脚本方法（运行期等价） */
function setSelectedRowKeys(_rows: any, ids: any) {
  selectedRowKeys.value = (ids || []) as number[]
}
const lastUpdateTime = ref('')
const autoRefreshCountdown = ref(0)
const refreshLoading = ref(false)
const hasError = ref(false)
let refreshTimer: ReturnType<typeof setInterval> | null = null
let countdownTimer: ReturnType<typeof setInterval> | null = null

// ── 防抖工具 ──────────────────────────────────────────
const clickLocks = new Map<string, number>()
function debounceClick(key: string, fn: (...args: any[]) => any) {
  return (...args: any[]) => {
    if (clickLocks.get(key) && Date.now() - clickLocks.get(key)! < 5000) return
    clickLocks.set(key, Date.now())
    try {
      const result = fn(...args)
      if (result instanceof Promise) {
        result.finally(() => clickLocks.delete(key))
        setTimeout(() => clickLocks.delete(key), 5000)
      } else {
        setTimeout(() => clickLocks.delete(key), 300)
      }
    } catch {
      setTimeout(() => clickLocks.delete(key), 300)
    }
  }
}

// ── 数据源 ──────────────────────────────────────────
const tableDataSource = tableData

// 是否有激活的筛选条件
const hasActiveFilter = computed(() =>
  searchForm.pageCode !== undefined
  || searchForm.scene !== undefined
  || searchForm.templateMode !== undefined
  || searchForm.status !== undefined
)

// 分页
const pagination = reactive({
  current: 1,
  pageSize: 10,
  total: 0,
  showSizeChanger: true,
  showQuickJumper: true,
  showTotal: (total: number) => `共 ${total} 条`,
})

// 表格列
const vxeColumns = computed(() => [
  { field: 'templateName', title: '模板名称', width: 200, showOverflow: 'tooltip' },
  { field: 'pageCode', title: '页面编码', width: 140, slotName: 'pageCodeCell' },
  { field: 'scene', title: '场景', width: 110, slotName: 'sceneCell' },
  { field: 'templateMode', title: '模式', width: 90, slotName: 'modeCell' },
  { field: 'paperSize', title: '纸张大小', width: 100 },
  { field: 'status', title: '状态', width: 90, slotName: 'statusCell' },
  { field: 'version', title: '版本', width: 70, align: 'center' },
  { field: 'createdAt', title: '创建时间', width: 170 },
  { type: 'action', title: '操作', width: 320, fixed: 'right' },
])

// 筛选字段
const filterFields = computed<FilterField[]>(() => [
  {
    key: 'pageCode',
    label: '页面编码',
    type: 'input',
    placeholder: '请输入页面编码',
  },
  {
    key: 'scene',
    label: '场景',
    type: 'select',
    options: sceneFilterOptions,
    placeholder: '请选择场景',
  },
  {
    key: 'templateMode',
    label: '模式',
    type: 'select',
    options: modeFilterOptions,
    placeholder: '请选择模式',
  },
  {
    key: 'status',
    label: '状态',
    type: 'select',
    options: statusFilterOptions.value,
    placeholder: '请选择状态',
  },
])

// 弹窗
const modalVisible = ref(false)
const modalLoading = ref(false)
const seeding = ref(false)
const isEdit = ref(false)
const formRef = ref<FormInstance>()
const modalTitle = computed(() => (isEdit.value ? '编辑模板' : '新增模板'))

const formState = reactive({
  templateId: 0,
  templateName: '',
  pageCode: '',
  scene: 'DOC' as PrintScene,
  templateMode: 'PAGE' as PrintTemplateMode,
  templateJson: '',
  paperSize: 'A4',
  paperWidth: 210,
  paperHeight: 297,
  marginTop: 0,
  marginBottom: 0,
  marginLeft: 0,
  marginRight: 0,
  // 套打偏移：存在 template_json 顶层，渲染引擎据此整体平移内容
  offsetX: 0,
  offsetY: 0,
})

// ── 初始化模板（后端 seed）───────────────────────────
const seedModalVisible = ref(false)
const seedOverwrite = ref(false)
const seedPageCode = ref('')
const seedReport = ref<PrintTemplateSeedReport | null>(null)

// ── 模板版本 ────────────────────────────────────────
const versionDrawerVisible = ref(false)
const versionLoading = ref(false)
const versionSnapshotLoading = ref(false)
const versionTemplateId = ref<number | null>(null)
const versionTemplateName = ref('')
const versions = ref<PrintTemplateVersionVO[]>([])
const versionDetailVisible = ref(false)
const versionDetailTitle = ref('')
const versionJsonText = ref('')
const versionColumns = [
  { key: 'versionNo', dataIndex: 'versionNo', title: '版本', width: 80 },
  { key: 'status', dataIndex: 'status', title: '状态', width: 100 },
  { key: 'paperSize', dataIndex: 'paperSize', title: '纸张', width: 90 },
  { key: 'createdBy', dataIndex: 'createdBy', title: '操作人', width: 90 },
  { key: 'createdAt', dataIndex: 'createdAt', title: '创建时间', width: 170 },
  { key: 'action', title: '操作', width: 130 },
]

// ── 导入模板 ────────────────────────────────────────
const importModalVisible = ref(false)
const importing = ref(false)
const importStrategy = ref<PrintTemplateImportStrategy>('skip')
const importJsonText = ref('')
const importResult = ref<PrintTemplateImportResult | null>(null)

// ── 表单脏检测 ──────────────────────────────────────
const initialFormSnapshot = ref('')
let watchReady = false
const formDirty = computed(() => {
  if (!watchReady) return false
  return JSON.stringify(formState) !== initialFormSnapshot.value
})
function saveFormSnapshot() {
  initialFormSnapshot.value = JSON.stringify(formState)
}

// ── 离开守卫 ────────────────────────────────────────
onBeforeRouteLeave((to, from, next) => {
  if (!formDirty.value) { next(); return }
  Modal.confirm({
    title: '确认离开',
    content: '您有未保存的修改，确定要离开吗？',
    okText: '离开',
    cancelText: '继续编辑',
    onOk: () => next(),
    onCancel: () => next(false),
  })
})

// 表单校验规则
const validateCustomDimension = (_rule: any, value: number) => {
  if (formState.paperSize === 'CUSTOM' && (!value || value <= 0)) {
    return Promise.reject(new Error('请设置自定义纸张尺寸'))
  }
  return Promise.resolve()
}

const formRules: Record<string, any[]> = {
  templateName: [{ required: true, message: '请输入模板名称', trigger: 'blur' }],
  pageCode: [{ required: true, message: '请输入页面编码', trigger: 'blur' }],
  scene: [{ required: true, message: '请选择打印场景', trigger: 'change' }],
  templateMode: [{ required: true, message: '请选择渲染模式', trigger: 'change' }],
  paperSize: [{ required: true, message: '请选择纸张大小', trigger: 'change' }],
  paperWidth: [
    { required: true, message: '请输入纸张宽度', trigger: 'blur' },
    { validator: validateCustomDimension, trigger: 'blur' },
  ],
  paperHeight: [
    { required: true, message: '请输入纸张高度', trigger: 'blur' },
    { validator: validateCustomDimension, trigger: 'blur' },
  ],
  marginTop: [{ required: true, message: '请输入上边距', trigger: 'blur' }],
  marginBottom: [{ required: true, message: '请输入下边距', trigger: 'blur' }],
  marginLeft: [{ required: true, message: '请输入左边距', trigger: 'blur' }],
  marginRight: [{ required: true, message: '请输入右边距', trigger: 'blur' }],
}

// ═══════════════════════════════════════════════════════════════
// API 操作
// ═══════════════════════════════════════════════════════════════

/** 读 template_json 顶层的套打偏移 */
function readOffset(templateJson: string): { offsetX: number; offsetY: number } {
  try {
    const parsed = JSON.parse(templateJson || '{}')
    return { offsetX: Number(parsed.offsetX) || 0, offsetY: Number(parsed.offsetY) || 0 }
  } catch {
    return { offsetX: 0, offsetY: 0 }
  }
}

/** 把表单里的套打偏移写回 template_json；全为 0 时不写入，避免污染原有 JSON */
function applyOffset(templateJson: string): string {
  if (!formState.offsetX && !formState.offsetY) return templateJson
  try {
    const parsed = JSON.parse(templateJson || '{}')
    parsed.offsetX = formState.offsetX || 0
    parsed.offsetY = formState.offsetY || 0
    return JSON.stringify(parsed)
  } catch {
    return templateJson
  }
}

/** 构建创建/更新请求体 */
function buildCreateRequest(): PrintTemplateCreateRequest {
  return {
    pageCode: formState.pageCode,
    scene: formState.scene,
    templateMode: formState.templateMode,
    templateName: formState.templateName,
    templateJson: applyOffset(formState.templateJson),
    paperSize: formState.paperSize,
    paperWidth: formState.paperWidth,
    paperHeight: formState.paperHeight,
    // 后端请求体是四个平铺字段（不是嵌套 margins）
    marginTop: formState.marginTop,
    marginBottom: formState.marginBottom,
    marginLeft: formState.marginLeft,
    marginRight: formState.marginRight,
  }
}

// 数据加载
const fetchData = async () => {
  loading.value = true
  hasError.value = false
  try {
    const res = await printingApi.getTemplates({
      page: pagination.current,
      size: pagination.pageSize,
      pageCode: searchForm.pageCode,
      scene: searchForm.scene,
      templateMode: searchForm.templateMode,
      status: searchForm.status,
    })
    if (res) {
      tableData.value = res.records || []
      pagination.total = res.total || 0
    }
  } catch (error) {
    hasError.value = true
    tableData.value = []
    pagination.total = 0
    console.warn('[打印模板] 加载模板数据失败', error)
    message.error('加载模板数据失败')
  } finally {
    loading.value = false
    lastUpdateTime.value = new Date().toLocaleTimeString('zh-CN')
    refreshLoading.value = false
  }
}

// ── 事件处理 ────────────────────────────────────────

// 筛选变化
const handleFilterChange = (filters: Record<string, any>) => {
  if (Object.keys(filters).length === 0) {
    Object.assign(searchForm, {
      pageCode: undefined,
      scene: undefined,
      templateMode: undefined,
      status: undefined,
    })
  } else {
    Object.assign(searchForm, filters)
  }
  pagination.current = 1
  fetchData()
}

// 分页变化
const handlePageChange = (page: number, pageSize: number) => {
  pagination.current = page
  pagination.pageSize = pageSize
  fetchData()
}

/** 打开初始化模板弹窗（overwrite 与 pageCode 可选） */
function openSeedModal() {
  seedPageCode.value = ''
  seedOverwrite.value = false
  seedReport.value = null
  seedModalVisible.value = true
}

/**
 * 初始化内置模板：调用后端 seed 端点（幂等），不再由前端逐条创建。
 * 返回 created / updated / skipped / failed 统计并原样展示。
 */
const handleSeedTemplates = async () => {
  seeding.value = true
  try {
    const res: any = await printingApi.seedTemplates(
      seedOverwrite.value,
      seedPageCode.value.trim() || undefined,
    )
    const report: PrintTemplateSeedReport = res?.data || res || {
      total: 0, inserted: 0, updated: 0, skipped: 0, failed: 0, items: [],
    }
    seedReport.value = report
    // 弹窗保留，直接展示新增/更新/跳过/失败统计
    message.success(
      `模板初始化完成：新增 ${report.inserted}、更新 ${report.updated}、`
      + `跳过 ${report.skipped}、失败 ${report.failed}`
    )
    fetchData()
  } catch (err: any) {
    console.error('[打印模板] 初始化模板失败', err)
    message.error('初始化模板失败: ' + (err?.message || '未知错误'))
  } finally {
    seeding.value = false
  }
}

/** 跳转打印审计（独立页面，路由常驻） */
function goAudit() {
  router.push('/printing/audit')
}

/** 导出当前筛选条件命中的模板 */
async function handleExport() {
  try {
    const res: any = await printingApi.exportTemplates(
      searchForm.pageCode,
      searchForm.scene,
    )
    const payload = res?.data ?? res
    const items = Array.isArray(payload) ? payload : (payload ? [payload] : [])
    if (!items.length) {
      message.warning('当前筛选条件下没有可导出的模板')
      return
    }
    const json = JSON.stringify(payload, null, 2)
    const blob = new Blob([json], { type: 'application/json;charset=utf-8' })
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    const suffix = searchForm.pageCode || searchForm.scene || 'all'
    link.href = url
    link.download = `print-templates-${suffix}-${Date.now()}.json`
    document.body.appendChild(link)
    link.click()
    document.body.removeChild(link)
    URL.revokeObjectURL(url)
    message.success(`已导出 ${items.length} 套模板`)
  } catch (err: any) {
    message.error('导出失败：' + (err?.message || '未知错误'))
  }
}

/** 打开导入弹窗 */
function openImportModal() {
  importJsonText.value = ''
  importStrategy.value = 'skip'
  importResult.value = null
  importModalVisible.value = true
}

/** 从本地文件读取 JSON 到文本框 */
function pickImportFile() {
  const input = document.createElement('input')
  input.type = 'file'
  input.accept = 'application/json,.json'
  input.onchange = () => {
    const file = input.files?.[0]
    if (!file) return
    const reader = new FileReader()
    reader.onload = () => {
      importJsonText.value = String(reader.result || '')
    }
    reader.onerror = () => message.error('读取文件失败')
    reader.readAsText(file, 'utf-8')
  }
  input.click()
}

/** 提交导入（JSON 对象或数组 + 冲突策略） */
async function handleImport() {
  const text = importJsonText.value.trim()
  if (!text) {
    message.warning('请粘贴或选择要导入的模板 JSON')
    return
  }
  let payload: unknown
  try {
    payload = JSON.parse(text)
  } catch {
    message.error('JSON 格式不正确，请检查后再导入')
    return
  }
  importing.value = true
  try {
    const res: any = await printingApi.importTemplates(payload, importStrategy.value)
    const result: PrintTemplateImportResult = res?.data || res
    importResult.value = result
    importModalVisible.value = false
    message.success(
      `导入完成：共 ${result.total} 条，新增 ${result.imported}、覆盖 ${result.updated}、`
      + `跳过 ${result.skipped}、改名 ${result.renamed}`,
    )
    fetchData()
  } catch (err: any) {
    message.error('导入失败：' + (err?.message || '未知错误'))
  } finally {
    importing.value = false
  }
}

/** 打开版本抽屉 */
async function openVersionDrawer(record: PrintTemplateVO) {
  versionTemplateId.value = record.templateId
  versionTemplateName.value = record.templateName
  versionDrawerVisible.value = true
  await loadVersions()
}

async function loadVersions() {
  if (!versionTemplateId.value) return
  versionLoading.value = true
  try {
    const res: any = await printingApi.getTemplateVersions(versionTemplateId.value)
    versions.value = res?.data || res || []
  } catch (err: any) {
    versions.value = []
    message.error('加载模板版本失败：' + (err?.message || '未知错误'))
  } finally {
    versionLoading.value = false
  }
}

/** 手动创建快照 */
async function handleSnapshotVersion() {
  if (!versionTemplateId.value) return
  versionSnapshotLoading.value = true
  try {
    await printingApi.snapshotTemplate(versionTemplateId.value)
    message.success('快照创建成功')
    await loadVersions()
  } catch (err: any) {
    message.error('快照创建失败：' + (err?.message || '未知错误'))
  } finally {
    versionSnapshotLoading.value = false
  }
}

/** 查看版本正文（a-table 的 bodyCell 插槽把 record 推断成 Record<string, any>，此处显式收窄） */
async function viewVersion(record: PrintTemplateVersionVO | Record<string, any>) {
  if (!versionTemplateId.value) return
  try {
    const res: any = await printingApi.getTemplateVersion(
      versionTemplateId.value,
      record.versionNo,
    )
    const detail: PrintTemplateVersionVO = res?.data || res
    versionDetailTitle.value = `版本 v${detail.versionNo}`
    versionJsonText.value = detail.templateJson
      ? JSON.stringify(detail.templateJson, null, 2)
      : '该版本没有可解析的模板正文'
    versionDetailVisible.value = true
  } catch (err: any) {
    message.error('加载版本详情失败：' + (err?.message || '未知错误'))
  }
}

/** 回滚到指定版本 */
function rollbackVersion(record: PrintTemplateVersionVO | Record<string, any>) {
  if (!versionTemplateId.value) return
  Modal.confirm({
    title: '确认回滚',
    content: `确定回滚到版本 v${record.versionNo} 吗？回滚后会以该版本内容覆盖当前模板。`,
    okText: '回滚',
    okType: 'danger',
    cancelText: '取消',
    centered: true,
    async onOk() {
      try {
        await printingApi.rollbackTemplate(versionTemplateId.value!, record.versionNo)
        message.success('回滚成功')
        await loadVersions()
        fetchData()
      } catch (err: any) {
        message.error('回滚失败：' + (err?.message || '未知错误'))
      }
    },
  })
}

/** 场景切换：模式固定由场景推导，不允许手工改动 */
function handleSceneChange(scene: PrintScene) {
  formState.templateMode = modeForScene(scene)
}

// 新增
const handleAdd = () => {
  isEdit.value = false
  watchReady = false
  Object.assign(formState, {
    templateId: 0,
    templateName: '',
    pageCode: '',
    scene: 'DOC',
    templateMode: 'PAGE',
    templateJson: '',
    paperSize: 'A4',
    paperWidth: 210,
    paperHeight: 297,
    marginTop: 0,
    marginBottom: 0,
    marginLeft: 0,
    marginRight: 0,
    offsetX: 0,
    offsetY: 0,
  })
  modalVisible.value = true
  nextTick(() => {
    formRef.value?.clearValidate()
    saveFormSnapshot()
    watchReady = true
  })
}

// 编辑
const handleEdit = (record: PrintTemplateVO) => {
  isEdit.value = true
  watchReady = false
  Object.assign(formState, {
    templateId: record.templateId,
    templateName: record.templateName,
    pageCode: record.pageCode,
    scene: record.scene || 'DOC',
    templateMode: record.templateMode || modeForScene(record.scene || 'DOC'),
    templateJson: record.templateJson,
    paperSize: record.paperSize,
    paperWidth: record.paperWidth,
    paperHeight: record.paperHeight,
    marginTop: record.marginTop,
    marginBottom: record.marginBottom,
    marginLeft: record.marginLeft,
    marginRight: record.marginRight,
    ...readOffset(record.templateJson),
  })
  modalVisible.value = true
  nextTick(() => {
    formRef.value?.clearValidate()
    saveFormSnapshot()
    watchReady = true
  })
}

/**
 * 针式打印机常用连纸规格。
 * 走「自定义 + 毫米尺寸」而不是新增纸型枚举：数据库纸型 CHECK 只允许 A4/A5/CUSTOM，
 * 新增枚举名要连带改 DDL 与后端纸型表，而本机打印只需宽高就够。
 */
const stitchingPaperPresets = [
  { label: '针式 241×140 (两联)', width: 241, height: 140 },
  { label: '针式 241×93 (单联)', width: 241, height: 93 },
  { label: '针式 241×279 (等宽)', width: 241, height: 279 },
]

function applyPaperPreset(preset: { width: number; height: number }) {
  formState.paperWidth = preset.width
  formState.paperHeight = preset.height
  nextTick(() => formRef.value?.clearValidate(['paperWidth', 'paperHeight']))
}

// 纸张大小切换
const handlePaperSizeChange = (value: string) => {
  const dims = PAPER_DIMENSIONS[value]
  if (dims) {
    formState.paperWidth = dims.width
    formState.paperHeight = dims.height
  }
  // 清除自定义尺寸的验证错误
  nextTick(() => {
    formRef.value?.clearValidate(['paperWidth', 'paperHeight'])
  })
}

// 发布
const handlePublish = async (record: PrintTemplateVO) => {
  try {
    await printingApi.publishTemplate(record.templateId)
    message.success('模板发布成功')
    fetchData()
  } catch (err) {
    console.warn('[打印模板] 发布失败', err)
    message.error('发布失败')
  }
}

// 复制
const handleCopy = (record: PrintTemplateVO) => {
  let newName = `${record.templateName} - 副本`
  const inputStyle = {
    width: '100%',
    padding: '4px 11px',
    border: '1px solid #d9d9d9',
    borderRadius: '4px',
    height: '32px',
    fontSize: '14px',
    outline: 'none',
    boxSizing: 'border-box' as const,
  }

  Modal.confirm({
    title: '复制模板',
    content: h('div', [
      h('p', { style: 'margin-bottom: 8px; color: #666; font-size: 13px;' }, '请输入新模板名称：'),
      h('input', {
        style: inputStyle,
        value: newName,
        placeholder: '请输入模板名称',
        onInput: (e: any) => { newName = e.target.value },
      }),
    ]),
    async onOk() {
      if (!newName.trim()) {
        message.error('请输入模板名称')
        return Promise.reject()
      }
      try {
        await printingApi.copyTemplate(record.templateId, newName.trim())
        message.success('模板复制成功')
        fetchData()
      } catch (err) {
        console.warn('[打印模板] 复制失败', err)
        message.error('复制失败')
      }
    },
  })
}

// 删除
const handleDeleteConfirm = (record: PrintTemplateVO) => {
  Modal.confirm({
    title: '确认删除',
    content: `确定要删除模板 "${record.templateName}" 吗？此操作不可撤销。`,
    okText: '确认删除',
    okType: 'danger',
    cancelText: '取消',
    centered: true,
    async onOk() {
      try {
        await printingApi.deleteTemplate(record.templateId)
        message.success('删除成功')
        fetchData()
      } catch (err) {
        console.warn('[打印模板] 删除失败', err)
        message.error('删除失败')
      }
    },
  })
}

// 批量删除
const handleBatchDelete = (deleteKeys?: number[]) => {
  const ids = deleteKeys || selectedRowKeys.value
  if (!ids.length) return
  Modal.confirm({
    title: '确认删除',
    content: `确定要删除选中的 ${ids.length} 个模板吗？此操作不可撤销。`,
    centered: true,
    async onOk() {
      try {
        await Promise.all(ids.map((id: number) => printingApi.deleteTemplate(id)))
        message.success('批量删除成功')
        selectedRowKeys.value = []
        fetchData()
      } catch (err) {
        console.warn('[打印模板] 批量删除失败', err)
        message.error('批量删除失败')
      }
    },
  })
}

// 提交表单
const handleModalOk = async () => {
  try {
    await formRef.value?.validate()
    modalLoading.value = true

    if (isEdit.value) {
      await printingApi.updateTemplate(formState.templateId, buildCreateRequest())
      message.success('更新成功')
    } else {
      await printingApi.createTemplate(buildCreateRequest())
      message.success('创建成功')
    }

    modalVisible.value = false
    watchReady = false
    fetchData()
  } catch (error) {
    // 如果是验证错误，ant-design-vue 会内部处理
    if (error && typeof error === 'object' && 'errorFields' in error) return
    console.warn('[打印模板] 保存失败', error)
    message.error('操作失败')
  } finally {
    modalLoading.value = false
  }
}

const handleFormClose = () => {
  if (formDirty.value) {
    Modal.confirm({
      title: '确认关闭',
      content: '您有未保存的修改，确定要关闭吗？',
      okText: '确定',
      cancelText: '取消',
      onOk: () => {
        modalVisible.value = false
        watchReady = false
        formRef.value?.resetFields()
      },
    })
  } else {
    modalVisible.value = false
    watchReady = false
    formRef.value?.resetFields()
  }
}

const handleFormSaveAndNew = async () => {
  await handleModalOk()
  if (!modalVisible.value) {
    // 保存成功后立即重置表单进入新建状态
    handleAdd()
  }
}

// ── 键盘快捷键 ──────────────────────────────────────
function handleKeydown(e: KeyboardEvent) {
  const tag = (e.target as HTMLElement)?.tagName
  const isInput = tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT'
  if (e.key === 'F5' || (e.ctrlKey && e.key === 'r')) {
    e.preventDefault()
    debounceClick('refresh', fetchData)()
  }
  if ((e.ctrlKey || e.metaKey) && e.key === 'n' && !isInput) {
    e.preventDefault()
    handleAdd()
  }
}

// ═══════════════════════════════════════════════════════════════
// 生命周期
// ═══════════════════════════════════════════════════════════════

onMounted(() => {
  fetchData()
  document.addEventListener('keydown', handleKeydown)
  autoRefreshCountdown.value = 30
  startAutoRefresh()

  countdownTimer = setInterval(() => {
    if (autoRefreshCountdown.value > 0) autoRefreshCountdown.value--
  }, 1000)
})

onUnmounted(() => {
  document.removeEventListener('keydown', handleKeydown)
  if (refreshTimer) clearTimeout(refreshTimer)
  if (countdownTimer) clearInterval(countdownTimer)
})

function startAutoRefresh() {
  refreshTimer = setTimeout(async () => {
    await fetchData()
    autoRefreshCountdown.value = 30
    startAutoRefresh()
  }, 30000)
}

defineExpose({ handleQuery: fetchData })
</script>

<style scoped>
.template-page-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  width: 100%;
}

.template-page-header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}

.template-page-header-title {
  font-size: 18px;
  font-weight: 600;
  color: var(--text-1);
  margin: 0;
}

.template-page-header-right {
  display: flex;
  align-items: center;
  gap: 12px;
}

.update-time {
  font-size: 12px;
  color: var(--text-3);
}

.auto-refresh-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--text-3);
  padding: 2px 8px;
  border-radius: 4px;
  background: var(--surface-sunken);
  user-select: none;
}

.active-filter-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--brand-500);
  padding: 2px 8px;
  border-radius: 4px;
  background: var(--brand-50);
}

.template-management {
  height: 100%;
  display: flex;
  flex-direction: column;
  padding: 16px;
  overflow: hidden;
  min-height: 0;
}

.template-management > :deep(.vxe-table-list-container) {
  flex: 1;
  min-height: 0;
}

.version-title {
  margin-bottom: 12px;
  font-size: 13px;
  color: var(--text-2);
}

.version-json {
  max-height: 60vh;
  overflow: auto;
  margin: 0;
  padding: 12px;
  font-size: 12px;
  line-height: 1.6;
  background: var(--surface-sunken);
  border: 1px solid var(--border-subtle);
  border-radius: 6px;
  white-space: pre-wrap;
  word-break: break-all;
}

/* ── FullScreenDetail 内部紧凑样式 ──────────────── */
:deep(.fsd-body .ant-form-item) { margin-bottom: 8px; }
:deep(.fsd-body .ant-form-item-label > label) { font-size: 12px; height: 28px; }
:deep(.fsd-body .ant-input),
:deep(.fsd-body .ant-input-number),
:deep(.fsd-body .ant-select),
:deep(.fsd-body .ant-picker),
:deep(.fsd-body .ant-cascader-picker) { font-size: 12px; }
:deep(.fsd-body .ant-input-number-input) { font-size: 12px; }
:deep(.fsd-body .ant-select-selection-item) { font-size: 12px; }
:deep(.fsd-body .ant-btn) { font-size: 12px; }

/* 自定义纸张区域分割线间距 */
:deep(.fsd-body .ant-divider) {
  font-size: 12px;
  color: var(--text-2);
  margin: 12px 0;
}

/* 响应式 */
@media (max-width: 768px) {
  .template-page-header {
    flex-direction: column;
    align-items: flex-start;
    gap: 8px;
  }
}

/* ── 快捷键提示 ──────────────────────── */
.shortcut-hints {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--text-3);
  user-select: none;
}
.shortcut-hint {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 1px 4px;
  border-radius: 3px;
  background: var(--surface-sunken);
}
.shortcut-hint kbd {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 3px;
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 11px;
  color: var(--text-2);
  background: var(--surface);
  border: 1px solid var(--border-default);
  border-radius: 3px;
  box-shadow: 0 1px 0 #d0d5dd;
  line-height: 18px;
}

/* ── 紧凑尺寸覆盖：28px 输入框 ──────────────────────── */
:deep(.ant-input-sm),
:deep(.ant-input-number-sm),
:deep(.ant-select-single.ant-select-sm .ant-select-selector),
:deep(.ant-picker-small),
:deep(.ant-btn-sm) {
  height: 28px;
  line-height: 28px;
}
:deep(.ant-select-single.ant-select-sm .ant-select-selector) {
  line-height: 26px;
}
:deep(.ant-input-number-sm input) {
  height: 26px;
}

/* ── 加载骨架屏 ──────────────────────── */
:deep(.template-loading-skeleton) {
  padding: 24px;
}

/* ── vxe-table 表头边框 ──────────────────────── */
:deep(.vxe-table--header-border) {
  border-bottom: 2px solid var(--border-subtle) !important;
}

/* ── 空状态容器 ──────────────────────── */
:deep(.empty-state-wrapper) {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 48px 24px;
  min-height: 200px;
}

</style>
