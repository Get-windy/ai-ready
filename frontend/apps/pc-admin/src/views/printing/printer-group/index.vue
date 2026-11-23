<template>
  <PageContainer full-height>
    <template #header>
      <div class="group-page-header">
        <div>
          <a-breadcrumb>
            <a-breadcrumb-item>
              <router-link to="/">
                首页
              </router-link>
            </a-breadcrumb-item>
            <a-breadcrumb-item>打印管理</a-breadcrumb-item>
            <a-breadcrumb-item>打印机组</a-breadcrumb-item>
          </a-breadcrumb>
          <h2 class="group-page-title">
            打印机组
          </h2>
        </div>
        <a-space>
          <a-input-search
            v-model:value="keyword"
            placeholder="分组名称"
            allow-clear
            style="width: 220px"
            @search="fetchData"
          />
          <a-button
            :loading="loading"
            @click="fetchData"
          >
            <template #icon>
              <ReloadOutlined />
            </template>
            刷新
          </a-button>
          <a-button
            v-permission="'print:printer-group:create'"
            type="primary"
            @click="openCreate"
          >
            <template #icon>
              <PlusOutlined />
            </template>
            新建分组
          </a-button>
        </a-space>
      </div>
    </template>

    <ErrorBoundary>
      <a-card :bordered="false">
        <ArVxeTable
          :columns="columns"
          :data-source="rows"
          :loading="loading"
          row-key="groupId"
          :pagination="pagination"
          @change="handleTableChange"
         :scroll="{ x: 'max-content' }">
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'status'">
              <a-tag :color="record.status === 'ACTIVE' ? 'green' : 'default'">
                {{ record.status === 'ACTIVE' ? '启用' : '停用' }}
              </a-tag>
            </template>
            <template v-else-if="column.key === 'itemCount'">
              {{ (record.items || []).length }} 台
            </template>
            <template v-else-if="column.key === 'action'">
              <a-space :size="4">
                <a-button
                  v-permission="'print:printer-group:update'"
                  type="link"
                  size="small"
                  @click="onEdit(record)"
                >
                  编辑
                </a-button>
                <a-popconfirm
                  title="确定删除该打印机组？链路中已绑定的步骤会回退到单机目标。"
                  @confirm="onRemove(record)"
                >
                  <a-button
                    v-permission="'print:printer-group:delete'"
                    type="link"
                    size="small"
                    danger
                  >
                    删除
                  </a-button>
                </a-popconfirm>
              </a-space>
            </template>
          </template>
        </ArVxeTable>
      </a-card>
    </ErrorBoundary>

    <a-modal
      v-model:open="modalOpen"
      :title="editingId ? '编辑打印机组' : '新建打印机组'"
      :confirm-loading="saving"
      width="820"
      @ok="save"
    >
      <a-form layout="vertical">
        <a-row :gutter="12">
          <a-col :span="10">
            <a-form-item
              label="分组名称"
              required
            >
              <a-input
                v-model:value="form.groupName"
                placeholder="如：门店收银机组"
              />
            </a-form-item>
          </a-col>
          <a-col :span="7">
            <a-form-item label="门店 ID（可选）">
              <a-input-number
                v-model:value="form.storeId"
                style="width: 100%"
              />
            </a-form-item>
          </a-col>
          <a-col :span="7">
            <a-form-item label="门店名称（可选）">
              <a-input v-model:value="form.storeName" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="状态">
              <a-select
                v-model:value="form.status"
                :options="statusOptions"
              />
            </a-form-item>
          </a-col>
          <a-col :span="16">
            <a-form-item label="备注">
              <a-input v-model:value="form.remark" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-divider>组内打印目标（每台打印机各出一个任务）</a-divider>
        <ArVxeTable
          :columns="itemColumns"
          :data-source="form.items"
          row-key="_key"
          size="small"
          :pagination="false"
         :scroll="{ x: 'max-content' }">
          <template #bodyCell="{ column, record, index }">
            <template v-if="column.key === 'clientId'">
              <a-select
                v-model:value="record.clientId"
                :options="clientOptions"
                show-search
                option-filter-prop="label"
                placeholder="选择打印客户端"
                style="width: 100%"
              />
            </template>
            <template v-else-if="column.key === 'printerName'">
              <a-input
                v-model:value="record.printerName"
                placeholder="打印机名称（留空用客户端默认打印机）"
              />
            </template>
            <template v-else-if="column.key === 'action'">
              <a-button
                type="link"
                size="small"
                danger
                @click="form.items.splice(index, 1)"
              >
                移除
              </a-button>
            </template>
          </template>
        </ArVxeTable>
        <a-button
          type="dashed"
          block
          style="margin-top: 8px"
          @click="addItem"
        >
          <template #icon>
            <PlusOutlined />
          </template>
          添加打印目标
        </a-button>
      </a-form>
    </a-modal>
  </PageContainer>
</template>

<script setup lang="ts">
import ArVxeTable from '@/components/ArVxeTable/index.vue'
import { onMounted, reactive, ref } from 'vue'
import { message } from 'ant-design-vue'
import { PlusOutlined, ReloadOutlined } from '@ant-design/icons-vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import {
  printingApi,
  type PrinterGroupRequest,
  type PrinterGroupVO,
} from '@/api/printing'

defineOptions({ name: 'PrintPrinterGroup' })

interface ItemDraft {
  _key: number
  itemId?: number
  clientId?: number
  printerName?: string
}

const loading = ref(false)
const saving = ref(false)
const rows = ref<PrinterGroupVO[]>([])
const keyword = ref('')
const modalOpen = ref(false)
const editingId = ref<number | null>(null)
const clientOptions = ref<Array<{ label: string; value: number }>>([])

const pagination = reactive({
  current: 1,
  pageSize: 20,
  total: 0,
  showSizeChanger: true,
  showTotal: (total: number) => `共 ${total} 条`,
})

const columns = [
  { title: '分组名称', dataIndex: 'groupName', key: 'groupName' },
  { title: '门店', dataIndex: 'storeName', key: 'storeName', width: 160 },
  { title: '打印目标', key: 'itemCount', width: 100 },
  { title: '状态', key: 'status', width: 90 },
  { title: '备注', dataIndex: 'remark', key: 'remark', ellipsis: true },
  { title: '操作', key: 'action', width: 130, fixed: 'right' as const },
]

const itemColumns = [
  { title: '打印客户端', key: 'clientId', width: '42%' },
  { title: '打印机名称', key: 'printerName' },
  { title: '操作', key: 'action', width: 90 },
]

const statusOptions = [
  { label: '启用', value: 'ACTIVE' },
  { label: '停用', value: 'DISABLED' },
]

const form = reactive<{
  groupName: string
  storeId: number | null
  storeName: string
  status: string
  remark: string
  items: ItemDraft[]
}>({
  groupName: '',
  storeId: null,
  storeName: '',
  status: 'ACTIVE',
  remark: '',
  items: [],
})

let itemKeySeed = 1

function resetForm() {
  form.groupName = ''
  form.storeId = null
  form.storeName = ''
  form.status = 'ACTIVE'
  form.remark = ''
  form.items = []
  itemKeySeed = 1
}

async function fetchData() {
  loading.value = true
  try {
    const res: any = await printingApi.getPrinterGroups({
      pageNum: pagination.current,
      pageSize: pagination.pageSize,
      keyword: keyword.value || undefined,
    })
    const body = res?.data || res || {}
    rows.value = body.records || []
    pagination.total = Number(body.total) || 0
  } catch (e: any) {
    message.error('加载打印机组失败：' + (e?.message || '未知错误'))
  } finally {
    loading.value = false
  }
}

async function fetchClients() {
  try {
    const res: any = await printingApi.getClients({ page: 1, size: 200 })
    const body = res?.data || res || {}
    clientOptions.value = (body.records || []).map((client: any) => ({
      label: `${client.clientName || client.clientCode || client.clientId}`,
      value: client.clientId,
    }))
  } catch {
    clientOptions.value = []
  }
}

function handleTableChange(page: any) {
  pagination.current = page.current
  pagination.pageSize = page.pageSize
  fetchData()
}

function openCreate() {
  editingId.value = null
  resetForm()
  addItem()
  modalOpen.value = true
  void fetchClients()
}

/** 表格 bodyCell 的 record 被推成泛型对象，这里收口一次类型断言 */
function onEdit(record: Record<string, any>) {
  openEdit(record as PrinterGroupVO)
}

function onRemove(record: Record<string, any>) {
  return remove(record as PrinterGroupVO)
}

function openEdit(record: PrinterGroupVO) {
  editingId.value = record.groupId
  resetForm()
  form.groupName = record.groupName
  form.storeId = record.storeId ?? null
  form.storeName = record.storeName || ''
  form.status = record.status || 'ACTIVE'
  form.remark = record.remark || ''
  form.items = (record.items || []).map(item => ({
    _key: itemKeySeed++,
    itemId: item.itemId,
    clientId: item.clientId,
    printerName: item.printerName || '',
  }))
  if (!form.items.length) addItem()
  modalOpen.value = true
  void fetchClients()
}

function addItem() {
  form.items.push({ _key: itemKeySeed++, clientId: undefined, printerName: '' })
}

async function save() {
  if (!form.groupName.trim()) {
    message.warning('请填写分组名称')
    return
  }
  const items = form.items.filter(item => item.clientId)
  if (!items.length) {
    message.warning('请至少添加一台打印客户端')
    return
  }

  const payload: PrinterGroupRequest = {
    groupName: form.groupName.trim(),
    storeId: form.storeId,
    storeName: form.storeName || null,
    status: form.status,
    remark: form.remark,
    items: items.map((item, index) => ({
      clientId: item.clientId as number,
      printerName: item.printerName || undefined,
      sortOrder: index,
    })),
  }

  saving.value = true
  try {
    if (editingId.value) {
      await printingApi.updatePrinterGroup(editingId.value, payload)
      message.success('打印机组已更新')
    } else {
      await printingApi.createPrinterGroup(payload)
      message.success('打印机组已创建')
    }
    modalOpen.value = false
    await fetchData()
  } catch (e: any) {
    message.error('保存失败：' + (e?.message || '未知错误'))
  } finally {
    saving.value = false
  }
}

async function remove(record: PrinterGroupVO) {
  try {
    await printingApi.deletePrinterGroup(record.groupId)
    message.success('已删除')
    await fetchData()
  } catch (e: any) {
    message.error('删除失败：' + (e?.message || '未知错误'))
  }
}

onMounted(() => {
  void fetchData()
})
</script>

<style scoped>
.group-page-header {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
}

.group-page-title {
  margin: 8px 0 0;
  font-size: 20px;
  font-weight: 600;
}
</style>
