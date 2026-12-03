<template>
  <div class="contract-form-page">
    <!-- 顶部操作栏 -->
    <div class="form-header">
      <div class="header-left">
        <a-button
          size="small"
          @click="handleBack"
        >
          <template #icon>
            <ArrowLeftOutlined />
          </template>
          返回
        </a-button>
        <span class="order-no">NO. {{ formData.contractNo || '待生成' }}</span>
      </div>
      <div class="header-center">
        <h2 class="form-title">
          采购合同
        </h2>
      </div>
      <div class="header-right">
        <a-button
          v-if="isEditable"
          size="small"
          :loading="saving"
          @click="handleSaveDraft"
        >
          <template #icon>
            <SaveOutlined />
          </template>
          保存
        </a-button>
        <a-button
          v-if="isEditable"
          size="small"
          type="primary"
          :loading="saving"
          @click="handleSubmit"
        >
          <template #icon>
            <SendOutlined />
          </template>
          提交
        </a-button>
        <a-button
          v-if="formData.contractStatus === ContractStatus.PENDING_APPROVAL"
          v-permission="'purchase:contract:approve'"
          size="small"
          type="primary"
          :loading="saving"
          @click="handleApprove"
        >
          <template #icon>
            <CheckOutlined />
          </template>
          审批
        </a-button>
        <a-button
          v-if="formData.contractStatus === ContractStatus.APPROVED"
          size="small"
          type="primary"
          :loading="saving"
          @click="handleActivate"
        >
          <template #icon>
            <ThunderboltOutlined />
          </template>
          激活
        </a-button>
        <a-button
          v-if="formData.contractStatus === ContractStatus.ACTIVE"
          size="small"
          danger
          :loading="saving"
          @click="handleTerminate"
        >
          <template #icon>
            <StopOutlined />
          </template>
          终止
        </a-button>
        <a-tag
          v-if="formData.contractStatus"
          :color="getStatusColor(formData.contractStatus)"
          style="margin-left: 8px;"
        >
          {{ getStatusText(formData.contractStatus) }}
        </a-tag>
      </div>
    </div>

    <!-- 表单内容区 -->
    <div class="form-body">
      <!-- 基础信息 -->
      <div class="form-section">
        <h3 class="section-title">
          基础信息
        </h3>
        <a-form
          :label-col="{ span: 6 }"
          :wrapper-col="{ span: 18 }"
          :disabled="!isEditable"
        >
          <a-row :gutter="16">
            <a-col :span="8">
              <a-form-item
                label="合同名称"
                required
              >
                <a-input
                  v-model:value="formData.contractTitle"
                  placeholder="请输入合同名称"
                  size="small"
                />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item
                label="供应商"
                required
              >
                <a-select
                  v-model:value="formData.supplierId"
                  placeholder="请搜索选择供应商"
                  show-search
                  :filter-option="filterOption"
                  :loading="loadingOptions"
                  size="small"
                  @change="handleSupplierChange"
                >
                  <a-select-option
                    v-for="s in supplierOptions"
                    :key="s.id"
                    :value="s.id"
                  >
                    {{ s.name }}
                  </a-select-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item
                label="合同类型"
              >
                <a-select
                  v-model:value="formData.contractType"
                  placeholder="请选择合同类型"
                  size="small"
                >
                  <a-select-option value="FRAMEWORK">框架合同</a-select-option>
                  <a-select-option value="ONE_TIME">一次性合同</a-select-option>
                  <a-select-option value="SERVICE">服务合同</a-select-option>
                  <a-select-option value="OTHER">其他</a-select-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item
                label="合同金额"
                required
              >
                <a-input-number
                  v-model:value="formData.totalAmount"
                  placeholder="请输入合同金额"
                  :min="0"
                  :precision="2"
                  :formatter="(val: number) => `¥ ${val}`.replace(/\B(?=(\d{3})+(?!\d))/g, ',')"
                  :parser="(val: string) => val.replace(/¥\s?|(,*)/g, '')"
                  size="small"
                  style="width: 100%;"
                />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item
                label="开始日期"
              >
                <a-date-picker
                  v-model:value="formData.startDate"
                  placeholder="请选择开始日期"
                  value-format="YYYY-MM-DD"
                  size="small"
                  style="width: 100%;"
                />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item
                label="结束日期"
              >
                <a-date-picker
                  v-model:value="formData.endDate"
                  placeholder="请选择结束日期"
                  value-format="YYYY-MM-DD"
                  size="small"
                  style="width: 100%;"
                />
              </a-form-item>
            </a-col>
          </a-row>
        </a-form>
      </div>

      <!-- 商务条款 -->
      <div class="form-section">
        <h3 class="section-title">
          商务条款
        </h3>
        <a-form
          :label-col="{ span: 6 }"
          :wrapper-col="{ span: 18 }"
          :disabled="!isEditable"
        >
          <a-row :gutter="16">
            <a-col :span="8">
              <a-form-item
                label="付款条件"
              >
                <a-input
                  v-model:value="formData.paymentTerms"
                  placeholder="如：月结30天、预付50%等"
                  size="small"
                />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item
                label="交货条件"
              >
                <a-input
                  v-model:value="formData.deliveryTerms"
                  placeholder="如：货到付款、分批交货等"
                  size="small"
                />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item
                label="质保期"
              >
                <a-input
                  v-model:value="formData.warrantyPeriod"
                  placeholder="如：12个月、24个月"
                  size="small"
                />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item
                label="质量标准"
              >
                <a-input
                  v-model:value="formData.qualityStandard"
                  placeholder="请输入质量标准"
                  size="small"
                />
              </a-form-item>
            </a-col>
          </a-row>
        </a-form>
      </div>

      <!-- 合同内容/备注 -->
      <div class="form-section">
        <h3 class="section-title">
          合同内容
        </h3>
        <a-form
          :label-col="{ span: 3 }"
          :wrapper-col="{ span: 21 }"
          :disabled="!isEditable"
        >
          <a-form-item label="合同备注">
            <a-textarea
              v-model:value="formData.remark"
              placeholder="请输入合同内容、条款说明或其他备注"
              :rows="4"
              :maxlength="2000"
              show-count
              size="small"
            />
          </a-form-item>
        </a-form>
      </div>

      <!-- 附件上传 -->
      <div class="form-section">
        <h3 class="section-title">
          合同附件
        </h3>
        <div class="upload-area">
          <a-upload
            :file-list="fileList"
            :before-upload="beforeUpload"
            @remove="handleRemoveFile"
          >
            <a-button size="small">
              <template #icon>
                <UploadOutlined />
              </template>
              上传附件
            </a-button>
          </a-upload>
          <div
            v-if="formData.contractFileUrl"
            class="file-url"
          >
            当前合同文件:
            <a
              :href="formData.contractFileUrl"
              target="_blank"
              rel="noopener noreferrer"
            >
              {{ formData.contractFileUrl }}
            </a>
          </div>
        </div>
      </div>

      <!-- 商品/服务明细 -->
      <div class="form-section">
        <h3 class="section-title">
          合同明细
          <a-button
            size="small"
            type="link"
            @click="handleAddItem"
          >
            <template #icon>
              <PlusCircleOutlined />
            </template>
            添加商品
          </a-button>
        </h3>
        <ArVxeTable
          :columns="itemColumns"
          :data-source="formData.items"
          :pagination="false"
          size="small"
          bordered
          row-key="lineNo"
          :show-footer="true"
          :footer-method="itemFooterMethod"
         :scroll="{ x: 'max-content' }">
          <template #bodyCell="{ column, record, index }">
            <template v-if="column.key === 'lineNo'">
              {{ index + 1 }}
            </template>
            <template v-if="column.key === 'productName'">
              <a-select
                v-model:value="record.productId"
                placeholder="选择商品"
                show-search
                :filter-option="filterOption"
                :loading="loadingProducts"
                size="small"
                style="width: 100%;"
                @change="(val: number) => handleProductChange(val, index)"
              >
                <a-select-option
                  v-for="p in productOptions"
                  :key="p.id"
                  :value="p.id"
                >
                  {{ p.name }}
                </a-select-option>
              </a-select>
            </template>
            <template v-if="column.key === 'quantity'">
              <a-input-number
                v-model:value="record.quantity"
                :min="0"
                :precision="2"
                size="small"
                style="width: 100%;"
                @change="() => calculateAmount(index)"
              />
            </template>
            <template v-if="column.key === 'unitPrice'">
              <a-input-number
                v-model:value="record.unitPrice"
                :min="0"
                :precision="2"
                size="small"
                style="width: 100%;"
                @change="() => calculateAmount(index)"
              />
            </template>
            <template v-if="column.key === 'amount'">
              ¥{{ record.amount?.toFixed(2) || '0.00' }}
            </template>
            <template v-if="column.key === 'action'">
              <a-button
                type="link"
                size="small"
                danger
                @click="handleRemoveItem(index)"
              >
                删除
              </a-button>
            </template>
          </template>
        </ArVxeTable>
      </div>

      <!-- 审批信息（只读） -->
      <div
        v-if="formData.submitTime || formData.approvalTime"
        class="form-section"
      >
        <h3 class="section-title">
          审批信息
        </h3>
        <a-descriptions
          bordered
          :column="3"
          size="small"
        >
          <a-descriptions-item
            v-if="formData.submitTime"
            label="提交时间"
          >
            {{ formData.submitTime }}
          </a-descriptions-item>
          <a-descriptions-item
            v-if="formData.approvalTime"
            label="审批时间"
          >
            {{ formData.approvalTime }}
          </a-descriptions-item>
          <a-descriptions-item
            v-if="formData.approvalComment"
            label="审批意见"
            :span="3"
          >
            {{ formData.approvalComment }}
          </a-descriptions-item>
          <a-descriptions-item
            v-if="formData.terminationTime"
            label="终止时间"
          >
            {{ formData.terminationTime }}
          </a-descriptions-item>
          <a-descriptions-item
            v-if="formData.terminationReason"
            label="终止原因"
            :span="3"
          >
            {{ formData.terminationReason }}
          </a-descriptions-item>
          <a-descriptions-item
            v-if="formData.archiveNo"
            label="归档编号"
          >
            {{ formData.archiveNo }}
          </a-descriptions-item>
          <a-descriptions-item
            v-if="formData.archiveTime"
            label="归档时间"
          >
            {{ formData.archiveTime }}
          </a-descriptions-item>
        </a-descriptions>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import ArVxeTable from '@/components/ArVxeTable/index.vue'
import { ref, reactive, computed, onMounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { message } from 'ant-design-vue'
import {
  ArrowLeftOutlined, SaveOutlined, SendOutlined, CheckOutlined,
  ThunderboltOutlined, StopOutlined, PlusCircleOutlined, UploadOutlined,
} from '@ant-design/icons-vue'
import type { UploadFile } from 'ant-design-vue'
import type { FileType } from 'ant-design-vue/es/upload/interface'
import {
  purchaseContractApi, ContractStatus,
  type PurchaseContract, type PurchaseContractItem,
} from '@/api/purchase-contract'
import { optionsApi } from '@/api/options'

defineOptions({ name: 'PurchaseContractForm' })
const router = useRouter()
const route = useRoute()

// ── 表单数据 ──────────────────────────────────────────
const formData = reactive<PurchaseContract & { items: PurchaseContractItem[] }>({
  id: 0,
  contractNo: '',
  supplierId: 0,
  supplierName: '',
  contractTitle: '',
  contractType: 'FRAMEWORK',
  contractStatus: ContractStatus.DRAFT,
  totalAmount: 0,
  executedAmount: 0,
  executedPercent: 0,
  startDate: '',
  endDate: '',
  paymentTerms: '',
  deliveryTerms: '',
  qualityStandard: '',
  warrantyPeriod: '',
  remark: '',
  contractFileUrl: '',
  items: [],
})

/**
 * 可编辑 = 草稿 或 已驳回 —— 与后端 `PurchaseContractServiceImpl` 的状态前置同口径：
 * updateContract / submitApproval 都明确放行 DRAFT 与 REJECTED（报错文案：「只有草稿或已驳回状态的合同可以编辑/提交审批」）。
 * 此处原先只认 DRAFT，把「驳回 → 修改 → 重提」这条回路在前端锁死了（后端允许、界面不给入口），属前后端口径不一致的 bug。
 * 同口径先例：finance/budget-plan/form.vue 用 !['draft','rejected'].includes(status)。
 * 后端 approve(rejected=true) 会把合同置为 REJECTED，submit/update 均放行该状态，故驳回单必须能改、能重提。
 */
const isEditable = computed(() => !formData.contractStatus
  || formData.contractStatus === ContractStatus.DRAFT
  || formData.contractStatus === ContractStatus.REJECTED)

const saving = ref(false)
const loadingOptions = ref(false)
const loadingProducts = ref(false)
const supplierOptions = ref<{ id: number; name: string }[]>([])
const productOptions = ref<{ id: number; name: string }[]>([])
const fileList = ref<UploadFile[]>([])

// ── 明细列配置 ──────────────────────────────────────────
const itemColumns = [
  { title: '序号', key: 'lineNo', width: 60, align: 'center' as const },
  { title: '商品名称', key: 'productName', width: 240 },
  { title: '数量', key: 'quantity', width: 120 },
  { title: '单价', key: 'unitPrice', width: 120 },
  { title: '金额', key: 'amount', width: 120, align: 'right' as const },
  { title: '合计', key: 'total', width: 120, align: 'right' as const },
  { title: '操作', key: 'action', width: 80, align: 'center' as const },
]

const itemsTotalAmount = computed(() => {
  return formData.items.reduce((sum, item) => sum + (item.amount || 0), 0)
})

/**
 * 合计行（原 AntD `#summary` 的 a-table-summary > a-table-summary-row）：
 * 改为 vxe 的 show-footer + footer-method。返回「按列顺序的一行值数组」，
 * 第 1 个空格自动复用到前 n-1 个单元格，从而让「合计:」横跨前 5 列、
 * 金额落在第 6 列（合计/金额列）、第 7 列（操作列）留空——与原 col-span=5 完全对齐。
 * 参数类型只声明用到的部分，避免依赖 vxe 内部类型（公共层由他人维护）。
 */
function itemFooterMethod({
  columns,
  data,
}: {
  columns: { field?: string }[]
  data: PurchaseContractItem[]
}): (string | number)[][] {
  const total = data.reduce((sum, row) => sum + (Number(row?.amount) || 0), 0)
  return [columns.map((_column, index) => {
    if (index === 0) return '合计:'
    if (index === columns.length - 3) return `¥${total.toFixed(2)}`
    return ''
  })]
}

// ── 商品筛选 ──────────────────────────────────────────
const filterOption = (input: string, option: any) => {
  return option.children?.()[0]?.children?.toLowerCase?.().includes(input.toLowerCase())
}

// ── 数据加载 ──────────────────────────────────────────
const loadOptions = async () => {
  loadingOptions.value = true
  try {
    // 往来单位统一后供应商＝biz_party(partyType=supplier)：与「资料→供应商」及采购订单同一口径。
    // 原 `supplierApi.list()` 该 API 根本没有该方法，调用即抛错且被 catch 吞掉，下拉恒空。
    supplierOptions.value = await optionsApi.getSuppliers()
  } catch (error) {
    console.warn('[采购合同] 加载供应商失败', error)
  } finally {
    loadingOptions.value = false
  }
}

const loadProducts = async () => {
  loadingProducts.value = true
  try {
    // 同上：`productApi.list()` 不存在（只有 page），下拉恒空。
    productOptions.value = await optionsApi.getProducts()
  } catch (error) {
    console.warn('[采购合同] 加载商品失败', error)
  } finally {
    loadingProducts.value = false
  }
}

const loadContract = async (id: number | string) => {
  try {
    const res = await purchaseContractApi.get(id)
    const data = (res as any).data || res
    Object.assign(formData, data)
    if (!formData.items) formData.items = []
  } catch (error) {
    console.warn('[采购合同] 加载合同失败', error)
    message.error('加载合同失败')
  }
}

// ── 事件处理 ──────────────────────────────────────────
const handleBack = () => {
  router.back()
}

const handleSupplierChange = (val: number) => {
  const supplier = supplierOptions.value.find(s => s.id === val)
  if (supplier) {
    formData.supplierName = supplier.name
  }
}

const handleAddItem = () => {
  formData.items.push({
    lineNo: formData.items.length + 1,
    productId: 0,
    productName: '',
    quantity: 0,
    unitPrice: 0,
    amount: 0,
  })
}

const handleRemoveItem = (index: number) => {
  formData.items.splice(index, 1)
  // 重新编号
  formData.items.forEach((item, idx) => {
    item.lineNo = idx + 1
  })
}

const handleProductChange = (val: number, index: number) => {
  const product = productOptions.value.find(p => p.id === val)
  if (product && formData.items[index]) {
    formData.items[index].productName = product.name
  }
}

const calculateAmount = (index: number) => {
  const item = formData.items[index]
  if (item) {
    item.amount = (item.quantity || 0) * (item.unitPrice || 0)
  }
}

// antd Upload 的 beforeUpload 回调参数是 FileType（File & { uid }），不是原生 File
const beforeUpload = (file: FileType) => {
  fileList.value.push({
    uid: file.uid,
    name: file.name,
    status: 'done',
    originFileObj: file,
  })
  return false
}

const handleRemoveFile = (file: UploadFile) => {
  const index = fileList.value.findIndex(f => f.uid === file.uid)
  if (index > -1) {
    fileList.value.splice(index, 1)
  }
}

const handleSaveDraft = async () => {
  saving.value = true
  try {
    if (formData.id) {
      await purchaseContractApi.update(formData.id, formData)
    } else {
      const res = await purchaseContractApi.create(formData)
      formData.id = (res as any).data || (res as any)
    }
    message.success('已保存')
  } catch {
    message.error('保存失败')
  } finally {
    saving.value = false
  }
}

const handleSubmit = async () => {
  if (!formData.contractTitle) {
    message.warning('请输入合同名称')
    return
  }
  if (!formData.supplierId) {
    message.warning('请选择供应商')
    return
  }
  saving.value = true
  try {
    // 先保存
    if (formData.id) {
      await purchaseContractApi.update(formData.id, formData)
    } else {
      const res = await purchaseContractApi.create(formData)
      formData.id = (res as any).data || (res as any)
    }
    // 再提交
    await purchaseContractApi.submit(formData.id, '提交审批')
    message.success('已提交审批')
    formData.contractStatus = ContractStatus.PENDING_APPROVAL
  } catch {
    message.error('提交失败')
  } finally {
    saving.value = false
  }
}

const handleApprove = async () => {
  saving.value = true
  try {
    await purchaseContractApi.approve(formData.id, 0, '审批通过', true)
    message.success('审批通过')
    formData.contractStatus = ContractStatus.APPROVED
  } catch {
    message.error('审批失败')
  } finally {
    saving.value = false
  }
}

const handleActivate = async () => {
  saving.value = true
  try {
    await purchaseContractApi.activate(formData.id)
    message.success('合同已激活')
    formData.contractStatus = ContractStatus.ACTIVE
  } catch {
    message.error('激活失败')
  } finally {
    saving.value = false
  }
}

const handleTerminate = async () => {
  saving.value = true
  try {
    await purchaseContractApi.terminate(formData.id, '手动终止')
    message.success('合同已终止')
    formData.contractStatus = ContractStatus.TERMINATED
  } catch {
    message.error('终止失败')
  } finally {
    saving.value = false
  }
}

const getStatusText = (status: ContractStatus): string => {
  const map: Record<ContractStatus, string> = {
    [ContractStatus.DRAFT]: '草稿',
    [ContractStatus.PENDING_APPROVAL]: '待审批',
    [ContractStatus.APPROVED]: '已审批',
    [ContractStatus.ACTIVE]: '生效中',
    [ContractStatus.COMPLETED]: '已完成',
    [ContractStatus.REJECTED]: '已驳回',
    [ContractStatus.TERMINATED]: '已终止',
    [ContractStatus.ARCHIVED]: '已归档',
  }
  return map[status] || '未知'
}

const getStatusColor = (status: ContractStatus): string => {
  const map: Record<ContractStatus, string> = {
    [ContractStatus.DRAFT]: 'default',
    [ContractStatus.PENDING_APPROVAL]: 'orange',
    [ContractStatus.APPROVED]: 'blue',
    [ContractStatus.ACTIVE]: 'green',
    [ContractStatus.COMPLETED]: 'cyan',
    [ContractStatus.REJECTED]: 'red',
    [ContractStatus.TERMINATED]: 'volcano',
    [ContractStatus.ARCHIVED]: 'purple',
  }
  return map[status] || 'default'
}

onMounted(async () => {
  await Promise.all([loadOptions(), loadProducts()])
  const id = route.query.id
  if (id) {
    // 合同主键是后端 Long 的字符串形态（雪花ID 19 位），Number() 会丢精度导致后端查不到，原样透传
    await loadContract(String(id))
  }
})
</script>

<style scoped>
.contract-form-page {
  display: flex;
  flex-direction: column;
  height: 100%;
  background: var(--surface-sunken);
}

.form-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 12px 24px;
  background: var(--surface);
  border-bottom: 1px solid var(--border-subtle);
  box-shadow: var(--shadow-xs);
}

.header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}

.order-no {
  font-size: 14px;
  font-weight: 500;
  color: var(--text-2);
  font-family: monospace;
}

.header-center {
  flex: 1;
  text-align: center;
}

.form-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  color: var(--text-1);
}

.header-right {
  display: flex;
  align-items: center;
  gap: 8px;
}

.form-body {
  flex: 1;
  overflow-y: auto;
  padding: 16px 24px;
}

.form-section {
  background: var(--surface);
  border-radius: var(--radius-sm);
  padding: 16px;
  margin-bottom: 16px;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.03);
}

.section-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--text-1);
  margin: 0 0 16px 0;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--border-subtle);
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.upload-area {
  padding: 8px 0;
}

.file-url {
  margin-top: 12px;
  padding: 8px 12px;
  background: var(--surface-sunken);
  border-radius: var(--radius-xs);
  font-size: 13px;
  color: var(--text-2);
}

.file-url a {
  color: var(--brand-500);
  margin-left: 8px;
}
</style>
