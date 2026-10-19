<template>
  <BillFormPage
    v-model="formData"
    :mode="isLocked ? 'view' : undefined"
    :header="headerConfig"
    :basic-info-fields="basicInfoFields"
    :tabs="tabsConfig"
    :summary="summaryConfig"
    :footer="footerConfig"
    @action="handleAction"
    @field-change="handleFieldChange"
    @picker-select="handlePickerSelect"
    @draft="handleSaveDraft"
    @submit="handleSubmit"
  >
    <!-- Zone 3: 商品明细表格 -->
    <template #detail-table>
      <BillDetailTable
        :columns="detailColumns"
        v-model:data-source="formData.products"
        @cell-change="handleCellChange"
      >
        <template #actionCell="{ index }">
          <a-space :size="2">
            <a-button
              type="link"
              size="small"
              class="action-add-btn"
              :disabled="isLocked"
              @click="handleAddProduct"
            >
              <PlusCircleOutlined />
            </a-button>
            <a-button
              type="link"
              size="small"
              class="action-del-btn"
              :disabled="isLocked"
              @click="handleRemoveProduct(index)"
            >
              <MinusCircleOutlined />
            </a-button>
          </a-space>
        </template>
        <template #summary>
          <div class="table-summary-row">
            <span class="summary-label">合计</span>
            <span
              v-for="n in 10"
              :key="n"
            />
            <span class="summary-red">{{ totalQuantity }}</span>
            <span class="summary-red">{{ totalAmount.toFixed(2) }}</span>
          </div>
        </template>
      </BillDetailTable>
    </template>

    <!-- Zone 4: 备注 -->
    <template #bottom-extra>
      <div class="remark-section">
        <div class="remark-row">
          <span class="remark-label">单据备注</span>
          <a-input
            v-model:value="formData.remark"
            size="small"
            class="remark-input"
            :disabled="isLocked"
          />
        </div>
      </div>
      <div class="doc-info-row">
        <span class="doc-info-item">制单人 <a-tag
          color="blue"
          size="small"
        >{{ currentUserName || '系统' }}</a-tag></span>
        <span class="doc-info-item">制单时间 {{ formatNow() }}</span>
      </div>
    </template>
  </BillFormPage>
</template>

<script setup lang="ts">
import { computed, ref, onMounted, defineOptions } from 'vue'
import { PlusCircleOutlined, MinusCircleOutlined } from '@ant-design/icons-vue'
import BillFormPage from '@/components/BillFormPage/index.vue'
import BillDetailTable from '@/components/BillFormPage/BillDetailTable/index.vue'
import type { DetailColumnConfig } from '@/components/BillFormPage/BillDetailTable/types'
import type { BillHeaderConfig, BasicInfoField, BillTabConfig, SummaryRow, BillFooterConfig } from '@/components/BillFormPage/types'
import { useBillForm } from '@/components/BillFormPage/useBillForm'
import { outboundApi } from '@/api/erp'
import { useUserStore } from '@/stores/user'

defineOptions({ name: 'ShipmentForm' })

const userStore = useUserStore()
const currentUserName = computed(() => userStore?.userInfo?.nickname || userStore?.userInfo?.username || '')
const {
  formData,
  loadingOptions,
  saving,
  optionRefs,
  isLocked,
  handleAddProduct,
  handleRemoveProduct,
  handleFieldChange: baseFieldChange,
  handlePickerSelect,
  handleSaveDraft,
  handleSubmit,
  totalQuantity,
  totalAmount,
} = useBillForm({
  billPrefix: 'SH',
  api: {
    create: outboundApi.create,
    update: outboundApi.update,
    getById: outboundApi.getById,
  },
  redirectPath: '/erp/shipment',
  optionTypes: ['customers', 'warehouses', 'users', 'products'],
  productDefaults: {
    itemCode: '', barcode: '', specification: '', unit: '',
    quantity: 0, unitPrice: 0, batchNo: '', productionDate: '',
  },
  onFieldChange: (fieldKey, val, fd) => {
    if (fieldKey === 'customerId') {
      const c = optionRefs.customers.find((x: any) => x.id === val)
      if (c) {
        fd.customerName = c.name
        fd.receiverName = c.contactName || ''
        fd.receiverPhone = c.contactPhone || ''
        fd.shippingAddress = c.address || ''
      }
    }
  },
  // 非草稿单据 = 已进入审批/执行流程：前端整页只读（后端同样拒绝修改）
  lockWhen: fd => !!fd?.id && Number(fd?.status ?? 0) !== 0,
  transformPayload: (fd, status) => ({
    ...fd,
    status,
    customerId: fd.customerId,
    customerName: fd.customerName,
    outboundDate: fd.date,
    outboundType: fd.outboundType,
    warehouseId: fd.warehouseId,
    salesPersonId: fd.handlerId,
    salesPersonName: fd.handlerName,
    receiverName: fd.receiverName,
    receiverPhone: fd.receiverPhone,
    shippingAddress: fd.shippingAddress,
    trackingNumber: fd.logisticsNo,
    logisticsCompany: fd.logisticsCompany,
    totalAmount: totalAmount.value,
    remark: fd.remark,
    items: fd.products.map((p: any) => ({
      productId: p.productId,
      productCode: p.itemCode,
      productName: p.productName,
      productSpec: p.specification,
      productUnit: p.unit,
      outboundQuantity: p.quantity,
      unitPrice: p.unitPrice,
      lineAmount: (p.quantity || 0) * (p.unitPrice || 0),
      batchNo: p.batchNo,
      productionDate: p.productionDate || null,
      remark: p.remark,
    })),
  }),
})

// 初始化发货单特有字段
if (!('customerId' in formData)) {Object.assign(formData, {
  customerId: undefined, customerName: '',
  warehouseId: undefined, warehouseName: '',
  handlerId: undefined, handlerName: '',
  date: '', outboundType: 1,
  receiverName: '', receiverPhone: '', shippingAddress: '',
  logisticsCompany: '', logisticsNo: '',
  remark: '',
})}

// BillFormPage 配置

const headerConfig = computed<BillHeaderConfig>(() => ({
  title: '发货单',
  orderNo: formData.orderNo,
  showAttachment: true,
}))

const basicInfoFields = computed<BasicInfoField[]>(() => [
  { key: 'customerId', label: '客户', type: 'master', nameKey: 'customerName', picker: 'customer', required: true, placeholder: '请选择客户', options: optionRefs.customers.map((c: any) => ({ label: c.name, value: c.id })), searchBtn: '+Q', loading: loadingOptions.value },
  { key: 'warehouseId', label: '发货仓库', type: 'select', required: true, placeholder: '请选择仓库', options: optionRefs.warehouses.map((w: any) => ({ label: w.name, value: w.id })), searchBtn: '+Q', loading: loadingOptions.value },
  { key: 'handlerId', label: '经手人', type: 'select', required: true, placeholder: '请选择经手人', options: optionRefs.users.map((u: any) => ({ label: u.name, value: u.id })), searchBtn: '+Q', loading: loadingOptions.value },
  { key: 'date', label: '单据日期', type: 'date', required: true },
  { key: 'outboundType', label: '发货类型', type: 'select', required: true, options: [{ label: '销售发货', value: 1 }, { label: '调拨发货', value: 2 }, { label: '其他发货', value: 3 }] },
  { key: 'receiverName', label: '收货人', type: 'input', placeholder: '请输入收货人' },
  { key: 'receiverPhone', label: '联系电话', type: 'input', placeholder: '请输入联系电话', width: 'narrow' },
  { key: 'shippingAddress', label: '收货地址', type: 'input', placeholder: '请输入收货地址', width: 'wide' },
])

const tabsConfig = computed<BillTabConfig[]>(() => [
  { key: 'logistics', tab: '物流信息', fields: [
    { key: 'logisticsCompany', label: '物流公司', type: 'input', placeholder: '请输入物流公司' },
    { key: 'logisticsNo', label: '物流单号', type: 'input', placeholder: '请输入物流单号' },
  ]},
])

const summaryConfig = computed<SummaryRow[]>(() => [
  { label: '总数量', value: totalQuantity.value },
  { label: '商品金额', value: totalAmount.value.toFixed(2) },
])

const footerConfig = computed<BillFooterConfig>(() => ({
  amountLabel: '本单金额',
  amountValue: `${totalAmount.value.toFixed(2)}`,
  amountHighlight: true,
  draftBtnText: isLocked.value ? undefined : '保存草稿',
  draftShortcut: isLocked.value ? undefined : 'Ctrl+S',
  primaryBtnText: isLocked.value ? undefined : '提交',
  primaryShortcut: isLocked.value ? undefined : 'Ctrl+Enter',
  saving: saving.value,
}))

// 明细表格列配置
const detailColumns = computed<DetailColumnConfig[]>(() => [
  { key: 'rowNo', title: '', type: 'rowNo', width: 40, fixed: 'left' },
  { key: 'action', title: '操作', type: 'action', slotName: 'actionCell', width: 70, fixed: 'left' },
  { key: 'productId', title: '商品名称', type: 'select', width: 200, options: optionRefs.products.map((p: any) => ({ value: p.id, label: p.name })) },
  { key: 'itemCode', title: '货号', type: 'input', width: 100 },
  { key: 'specification', title: '规格', type: 'input', width: 100 },
  { key: 'unit', title: '计价单位', type: 'input', width: 80 },
  { key: 'quantity', title: '数量', type: 'number', width: 90, precision: 2 },
  { key: 'unitPrice', title: '单价', type: 'number', width: 100, precision: 2 },
  { key: 'batchNo', title: '批次号', type: 'input', width: 120 },
  { key: 'productionDate', title: '生产日期', type: 'date', width: 110 },
  { key: 'remark', title: '备注', type: 'input', width: 150 },
])

// 事件处理

function handleCellChange(record: any, fieldKey: string, value: any) {
  if (fieldKey === 'productId') {
    const p = optionRefs.products.find((x: any) => x.id === value)
    if (p) {
      record.productName = p.name || ''
      record.productCode = p.code || ''
      record.itemCode = p.code || ''
      record.specification = p.specification || ''
      record.unit = p.unit || ''
      record.unitPrice = p.salePrice || p.price || 0
    }
  }
}

function handleAction(_actionKey: string) {}

function handleFieldChange(fieldKey: string, val: any) {
  baseFieldChange(fieldKey, val)
}

function formatNow() {
  const d = new Date()
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')} ${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
}

onMounted(() => {
  if (formData.products.length === 0) {
    for (let i = 0; i < 5; i++) handleAddProduct()
  }
})
</script>

<style scoped>
.product-cell { display: flex; align-items: center; gap: 4px; }
.action-add-btn { color: var(--brand-500, #2f6bff); padding: 0; font-size: 14px; }
.action-del-btn { color: var(--danger-500, #e5484d); padding: 0; font-size: 14px; }
.table-summary-row { display: flex; align-items: center; padding: 6px 12px; background: var(--surface-sunken, #f5f7fb); border-top: 1px solid var(--border-subtle, #eef2f7); font-size: 12px; font-weight: 600; flex-shrink: 0; }
.summary-label { font-weight: 700; color: #262626; min-width: 60px; }
.summary-red { color: var(--danger-500, #e5484d); font-weight: 700; min-width: 50px; text-align: right; }
.remark-section { padding: 4px 0; }
.remark-row { display: flex; align-items: center; gap: 8px; margin-bottom: 4px; }
.remark-label { font-size: 12px; color: var(--text-2, #475569); white-space: nowrap; min-width: 60px; }
.remark-input { flex: 1; }
.doc-info-row { display: flex; align-items: center; gap: 16px; padding: 6px 0; font-size: 12px; color: var(--text-3, #64748b); border-top: 1px solid var(--border-subtle, #eef2f7); }
</style>
