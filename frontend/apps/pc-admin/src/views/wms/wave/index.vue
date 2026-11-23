<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <template #header>
        <div class="page-header">
          <div class="page-header__left">
            <a-breadcrumb>
              <a-breadcrumb-item>
                <router-link to="/">
                  首页
                </router-link>
              </a-breadcrumb-item>
              <a-breadcrumb-item>WMS / 波次管理</a-breadcrumb-item>
            </a-breadcrumb>
            <h2>波次管理</h2>
          </div>
          <div class="page-header__right">
            <span
              v-if="lastUpdateTime"
              class="update-time"
            >更新于 {{ lastUpdateTime }}</span>
            <span
              v-if="autoRefreshCountdown > 0"
              class="auto-refresh-badge"
            ><SyncOutlined /> {{ autoRefreshCountdown }}s</span>
            <a-button
              size="small"
              :loading="loading"
              @click="wms.debounce('refresh', wms.fetchData)"
            >
              <ReloadOutlined /> 刷新
            </a-button>
            <a-button
              v-permission="'wms:pick:create'"
              type="primary"
              size="small"
              @click="handleAdd"
            >
              <PlusOutlined /> 新增波次
            </a-button>
            <span class="shortcut-hints">
              <span class="shortcut-hint"><kbd>F5</kbd> 刷新</span>
              <span class="shortcut-hint"><kbd>Ctrl+N</kbd> 新增</span>
            </span>
          </div>
        </div>
      </template>

      <template #filter>
        <SearchBar
          :fields="searchFields"
          :loading="loading"
          @search="handleSearch"
          @reset="handleReset"
        />
      </template>

      <template #default>
        <div class="page-body">
          <a-skeleton
            active
            :loading="loading && dataList.length === 0"
          >
            <ColumnConfigTable
              :data-source="dataList"
              :column-defs="columns"
              storage-key="wms-wave-table-columns"
              :min-rows="0"
              :loading="loading"
              :pagination="pagination"
              row-key="id"
              size="small"
              bordered
              @change="handleTableChange"
            >
              <template #emptyText>
                <div class="empty-state-wrapper">
                  <template v-if="hasError">
                    <WarningOutlined
                      class="empty-state-icon"
                      style="color: #faad14"
                    />
                    <p class="empty-state-text">
                      加载失败
                    </p>
                    <a-button
                      type="primary"
                      size="small"
                      class="empty-state-action"
                      @click="wms.debounce('refresh', wms.fetchData)"
                    >
                      <ReloadOutlined /> 重试
                    </a-button>
                  </template>
                  <template v-else>
                    <InboxOutlined class="empty-state-icon" />
                    <p class="empty-state-text">
                      暂无数据
                    </p>
                    <a-button
                      v-permission="'wms:pick:create'"
                      type="primary"
                      size="small"
                      class="empty-state-action"
                      @click="handleAdd"
                    >
                      <PlusOutlined /> 新增波次
                    </a-button>
                  </template>
                </div>
              </template>
              <template #bodyCell="{ column, record }">
                <template v-if="column.dataIndex === 'status'">
                  <a-tag :color="statusMap[record.status]?.color || 'default'">
                    {{ statusMap[record.status]?.text || record.status }}
                  </a-tag>
                </template>
                <template v-if="column.dataIndex === 'waveType'">
                  <a-tag>{{ waveTypeMap[record.waveType] || record.waveType }}</a-tag>
                </template>
                <template v-if="column.dataIndex === 'progress'">
                  <span>{{ record.pickedQty || 0 }} / {{ record.totalQty || 0 }}</span>
                </template>
                <template v-if="column.dataIndex === 'action'">
                  <a-space :size="4">
                    <a-tooltip title="查看">
                      <a-button aria-label="查看"
                        v-permission="'wms:pick:detail'"
                        type="link"
                        size="small"
                        @click="handleView(record as any)"
                      >
                        <EyeOutlined />
                      </a-button>
                    </a-tooltip>
                    <a-tooltip title="编辑">
                      <a-button aria-label="编辑"
                        v-permission="'wms:pick:create'"
                        type="link"
                        size="small"
                        @click="handleEdit(record as any)"
                      >
                        <EditOutlined />
                      </a-button>
                    </a-tooltip>
                    <a-tooltip
                      v-if="record.status === 0"
                      title="生成拣货任务"
                    >
                      <a-button aria-label="分栏"
                        v-permission="'wms:pick:create'"
                        type="link"
                        size="small"
                        @click="handleCreateTasks(record as any)"
                      >
                        <PartitionOutlined />
                      </a-button>
                    </a-tooltip>
                    <a-tooltip
                      v-if="record.status === 0"
                      title="删除"
                    >
                      <a-button aria-label="删除"
                        v-permission="'wms:pick:delete'"
                        type="link"
                        size="small"
                        danger
                        @click="wms.handleDelete(record as any, '确定要删除该波次吗？')"
                      >
                        <DeleteOutlined />
                      </a-button>
                    </a-tooltip>
                  </a-space>
                </template>
              </template>
            </ColumnConfigTable>
          </a-skeleton>
        </div>
      </template>
    </PageContainer>
  </ErrorBoundary>

  <!-- 新增/编辑弹窗 -->
  <a-modal
    v-model:open="modalVisible"
    :title="modalTitle"
    width="640px"
    :confirm-loading="modalLoading"
    @ok="handleModalOk"
    @cancel="handleModalCancel"
  >
    <a-form
      ref="formRef"
      :model="formState"
      :rules="formRules"
      :label-col="{ span: 6 }"
      :wrapper-col="{ span: 16 }"
    >
      <a-row :gutter="16">
        <a-col :span="12">
          <a-form-item
            label="波次编号"
            name="waveNo"
          >
            <a-input
              v-model:value="formState.waveNo"
              size="small"
              placeholder="系统自动生成"
              disabled
            />
          </a-form-item>
        </a-col>
        <a-col :span="12">
          <a-form-item
            label="仓库"
            name="warehouseName"
          >
            <a-input
              v-model:value="formState.warehouseName"
              size="small"
              placeholder="请输入仓库名称"
            />
          </a-form-item>
        </a-col>
      </a-row>
      <a-row :gutter="16">
        <a-col :span="12">
          <a-form-item
            label="波次类型"
            name="waveType"
          >
            <a-select
              v-model:value="formState.waveType"
              size="small"
              placeholder="请选择波次类型"
            >
              <a-select-option :value="0">
                按单拣货
              </a-select-option>
              <a-select-option :value="1">
                批量拣货
              </a-select-option>
              <a-select-option :value="2">
                按路线
              </a-select-option>
            </a-select>
          </a-form-item>
        </a-col>
        <a-col :span="12">
          <a-form-item
            label="总数"
            name="totalQty"
          >
            <a-input-number
              v-model:value="formState.totalQty"
              :min="0"
              size="small"
              style="width:100%"
              placeholder="总数"
            />
          </a-form-item>
        </a-col>
      </a-row>
      <a-form-item
        label="备注"
        name="remark"
        :label-col="{ span: 3 }"
        :wrapper-col="{ span: 20 }"
      >
        <a-textarea
          v-model:value="formState.remark"
          :rows="2"
          size="small"
          placeholder="请输入备注"
        />
      </a-form-item>
    </a-form>
  </a-modal>
</template>

<script setup lang="ts">
import { ref, reactive, computed, watch, onUnmounted } from 'vue'
import { message, Modal } from 'ant-design-vue'
import type { FormInstance } from 'ant-design-vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import ColumnConfigTable from '@/components/ColumnConfigTable/index.vue'
import SearchBar from '@/components/SearchBar/SearchBar.vue'
import type { SearchField } from '@/components/SearchBar/SearchBar.vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import { pickApi, type WmsPickWave } from '@/api/wms/pick'
import { useWmsTable } from '@/composables/useWmsTable'
import {
  PlusOutlined, ReloadOutlined, EyeOutlined, EditOutlined, DeleteOutlined, SyncOutlined, PartitionOutlined,
  WarningOutlined, InboxOutlined,
} from '@ant-design/icons-vue'

function handleError(err: any) { console.warn('[WMS波次]', err) }
const hasError = ref(false)

const statusMap: Record<number, { text: string; color: string }> = {
  0: { text: '待处理', color: 'orange' },
  1: { text: '处理中', color: 'blue' },
  2: { text: '已完成', color: 'green' },
  3: { text: '已取消', color: 'red' },
  4: { text: '异常', color: 'red' },
}

const waveTypeMap: Record<number, string> = {
  0: '按单拣货', 1: '批量拣货', 2: '按路线',
}

const columns = [
  { title: '波次编号', dataIndex: 'waveNo', width: 150 },
  { title: '仓库', dataIndex: 'warehouseName', width: 120 },
  { title: '波次类型', dataIndex: 'waveType', width: 100 },
  { title: '进度', dataIndex: 'progress', width: 100 },
  { title: '状态', dataIndex: 'status', width: 90 },
  { title: '操作人', dataIndex: 'operatorName', width: 100 },
  { title: '备注', dataIndex: 'remark', ellipsis: true },
  { title: '创建时间', dataIndex: 'createTime', width: 160 },
  { title: '操作', dataIndex: 'action', width: 180, fixed: 'right' },
] as any

const searchFields: SearchField[] = [
  { name: 'waveNo', label: '波次编号', type: 'input', placeholder: '请输入波次编号' },
  { name: 'waveType', label: '波次类型', type: 'select', placeholder: '请选择波次类型', options: [
    { label: '按单拣货', value: 0 }, { label: '批量拣货', value: 1 }, { label: '按路线', value: 2 },
  ]},
  { name: 'status', label: '状态', type: 'select', placeholder: '请选择状态', options: [
    { label: '待处理', value: 0 }, { label: '处理中', value: 1 }, { label: '已完成', value: 2 }, { label: '已取消', value: 3 }, { label: '异常', value: 4 },
  ]},
]

const wms = useWmsTable({
  fetchFn: pickApi.wavePage as any,
  deleteFn: pickApi.waveRemove,
  defaultPageSize: 20,
  refreshInterval: 30,
  shortcuts: { f5: 'refresh', ctrlN: 'add' },
})

const { tableData: dataList, loading, pagination, searchParams, lastUpdateTime, autoRefreshCountdown } = wms

// ── 新增/编辑 ──
const modalVisible = ref(false)
const modalLoading = ref(false)
const isEdit = ref(false)
const modalTitle = computed(() => (isEdit.value ? '编辑波次' : '新增波次'))
const formRef = ref<FormInstance>()
const formState = reactive<Record<string, any>>({
  id: 0, waveNo: '', warehouseName: '', waveType: 0, totalQty: 0, remark: '',
})
const formRules: Record<string, any[]> = {
  waveType: [{ required: true, message: '请选择波次类型', trigger: 'change' }],
}

// ── 表单脏状态跟踪 ──
const formDirty = ref(false)
watch(() => JSON.stringify(formState), () => { if (modalVisible.value && !formDirty.value) formDirty.value = true })

function handleAdd() {
  isEdit.value = false
  formDirty.value = false
  Object.assign(formState, { id: 0, waveNo: '', warehouseName: '', waveType: 0, totalQty: 0, remark: '' })
  modalVisible.value = true
}

function handleEdit(record: WmsPickWave) {
  isEdit.value = true
  Object.assign(formState, { ...record })
  modalVisible.value = true
}

async function handleModalOk() {
  try { await formRef.value?.validate() } catch { return }
  modalLoading.value = true
  try {
    const payload = { ...formState }
    if (isEdit.value) {
      await pickApi.waveUpdate(payload)
      message.success('更新成功')
    } else {
      await pickApi.waveSave(payload)
      message.success('创建成功')
    }
    formDirty.value = false
    modalVisible.value = false
    wms.fetchData()
  } catch (err: any) {
    message.error(err?.message || (isEdit.value ? '更新失败' : '创建失败'))
  } finally {
    modalLoading.value = false
  }
}

function handleModalCancel() { formDirty.value = false; modalVisible.value = false }

function handleView(record: WmsPickWave) {
  message.info(`查看波次: ${record.waveNo}`)
}

// ── 工作流操作 ──
async function handleCreateTasks(record: WmsPickWave) {
  Modal.confirm({
    title: '生成拣货任务',
    content: `确定为波次"${record.waveNo}"生成拣货任务吗？`,
    onOk: async () => {
      try {
        await pickApi.waveCreate({ waveId: record.id } as any)
        message.success('拣货任务已生成')
        wms.fetchData()
      } catch (err: any) {
        message.error(err?.message || '操作失败')
      }
    },
  })
}

function handleSearch(formData: Record<string, any>) {
  Object.assign(searchParams, formData)
  wms.handleSearch()
}

function handleReset() {
  Object.keys(searchParams).forEach(k => { searchParams[k] = undefined })
  wms.handleReset()
}

function handleTableChange(pag: any) {
  wms.handlePageChange(pag.current, pag.pageSize)
}

// ── 生命周期（Composable 已处理定时器/快捷键） ──
onUnmounted(() => { /* useWmsTable handles cleanup */ })
</script>

<style scoped>
.page-header { display: flex; justify-content: space-between; align-items: center; width: 100%; }
.page-header__left { display: flex; align-items: center; gap: 12px; }
.page-header__left h2 { font-size: 18px; font-weight: 600; color: var(--text-1); margin: 0; }
.page-header__right { display: flex; align-items: center; gap: 12px; }
.update-time { font-size: 12px; color: var(--text-3); }
.auto-refresh-badge { display: inline-flex; align-items: center; gap: 4px; font-size: 12px; color: var(--text-3); padding: 2px 8px; border-radius: 4px; background: var(--surface-sunken); user-select: none; }
.page-body { padding: 0; }
:deep(.ant-input-sm), :deep(.ant-input-number-sm), :deep(.ant-select-single.ant-select-sm .ant-select-selector), :deep(.ant-picker-small), :deep(.ant-btn-sm) { height: 28px; line-height: 28px; }
:deep(.ant-select-single.ant-select-sm .ant-select-selector) { line-height: 26px; }
:deep(.ant-input-number-sm input) { height: 26px; }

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

/* ── 空状态 ──────────────────────── */
.empty-state-wrapper { display: flex; flex-direction: column; align-items: center; padding: 48px 0; }
.empty-state-icon { font-size: 48px; color: #d9d9d9; }
.empty-state-text { color: var(--text-3); margin-top: 12px; }
.empty-state-action { margin-top: 12px; }

/* ── vxe-table 表头 2px 边框 ─────── */
:deep(.vxe-table .vxe-header--row) { border-top: 2px solid var(--border-subtle); }
</style>
