<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <!-- 已记账锁定提示 -->
      <a-alert
        v-if="isLocked"
        :message="`当前单据状态为「${statusText}」，已进入记账流程，内容不可修改`"
        type="warning"
        show-icon
        banner
        style="flex-shrink:0"
      />

      <BillFormPage
        v-model="formData"
        :mode="isLocked ? 'view' : undefined"
        :header="headerConfig"
        :basic-info-fields="basicInfoFields"
        :summary="summaryConfig"
        :footer="footerConfig"
        @action="handleAction"
        @field-change="handleFieldChange"
        @search-btn="handleSearchBtn"
        @draft="handleSaveDraft"
        @submit="handlePrimarySubmit"
      >
        <!-- ═══ 费用项明细表（5 列） ═══ -->
        <template #detail-table="{ onExpandChange }">
          <BillDetailTable
            :columns="detailColumns"
            v-model:data-source="formData.products"
            :summary-columns="tableSummaryColumns"
            :storage-key="'expense-doc-form-columns'"
            :view-mode="isLocked"
            @cell-change="handleCellChange"
            @expand-change="onExpandChange"
          >
            <template #actionCell="{ index, empty }">
              <template v-if="!empty">
                <a-space :size="2">
                  <a-button aria-label="新增" type="link" size="small" class="action-add-btn" :disabled="isLocked" @click="handleInsertRow(index)"><PlusCircleOutlined /></a-button>
                  <a-button aria-label="移除" type="link" size="small" class="action-del-btn" :disabled="isLocked" @click="handleRemoveRow(index)"><MinusCircleOutlined /></a-button>
                </a-space>
              </template>
              <template v-else>
                <a-space :size="2">
                  <a-button aria-label="新增" type="link" size="small" class="action-add-btn" :disabled="isLocked" @click="handleAddRow()"><PlusCircleOutlined /></a-button>
                  <a-button aria-label="移除" type="link" size="small" class="action-del-btn" disabled><MinusCircleOutlined /></a-button>
                </a-space>
              </template>
            </template>

            <!-- 费用编号 = 费用科目：点击单元格弹「会计科目选择」（对标 ql361 的明细点单元格弹选择框） -->
            <template #expenseSubjectCell="{ record }">
              <span
                class="subject-cell"
                :class="{ 'is-empty': !record.expenseCode, 'is-locked': isLocked }"
                @click="openExpenseSubjectPicker(record)"
              >
                <template v-if="record.expenseCode">
                  <span class="subject-cell-code">{{ record.expenseCode }}</span>
                  <span>{{ record.expenseName }}</span>
                </template>
                <template v-else>
                  点击选择费用科目
                </template>
              </span>
            </template>
          </BillDetailTable>
        </template>

        <!-- ═══ 备注 + 单据信息 ═══ -->
        <template #bottom-extra>
          <div class="remark-section">
            <div class="remark-row">
              <span class="remark-label">摘要</span>
              <a-input v-model:value="formData.summary" size="small" class="remark-input" placeholder="请输入摘要" :disabled="isLocked" />
            </div>
            <div class="remark-row">
              <span class="remark-label">单据备注</span>
              <a-input v-model:value="formData.remark" size="small" class="remark-input" placeholder="请输入单据备注" :disabled="isLocked" />
            </div>
          </div>
          <div class="doc-info-row">
            <span class="doc-info-item">单据状态 <a-tag :color="statusColor">{{ statusText }}</a-tag></span>
            <span class="doc-info-item">审批状态 <a-tag :color="approvalStatusColor">{{ approvalStatusText }}</a-tag></span>
            <span v-if="currentApprovalStatus === '1'" class="doc-info-item">当前审批人 <a-tag color="orange">{{ formData.currentApproverName || '-' }}</a-tag></span>
            <span class="doc-info-item">制单人 <a-tag color="blue">{{ formData.creatorName || currentUserName || '系统' }}</a-tag></span>
            <span class="doc-info-item">制单时间 {{ formData.createTime || formatNow() }}</span>
            <span class="doc-info-item">打印次数 {{ formData.printCount || 0 }}</span>
            <span v-if="formData.bookkeepingTime" class="doc-info-item">记账时间 {{ formData.bookkeepingTime }}</span>
          </div>
        </template>
      </BillFormPage>

      <!-- ═══ 配置弹窗：页面配置/打印设置 ═══ -->
      <a-modal v-model:open="showFormConfig" title="配置" :width="760" :footer="null" destroy-on-close>
        <a-tabs v-model:active-key="configModalTab" size="small">
          <!-- Tab 1: 页面配置 -->
          <a-tab-pane key="pageConfig" tab="页面配置">
            <p class="config-hint">勾选后自动保存，该设置对所有操作员生效</p>
            <ArVxeTable :columns="pageConfigTableColumns" :data-source="pageConfigFields" :pagination="false" size="small" row-key="key" :scroll="{ x: 'max-content' }">
              <template #bodyCell="{ column, record }">
                <template v-if="column.key === 'displayName'">
                  <a-input v-model:value="record.displayName" size="small" @blur="saveFormConfig" />
                </template>
                <template v-if="column.key === 'visible'">
                  <a-checkbox :checked="record.visible" @change="(e: any) => handlePageConfigFieldVisibleChange(record.key, e.target.checked)" />
                </template>
                <template v-if="column.key === 'enterJump'">
                  <a-checkbox :checked="record.enterJump" @change="(e: any) => handlePageConfigEnterJumpChange(record.key, e.target.checked)" />
                </template>
              </template>
            </ArVxeTable>
          </a-tab-pane>
          <!-- Tab 2: 打印设置 -->
          <a-tab-pane key="printSettings" tab="打印设置">
            <a-form layout="horizontal" :label-col="{ span: 6 }" :wrapper-col="{ span: 16 }">
              <a-form-item label="打印模板">
                <a-select v-model:value="formData.printTemplate" size="small" style="width:100%" @change="saveFormConfig">
                  <a-select-option value="standard">标准模板</a-select-option>
                  <a-select-option value="simple">简化模板</a-select-option>
                  <a-select-option value="detailed">详细模板</a-select-option>
                </a-select>
              </a-form-item>
              <a-form-item label="打印选项">
                <a-checkbox v-model:checked="formData.printAlwaysLastTemplate" @change="saveFormConfig">始终使用最后一次打印的模板，打印时不再选择</a-checkbox>
                <br />
                <a-checkbox v-model:checked="formData.printAfterSubmit" @change="saveFormConfig">记账后立即打印</a-checkbox>
              </a-form-item>
            </a-form>
          </a-tab-pane>
        </a-tabs>
      </a-modal>

      <!-- ═══ 提交审批弹窗（与费用审批工作台共用） ═══ -->
      <SubmitApprovalModal
        v-model:open="showSubmitApproval"
        :record="approvalRecord"
        @success="handleSubmitApprovalSuccess"
      />

      <!-- ═══ 更多账户弹窗（付款账户2-4） ═══ -->
      <a-modal v-model:open="showMoreAccount" title="更多账户" :width="720" ok-text="确定" cancel-text="取消" @ok="handleMoreAccountOk">
        <div class="more-account-hint">最多可配置 3 个（付款账户2/3/4），本单金额 = Σ费用项金额 = Σ付款金额。</div>
        <ArVxeTable :columns="moreAccountColumns" :data-source="moreAccounts" :pagination="false" size="small" row-key="rowKey" :scroll="{ x: 'max-content' }">
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'payAccount'">
              <!-- 付款账户 = finance_account 主数据（不是会计科目），用可搜索下拉即可 -->
              <a-select
                v-model:value="record.accountId"
                show-search
                size="small"
                style="width:100%"
                :options="accountOptions"
                :filter-option="(input: string, option: any) => String(option?.label || '').toLowerCase().includes(input.toLowerCase())"
                placeholder="选择付款账户"
                @change="(v:any) => handleMoreAccountChange(record, v)"
              />
            </template>
            <template v-if="column.key === 'payAmount'">
              <a-input-number v-model:value="record.amount" size="small" :min="0" :precision="2" style="width:100%" placeholder="金额" />
            </template>
            <template v-if="column.key === 'action'">
              <a-button type="link" size="small" @click="removeMoreAccount(record)">删除</a-button>
            </template>
          </template>
        </ArVxeTable>
      </a-modal>
    </PageContainer>
  <!-- 打印：按单据打印 -->
  <PrintDialog
    ref="printDialogRef"
    page-code="finance-expense-doc"
    :document-id="printData.id"
    :print-data="printData"
  />

  <!-- ═══ 会计科目选择（明细「费用编号/费用名称」与「付款账户」共用，对标 ql361 的 accountlistEditor）═══ -->
  <SubjectPickerModal
    v-model:open="subjectPicker.open"
    :title="subjectPicker.title"
    :subject-type="subjectPicker.subjectType"
    :direction="subjectPicker.direction"
    :under-codes="subjectPicker.underCodes"
    @select="onSubjectPicked"
  />
  </ErrorBoundary>
</template>

<script setup lang="ts">
import ArVxeTable from '@/components/ArVxeTable/index.vue'
import { computed, ref, reactive, watch, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import {
  ClockCircleOutlined, PrinterOutlined, SettingOutlined, AuditOutlined,
  MinusCircleOutlined, PlusCircleOutlined,
} from '@ant-design/icons-vue'
import SubmitApprovalModal from '@/views/finance/expense-approval/SubmitApprovalModal.vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import BillFormPage from '@/components/BillFormPage/index.vue'
import BillDetailTable from '@/components/BillFormPage/BillDetailTable/index.vue'
import type { DetailColumnConfig } from '@/components/BillFormPage/BillDetailTable/types'
import type { BillHeaderConfig, BasicInfoField, SummaryRow, BillFooterConfig } from '@/components/BillFormPage/types'
import { useBillForm } from '@/components/BillFormPage/useBillForm'
import { expenseDocApi } from '@/api/finance'
import { userPageConfigApi } from '@/api/erp'
import SubjectPickerModal from '@/components/business/SubjectPickerModal/index.vue'
import optionsApi from '@/api/options'
import { useUserStore } from '@/stores/user'
import PrintDialog from '@/components/PrintDialog/index.vue'

defineOptions({ name: 'ExpenseDocForm' })

const router = useRouter()
const userStore = useUserStore()
const currentUserName = computed(() => userStore?.userInfo?.nickname || userStore?.userInfo?.username || '')
const currentUserId = computed(() => userStore?.userInfo?.id)

// ═══ 状态枚举（0草稿 1已记账 2已取消） ═══
const STATUS_MAP: Record<string, { text: string; color: string }> = {
  '0': { text: '草稿', color: 'default' },
  '1': { text: '已记账', color: 'blue' },
  '2': { text: '已取消', color: 'red' },
}

// ═══ 审批状态枚举（0未提交 1审批中 2审批通过 3审批驳回） ═══
const APPROVAL_STATUS_MAP: Record<string, { text: string; color: string }> = {
  '0': { text: '未提交', color: 'default' },
  '1': { text: '审批中', color: 'orange' },
  '2': { text: '审批通过', color: 'green' },
  '3': { text: '审批驳回', color: 'red' },
}

function currentOperator() {
  return {
    id: userStore?.userId || userStore?.userInfo?.id || 0,
    name: currentUserName.value || '系统',
  }
}

function toDateStr(v: any): string {
  if (!v) return ''
  if (typeof v === 'string') return v.slice(0, 10)
  return String(v).slice(0, 10)
}

// 本单金额 = Σ费用项明细金额
const billTotal = computed(() =>
  formData.products.reduce((s: number, p: any) => s + (Number(p.amount) || 0), 0)
)

// ═══ useBillForm ═══
async function createWithStatus(data: any) {
  const { status, ...payload } = data
  const res: any = await expenseDocApi.saveDraft({ ...payload })
  const created = res?.data || res
  if (status >= 1 && created?.id) {
    const u = currentOperator()
    await expenseDocApi.confirm(created.id, u.id, u.name)
  }
  return created
}

async function updateWithStatus(id: number, data: any) {
  const { status, ...payload } = data
  const res: any = await expenseDocApi.update({ ...payload, id })
  if (status >= 1) {
    const u = currentOperator()
    await expenseDocApi.confirm(id, u.id, u.name)
  }
  return res?.data || res
}

const {
  formData,
  loadingOptions,
  saving,
  optionRefs,
  effectiveMode,
  handleAddProduct,
  handleRemoveProduct,
  handleFieldChange: baseFieldChange,
  handleSaveDraft,
  handleSubmit,
} = useBillForm({
  billPrefix: 'YBFYD',
  api: {
    create: createWithStatus,
    update: updateWithStatus,
    getById: async (id: number | string) => {
      const res: any = await expenseDocApi.getById(id)
      const data = res?.data || res || {}
      return {
        ...data,
        orderNo: data.docNo || '',
        date: toDateStr(data.docDate) || '',
        // 费用归属（0=往来单位费用 / 1=内部费用）**必须回显**：
        // 漏了会一律落在默认值 0 上 —— 同步过来的内部费用单据打开时会被显示成
        // 「往来单位费用」，还会多出一个根本不该有的「往来单位」框。
        expenseType: data.expenseType ?? 0,
        partnerId: data.partnerId,
        partnerCode: data.partnerCode || '',
        partnerName: data.partnerName || '',
        handlerId: data.handlerId,
        handlerName: data.handlerName || '',
        deptId: data.deptId || undefined,
        deptName: data.deptName || '',
        // 付款账户 1-4（同步过来的已支出单据靠这些列表达「从哪个账户支出、各支出多少」）
        payAccountId: data.payAccountId,
        payAccountName: data.payAccountName || '',
        paySubjectCode: data.paySubjectCode || '',
        payAmount: data.payAmount ?? 0,
        payAccount2Id: data.payAccount2Id,
        payAccount2Name: data.payAccount2Name || '',
        paySubjectCode2: data.paySubjectCode2 || '',
        payAmount2: data.payAmount2 ?? 0,
        payAccount3Id: data.payAccount3Id,
        payAccount3Name: data.payAccount3Name || '',
        paySubjectCode3: data.paySubjectCode3 || '',
        payAmount3: data.payAmount3 ?? 0,
        payAccount4Id: data.payAccount4Id,
        payAccount4Name: data.payAccount4Name || '',
        paySubjectCode4: data.paySubjectCode4 || '',
        payAmount4: data.payAmount4 ?? 0,
        summary: data.summary || '',
        attachment: data.attachment || '',
        remark: data.remark || '',
        creatorName: data.creatorName || '',
        createTime: data.createTime || '',
        printCount: data.printCount || 0,
        approvalStatus: data.approvalStatus ?? 0,
        approvalLevel: data.approvalLevel ?? 0,
        totalApprovalLevel: data.totalApprovalLevel ?? 3,
        currentApproverName: data.currentApproverName || '',
        submitTime: data.submitTime || '',
        billTotal: data.totalAmount ?? 0,
        items: (data.items || []).map((d: any, i: number) => ({
          id: d.id || `detail-${i}`,
          lineNo: d.lineNo || i + 1,
          expenseCode: d.expenseCode || '',
          expenseName: d.expenseName || '',
          subjectCode: d.subjectCode || d.expenseCode || '',
          subjectName: d.subjectName || d.expenseName || '',
          amount: d.amount ?? 0,
          remark: d.remark || '',
        })),
      }
    },
  },
  redirectPath: '/finance/expense-doc/index',
  codeApiPath: '/erp/finance/expense-doc/next-no',
  optionTypes: ['customers', 'users'],
  fields: [
    { key: 'expenseType', label: '费用类型', type: 'select', required: true },
    { key: 'partnerId', label: '往来单位', type: 'select' },
    { key: 'handlerId', label: '经手人', type: 'select', required: true },
    { key: 'date', label: '单据日期', type: 'date', required: true },
  ],
  productDefaults: {
    // expenseCode = 费用科目（用户从「费用编号」下拉里选），expenseName 由它带出来
    expenseCode: '', expenseName: '', subjectCode: '', subjectName: '', amount: 0, remark: '',
  },
  onFieldChange: (fieldKey, val, fd) => {
    if (fieldKey === 'expenseType') {
      // 往来单位费用 ⇄ 内部费用
      if (Number(val) === 1) {
        fd.partnerId = undefined
        fd.partnerCode = ''
        fd.partnerName = ''
      }
    }
    if (fieldKey === 'partnerId') {
      const c = optionRefs.customers.find((x: any) => x.id === val)
      fd.partnerName = c?.name || ''
      fd.partnerCode = c?.code || ''
    }
    if (fieldKey === 'handlerId') {
      const u = optionRefs.users.find((x: any) => x.id === val)
      fd.handlerName = u?.name || ''
    }
    if (fieldKey === 'deptId') {
      const d = departmentOptions.value.find((x: any) => x.id === val)
      fd.deptName = d?.name || ''
    }
    if (fieldKey === 'payAccountId') {
      const acc = accountOptions.value.find((x: any) => x.value === val)
      fd.payAccountName = acc?.name || acc?.label || ''
      fd.paySubjectCode = acc?.code || ''
    }
  },
  transformPayload: (fd, status) => ({
    status,
    id: fd.id || undefined,
    docNo: fd.orderNo || undefined,
    expenseType: Number(fd.expenseType) || 0,
    docDate: fd.date || undefined,
    partnerId: fd.partnerId,
    partnerCode: fd.partnerCode || undefined,
    partnerName: fd.partnerName || undefined,
    handlerId: fd.handlerId,
    handlerName: fd.handlerName || undefined,
    deptId: fd.deptId || undefined,
    deptName: fd.deptName || undefined,
    // 账户 id 一律走 safeAccountId：同步单据只有账户名、没有 id（兜底选项的 value 是
    // `name:xxx` 占位），直接提交会往 bigint 列写字符串 ⇒ 整单保存失败
    payAccountId: safeAccountId(fd.payAccountId),
    payAccountName: fd.payAccountName || undefined,
    paySubjectCode: fd.paySubjectCode || undefined,
    payAmount: Number(fd.payAmount) || 0,
    payAccount2Id: safeAccountId(fd.payAccount2Id),
    payAccount2Name: fd.payAccount2Name || undefined,
    paySubjectCode2: fd.paySubjectCode2 || undefined,
    payAmount2: Number(fd.payAmount2) || 0,
    payAccount3Id: safeAccountId(fd.payAccount3Id),
    payAccount3Name: fd.payAccount3Name || undefined,
    paySubjectCode3: fd.paySubjectCode3 || undefined,
    payAmount3: Number(fd.payAmount3) || 0,
    payAccount4Id: safeAccountId(fd.payAccount4Id),
    payAccount4Name: fd.payAccount4Name || undefined,
    paySubjectCode4: fd.paySubjectCode4 || undefined,
    payAmount4: Number(fd.payAmount4) || 0,
    summary: fd.summary || undefined,
    attachment: fd.attachment || undefined,
    remark: fd.remark || undefined,
    creatorName: fd.creatorName || undefined,
    items: (fd.products || [])
      .filter((p: any) => Number(p.amount) > 0 || (p.expenseName || '').trim())
      .map((p: any, i: number) => ({
        lineNo: i + 1,
        expenseCode: p.expenseCode || '',
        expenseName: p.expenseName || '',
        // 科目编码/名称与费用编号/名称同源（费用名称就是费用科目，对标 ql361 的 acode/afullname）
        subjectCode: p.subjectCode || p.expenseCode || '',
        subjectName: p.subjectName || p.expenseName || '',
        amount: Number(p.amount) || 0,
        remark: p.remark || '',
      })),
  }),
})

// 初始化默认值
if (!formData.date) formData.date = new Date().toISOString().slice(0, 10)
if (formData.expenseType === undefined) formData.expenseType = 0
for (const key of ['partnerName', 'partnerCode', 'handlerName', 'deptName', 'summary', 'attachment', 'remark', 'sourceNo', 'creatorName', 'createTime', 'payAccountName']) {
  if (formData[key] === undefined) formData[key] = ''
}
for (const key of ['payAmount', 'payAmount2', 'payAmount3', 'payAmount4', 'printCount']) {
  if (formData[key] === undefined) formData[key] = 0
}
for (const key of ['printAlwaysLastTemplate', 'printAfterSubmit']) {
  if (formData[key] === undefined) formData[key] = false
}
if (formData.status === undefined) formData.status = '0'
if (formData.approvalStatus === undefined) formData.approvalStatus = 0
if (formData.totalApprovalLevel === undefined) formData.totalApprovalLevel = 3

// 同步「本单金额」表头字段
watch(billTotal, (val) => {
  formData.billTotal = Number(val.toFixed(2))
}, { immediate: true })
if (formData.billTotal === undefined) formData.billTotal = 0

// ═══ 计算属性 ═══
const currentStatus = computed(() => String(formData.status ?? '0'))
const statusText = computed(() => STATUS_MAP[currentStatus.value]?.text || '草稿')
const statusColor = computed(() => STATUS_MAP[currentStatus.value]?.color || 'default')
const currentApprovalStatus = computed(() => String(formData.approvalStatus ?? '0'))
const approvalStatusText = computed(() => APPROVAL_STATUS_MAP[currentApprovalStatus.value]?.text || '未提交')
const approvalStatusColor = computed(() => APPROVAL_STATUS_MAP[currentApprovalStatus.value]?.color || 'default')
// 已记账 或 审批中 的单据锁定编辑；已驳回可继续修改后重新提交审批
const isLocked = computed(() =>
  effectiveMode.value === 'edit' && (currentStatus.value !== '0' || currentApprovalStatus.value === '1'))

// 可提交审批：草稿 且 未提交/已驳回
const canSubmitApproval = computed(() =>
  effectiveMode.value === 'edit' && !isLocked.value
  && currentStatus.value === '0'
  && (currentApprovalStatus.value === '0' || currentApprovalStatus.value === '3'))

const showSubmitApproval = ref(false)
const approvalRecord = computed(() => ({
  id: formData.id,
  docNo: formData.orderNo,
  totalAmount: billTotal.value,
  totalApprovalLevel: formData.totalApprovalLevel,
}))

function handleSubmitApprovalSuccess() {
  reloadApprovalState()
}

/** 提交审批后回读审批字段（审批状态/级别/当前审批人/提交时间） */
async function reloadApprovalState() {
  const id = formData.id
  if (!id) return
  try {
    const res: any = await expenseDocApi.getById(id)
    const data = res?.data || res || {}
    formData.approvalStatus = data.approvalStatus ?? 0
    formData.approvalLevel = data.approvalLevel ?? 0
    formData.totalApprovalLevel = data.totalApprovalLevel ?? 3
    formData.currentApproverName = data.currentApproverName || ''
    formData.submitTime = data.submitTime || ''
  } catch (error) {
    console.warn('[费用单] 回读审批状态失败', error)
  }
}

// ═══ 页眉配置 ═══
const headerConfig = computed<BillHeaderConfig>(() => ({
  title: '费用单',
  orderNo: formData.orderNo,
  showAttachment: true,
  actions: [
    { key: 'print', label: '打印(F8)', icon: PrinterOutlined },
    ...(canSubmitApproval.value ? [{ key: 'submitApproval', label: '提交审批', icon: AuditOutlined }] : []),
    { key: 'history', label: '历史', icon: ClockCircleOutlined },
    { key: 'config', label: '配置', icon: SettingOutlined },
  ],
}))

// ═══ 基本信息字段（页面配置含隐藏 17 项） ═══
const ALL_BASIC_INFO_FIELDS: BasicInfoField[] = [
  { key: 'orderNo', label: '编号', type: 'input', inlineLabel: true, width: 200, disabled: true },
  { key: 'expenseType', label: '费用类型', type: 'select', required: true, inlineLabel: true, width: 180 },
  { key: 'partnerId', label: '往来单位', type: 'select', inlineLabel: true, width: 220, searchBtn: '+Q' },
  { key: 'partnerCode', label: '往来编号', type: 'input', inlineLabel: true, width: 120, disabled: true },
  { key: 'handlerId', label: '经手人', type: 'select', required: true, inlineLabel: true, width: 180, searchBtn: '+Q' },
  { key: 'deptId', label: '部门', type: 'select', inlineLabel: true, width: 160, searchBtn: '+Q' },
  { key: 'date', label: '单据日期', type: 'date', required: true, inlineLabel: true, width: 160 },
  { key: 'payAccountId', label: '付款账户', type: 'select', inlineLabel: true, width: 220 },
  { key: 'payAmount', label: '付款金额', type: 'number', inlineLabel: true, width: 150, precision: 2 },
  { key: 'moreAccount', label: '更多账户', type: 'input', inlineLabel: true, width: 150, searchBtn: '···' },
  { key: 'auditorName', label: '审核人', type: 'display', inlineLabel: true, width: 100 },
  { key: 'summary', label: '摘要', type: 'input', inlineLabel: true, width: 260 },
  { key: 'remark', label: '单据备注', type: 'input', inlineLabel: true, width: 260 },
  { key: 'creatorName', label: '制单人', type: 'display', inlineLabel: true, width: 100 },
  { key: 'createTime', label: '制单时间', type: 'input', inlineLabel: true, width: 200, disabled: true },
  { key: 'printCount', label: '打印次数', type: 'display', inlineLabel: true, width: 90 },
  { key: 'billTotal', label: '本单金额', type: 'number', inlineLabel: true, width: 150, precision: 2, disabled: true },
]

const DEFAULT_HIDDEN_FIELDS = ['deptId', 'auditorName', 'summary']
type FieldConfig = { visible: boolean; enterJump: boolean }
const pageConfig = reactive<Record<string, FieldConfig>>({})
for (const f of ALL_BASIC_INFO_FIELDS) {
  pageConfig[f.key] = {
    visible: !DEFAULT_HIDDEN_FIELDS.includes(f.key),
    enterJump: ['select', 'date', 'number', 'input'].includes(f.type),
  }
}

const FORM_CONFIG_MODULE = 'expense-doc'
const FORM_CONFIG_PAGE = 'form'

async function loadFormConfig() {
  try {
    const raw = await userPageConfigApi.get(FORM_CONFIG_MODULE, FORM_CONFIG_PAGE)
    if (!raw) return
    const parsed = typeof raw === 'string' ? JSON.parse(raw) : raw
    if (parsed.fields && typeof parsed.fields === 'object') {
      Object.keys(parsed.fields).forEach((k) => {
        if (pageConfig[k]) {
          pageConfig[k].visible = parsed.fields[k].visible !== false
          pageConfig[k].enterJump = !!parsed.fields[k].enterJump
        }
      })
    }
  } catch { /* API 不可用时保持默认 */ }
}

async function saveFormConfig() {
  const payload = {
    fields: Object.fromEntries(Object.entries(pageConfig).map(([k, v]) => [k, { visible: v.visible, enterJump: v.enterJump }])),
    defaults: {
      printTemplate: formData.printTemplate,
      printAlwaysLastTemplate: formData.printAlwaysLastTemplate,
      printAfterSubmit: formData.printAfterSubmit,
    },
  }
  try {
    await userPageConfigApi.save(FORM_CONFIG_MODULE, FORM_CONFIG_PAGE, JSON.stringify(payload))
  } catch { /* 静默失败 */ }
}

const showFormConfig = ref(false)
const configModalTab = ref('pageConfig')
const departmentOptions = ref<any[]>([])
const accountOptions = ref<any[]>([])

async function loadExtraOptions() {
  try { departmentOptions.value = await optionsApi.getDepartments() } catch { departmentOptions.value = [] }
  loadAccounts()
}

/**
 * 付款账户的可选项 = **财务账户主数据**（`finance_account`：农业银行一 / 微信账户 / 支付宝账户…）。
 *
 * ⚠️ 别跟「会计科目」混了：ql361 那边"付款账户"确实是会计科目（所以他们弹科目树，
 * `underpnode=1001,1002`），但**我们这边账户是独立主数据**，字段 `pay_account_id` 指向
 * `finance_account.id`。若把选项池换成科目 id，提交的值就落到了错误的语义上
 * （后端按 id 反查 `finance_account` 会查不到，科目编码也随之丢失）。
 */
async function loadAccounts() {
  try {
    accountOptions.value = (await optionsApi.getAccounts()).map((a: any) => ({
      label: a.name,
      value: a.id,
      code: a.code || '',
      name: a.name,
    }))
  } catch {
    accountOptions.value = []
  }
}

// ═══ 会计科目选择（明细「费用编号/费用名称」+ 单头「付款账户」共用）═══
//
// 对标 ql361：这几处都不是自由输入，也不是通用下拉，而是点击后弹出**同一个**
// 「会计科目选择」对话框（`editorViewName:"accountlistEditor"`），只是过滤范围不同：
//   · 明细「费用编号/费用名称」→ 损益类 + 借方（我们的 subject_type=5, direction=1）
//   · 单头「付款账户 / 付款账户2-4」→ 限定在 1001 库存现金 / 1002 银行存款 及其下级
//     （ql361 是 `underpnode:'0000100001,0000100002'`、`jd:-1`）
const subjectPicker = reactive<{
  open: boolean
  target: 'expense'
  record: any
  title: string
  subjectType?: number
  direction?: number
  underCodes: string[]
}>({
  open: false,
  target: 'expense',
  record: null,
  title: '会计科目选择',
  subjectType: 5,
  direction: 1,
  underCodes: [],
})

/** 明细：点「费用编号」单元格 → 选费用科目 */
function openExpenseSubjectPicker(record: any) {
  if (isLocked.value) return
  subjectPicker.target = 'expense'
  subjectPicker.record = record
  subjectPicker.title = '会计科目选择'
  subjectPicker.subjectType = 5      // 损益类
  subjectPicker.direction = 1        // 借方（费用）
  subjectPicker.underCodes = []
  subjectPicker.open = true
}

// 「付款账户」回显兜底：同步过来的单据**只有账户名、没有账户 id**
//（ql361 的 afullname1 → pay_account_name，付款账户 id 我们没解析），
// 选项池里当然也没有它 —— 不兜底的话这个框会一片空白，看不到"从哪个账户支出的"。
// 这里用记录上的名称补一个选项（value 取 id，没有 id 时退化成名称，保存时会被过滤掉）。
watch(() => formData.payAccountName, (name: string) => {
  if (!name) return
  const key = formData.payAccountId ?? `name:${name}`
  const exists = accountOptions.value.some((o: any) => String(o.value) === String(key))
  if (exists) return
  accountOptions.value = [
    {
      label: `${formData.paySubjectCode || ''} ${name}`.trim(),
      value: key,
      code: formData.paySubjectCode || '',
      name,
    },
    ...accountOptions.value,
  ]
}, { immediate: true })

/**
 * 付款账户 id 只允许写**数字**。
 * 同步单据没有账户 id，上面兜底时用的是 `name:xxx` 这种占位值 —— 直接提交会往
 * bigint 列写字符串，后端整单保存失败。非数字一律按「未设置」处理（名称仍然落库）。
 */
function safeAccountId(v: any): number | undefined {
  return typeof v === 'number' && Number.isFinite(v) ? v : undefined
}

function onSubjectPicked(s: { id?: number; subjectCode: string; subjectName: string }) {
  if (subjectPicker.record) {
    // 「费用编号」= 科目编码、「费用名称」= 科目名称；同时落 subjectCode/subjectName
    // （ExpenseItem 本来就有这两列，后端 replaceItems 已支持）
    const r = subjectPicker.record
    r.expenseCode = s.subjectCode
    r.expenseName = s.subjectName
    r.subjectCode = s.subjectCode
    r.subjectName = s.subjectName
  }
  subjectPicker.open = false
}

const EXPENSE_TYPE_OPTIONS = [
  { label: '往来单位费用', value: 0 },
  { label: '内部费用', value: 1 },
]

// 「内部费用」没有往来单位 —— 对标 ql361：内部费用单的校验里压根没有往来单位，
// 只有 `case 0`（往来单位费用）才要求 `if (i.did) break; showMessage("往来单位费用单，需要填写往来单位!")`。
const isInternalExpense = computed(() => Number(formData.expenseType) === 1)

const basicInfoFields = computed<BasicInfoField[]>(() =>
  ALL_BASIC_INFO_FIELDS
    .filter(f => pageConfig[f.key]?.visible !== false)
    // 内部费用 ⇒ 页面上不出现「往来单位 / 往来编号」两个框
    .filter(f => !(isInternalExpense.value && (f.key === 'partnerId' || f.key === 'partnerCode')))
    .map<BasicInfoField>(f => {
      let next: BasicInfoField = { ...f }
      if (f.key === 'expenseType') next = { ...next, options: EXPENSE_TYPE_OPTIONS }
      else if (f.key === 'partnerId') next = { ...next, options: (optionRefs.customers || []).map((c: any) => ({ label: c.name + (c.code ? `(${c.code})` : ''), value: c.id })), loading: loadingOptions.value }
      else if (f.key === 'handlerId') next = { ...next, options: (optionRefs.users || []).map((u: any) => ({ label: u.name, value: u.id })), loading: loadingOptions.value }
      else if (f.key === 'deptId') next = { ...next, options: (departmentOptions.value || []).map((d: any) => ({ label: d.name, value: d.id })), loading: loadingOptions.value }
      else if (f.key === 'payAccountId') next = { ...next, options: accountOptions.value, loading: loadingOptions.value }
      // 已记账 / 审批中的单据**整单只读** —— 同步过来已过账的费用单尤其如此：
      // 「往来单位费用 / 内部费用」的归属、付款账户与付款金额都不允许再改（ql361 同口径：
      // setReadonly 在 status ∈ {10,11,12,14,20} 时把 selectedType 也 set("disabled", true)）。
      if (isLocked.value) next.disabled = true
      return next
    })
)

const pageConfigFields = computed(() =>
  ALL_BASIC_INFO_FIELDS.map((f, i) => ({
    key: f.key,
    index: i + 1,
    name: f.label,
    displayName: f.label,
    visible: pageConfig[f.key]?.visible !== false,
    enterJump: pageConfig[f.key]?.enterJump ?? false,
  }))
)

const pageConfigTableColumns = [
  { title: '序号', key: 'index', width: 60 },
  { title: '名称', key: 'name', width: 120 },
  { title: '显示名', key: 'displayName', width: 160 },
  { title: '显示', key: 'visible', width: 70, align: 'center' as const },
  { title: '回车键跳转', key: 'enterJump', width: 100, align: 'center' as const },
]

function handlePageConfigFieldVisibleChange(fieldKey: string, visible: boolean) {
  if (pageConfig[fieldKey]) pageConfig[fieldKey].visible = visible
  saveFormConfig()
}

function handlePageConfigEnterJumpChange(fieldKey: string, checked: boolean) {
  if (pageConfig[fieldKey]) pageConfig[fieldKey].enterJump = checked
  saveFormConfig()
}

// ═══ 摘要面板 ═══
const summaryConfig = computed<SummaryRow[]>(() => [
  { label: '本单金额', value: `¥${billTotal.value.toFixed(2)}`, statusLabel: statusText.value },
])

// ═══ 页脚 ═══
const footerConfig = computed<BillFooterConfig>(() => ({
  amountLabel: '本单金额',
  amountValue: `¥${billTotal.value.toFixed(2)}`,
  amountHighlight: true,
  draftBtnText: isLocked.value ? undefined : '保存草稿',
  draftShortcut: isLocked.value ? undefined : 'Ctrl+S',
  primaryBtnText: isLocked.value ? undefined : '记账',
  primaryShortcut: isLocked.value ? undefined : 'Ctrl+Enter',
  saving: saving.value,
}))

// ═══ 费用项明细列（5 列） ═══
//
// ⚠️ 「费用编号 / 费用名称」不是自由输入，而是**用户从费用科目里选**——
// 对标 ql361 的费用单源码（`desktop/views/bill/finance/FeeBill.js`）：
//
//   {field:"acode",     label:"费用编号", editOn:"click",
//    editorArgs:{ editorViewName:"accountlistEditor", valueAttr:"code",
//                 viewConfig:{title:"会计科目选择"},
//                 getViewParam:()=>({root:"00004", showtree:true, jd:"1", shieldShopFee:true, …}),
//                 onGetSearchMap:()=>({fullname:"afullname", tnode:"tnode", code:"acode"})}}
//   {field:"afullname", label:"费用名称", editorArgs:{… valueAttr:"fullname" …}}
//   {field:"totalmoney", label:"金额", editorCondition:"#{acode} && !#{iscontractmoney}"}
//
// 即：两列都是**会计科目选择器**（root=损益类、jd=借方），选中后回填 acode/afullname；
// **金额列必须先有科目才能编辑**（editorCondition）。我们对应的是「费用类型」页的同一批科目
// （`finance_account_subject` 里 subject_type=5 损益类 + direction=1 借方）。
//
// 用 computed 而不是常量数组：科目选项是异步加载的，常量数组里 `options` 会停在初始的空数组上
// （列定义不会跟着 ref 更新）。
const detailColumns = computed<DetailColumnConfig[]>(() => [
  { key: 'rowNo', title: '', type: 'rowNo', width: 40, fixed: 'left' },
  { key: 'action', title: '操作', type: 'action', slotName: 'actionCell', width: 80, fixed: 'left' },
  // 用 slot 自己渲染「点击单元格 → 弹「会计科目选择」对话框」，而不是 select 内联下拉：
  //   · ql361 就是点击单元格弹对话框（editOn:"click" + accountlistEditor）；
  //   · BillDetailTable 内置的 modalPicker 走的是**商品选择器**（openProductPicker），
  //     只在 key='productId' 时有意义，科目列用不了。
  { key: 'expenseCode', title: '费用编号', type: 'slot', slotName: 'expenseSubjectCell', width: 100 },
  { key: 'expenseName', title: '费用名称', type: 'input', width: 160, readonly: true },
  { key: 'amount', title: '金额', type: 'number', width: 100, precision: 2 },
  { key: 'remark', title: '备注', type: 'input', width: 200 },
])

const tableSummaryColumns = computed(() => [
  { key: 'amount', value: Number(billTotal.value.toFixed(2)), highlight: true },
] as { key: string; value: number; highlight?: boolean }[])

// ═══ 更多账户 ═══
const showMoreAccount = ref(false)
const moreAccounts = reactive<any[]>([{ rowKey: '2', accountId: undefined, accountName: '', amount: 0 }])
const moreAccountColumns = [
  { title: '付款账户', key: 'payAccount', width: 340 },
  { title: '付款金额', key: 'payAmount', width: 180 },
  { title: '操作', key: 'action', width: 80 },
]

function syncMoreAccountsFromFormData() {
  const rows: any[] = []
  if (formData.payAccount2Name || (formData.payAmount2 ?? 0) > 0) {
    rows.push({ rowKey: '2', accountId: formData.payAccount2Id, accountName: formData.payAccount2Name, subjectCode: formData.paySubjectCode2 || '', amount: Number(formData.payAmount2) || 0 })
  }
  if (formData.payAccount3Name || (formData.payAmount3 ?? 0) > 0) {
    rows.push({ rowKey: '3', accountId: formData.payAccount3Id, accountName: formData.payAccount3Name, subjectCode: formData.paySubjectCode3 || '', amount: Number(formData.payAmount3) || 0 })
  }
  if (formData.payAccount4Name || (formData.payAmount4 ?? 0) > 0) {
    rows.push({ rowKey: '4', accountId: formData.payAccount4Id, accountName: formData.payAccount4Name, subjectCode: formData.paySubjectCode4 || '', amount: Number(formData.payAmount4) || 0 })
  }
  if (rows.length === 0) {
    rows.push({ rowKey: '2', accountId: undefined, accountName: '', subjectCode: '', amount: 0 })
  }
  moreAccounts.splice(0, moreAccounts.length, ...rows)
}

function handleMoreAccountChange(record: any, accountId: number) {
  const acc = accountOptions.value.find((x: any) => x.value === accountId)
  record.accountName = acc?.name || acc?.label || ''
  record.subjectCode = acc?.code || ''
}

function removeMoreAccount(record: any) {
  const idx = moreAccounts.findIndex((r: any) => r.rowKey === record.rowKey)
  if (idx >= 0) moreAccounts.splice(idx, 1)
}

function handleMoreAccountOk() {
  const raw = moreAccounts.filter((r: any) => r.accountId && Number(r.amount) > 0)
  formData.payAccount2Id = raw[0]?.accountId; formData.payAccount2Name = raw[0]?.accountName || ''; formData.payAmount2 = Number(raw[0]?.amount) || 0
  formData.payAccount3Id = raw[1]?.accountId; formData.payAccount3Name = raw[1]?.accountName || ''; formData.payAmount3 = Number(raw[1]?.amount) || 0
  formData.payAccount4Id = raw[2]?.accountId; formData.payAccount4Name = raw[2]?.accountName || ''; formData.payAmount4 = Number(raw[2]?.amount) || 0
  // 科目编码一并带回（pay_subject_code2/3/4，ql361 的付款账户就是科目）
  formData.paySubjectCode2 = raw[0]?.subjectCode || ''
  formData.paySubjectCode3 = raw[1]?.subjectCode || ''
  formData.paySubjectCode4 = raw[2]?.subjectCode || ''
  showMoreAccount.value = false
}

// 编辑模式加载详情后，付款账户2-4 回显到更多账户弹窗（moreAccounts 已定义，无 TDZ）
watch(() => formData.payAccount2Name, () => {
  syncMoreAccountsFromFormData()
}, { immediate: true })

// ═══ 事件处理 ═══
function handleAddRow() {
  handleAddProduct()
}
function handleRemoveRow(index: number) {
  handleRemoveProduct(index)
}
function handleInsertRow(index: number) {
  handleAddProduct()
  const item = formData.products.pop()
  if (item) formData.products.splice(index + 1, 0, item)
}

function handleCellChange(_record: any, _fieldKey: string, _value: any) {
  // 占位行(__ghost)提升已由 BillDetailTable 组件内部处理。
  // 说明：「费用编号」列是 slot（点击弹「会计科目选择」），值由 onSubjectPicked 直接写入，
  // 不走这里；金额/备注仍是原生单元格编辑，也无需额外处理。
}

function handleFieldChange(fieldKey: string, val: any) {
  baseFieldChange(fieldKey, val)
}

function handleSearchBtn(fieldKey: string, _btnText: string) {
  if (fieldKey === 'moreAccount') {
    if (isLocked.value) return   // 已过账：付款账户2-4 同样不能再改
    syncMoreAccountsFromFormData()
    showMoreAccount.value = true
  }
  if (fieldKey === 'orderNo' && !formData.orderNo) {
    message.warning('请先保存生成单据编号')
  }
}

async function handlePrimarySubmit() {
  if (isLocked.value) return
  const payTotal = (Number(formData.payAmount) || 0)
    + (Number(formData.payAmount2) || 0) + (Number(formData.payAmount3) || 0) + (Number(formData.payAmount4) || 0)

  // 记账前的校验，逐条对标 ql361（FeeBill.js 的 canContinue）：
  //   往来单位费用(0)：**必须填往来单位**；金额不强制配平（往来单位费用可以挂账）；
  //   内部费用(1)    ：账户与金额必须同时录入，且**费用合计必须等于付款合计**。
  //（ql361 里 `primaryValidator` 对 saveDraft 直接放行，草稿不走这两条 —— 我们这里同理，
  //  校验只挂在「记账」入口上。）
  if (!isInternalExpense.value) {
    if (!formData.partnerId) {
      message.warning('往来单位费用单，需要填写往来单位')
      return
    }
  } else {
    if (billTotal.value !== payTotal) {
      message.warning(`内部费用单：费用项合计(${billTotal.value.toFixed(2)})必须等于付款合计(${payTotal.toFixed(2)})`)
      return
    }
  }
  handleSubmit()
}

async function handleAction(actionKey: string) {
  switch (actionKey) {
    case 'history':
      router.push('/finance/expense-doc/index')
      break
    case 'config':
      showFormConfig.value = true
      break
    case 'submitApproval':
      if (!formData.id) {
        message.warning('请先保存草稿再提交审批')
        break
      }
      showSubmitApproval.value = true
      break
    case 'print':
      handlePrint()
      break
    default:
      message.info(`${actionKey} 功能暂不可用`)
  }
}

// ═══ 打印（按单据打印） ═══
// 费用单：后端已为 pageCode='finance-expense-doc' 登记装配器并有已发布模板，
// 页面只给单据主键 —— 取数 / 挑模板 / 渲染都在服务端。
// 原先是 window.print() —— 打出来是整个后台界面（菜单、工具栏、翻页都跟着上纸）。
const printDialogRef = ref<InstanceType<typeof PrintDialog> | null>(null)
const printData = ref<Record<string, any>>({})

function handlePrint() {
  if (!formData.id) {
    message.warning('请先保存单据后再打印')
    return
  }
  printData.value = { id: formData.id }
  printDialogRef.value?.open?.()
}

function formatNow() {
  const d = new Date()
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')} ${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
}

function handleError(err: any) {
  console.warn('[费用单] ErrorBoundary:', err)
}

// ═══ 生命周期 ═══
onMounted(async () => {
  if (effectiveMode.value !== 'edit' && formData.products.length === 0) {
    for (let i = 0; i < 2; i++) handleAddRow()
    // 经手人默认当前登录人
    if (!formData.handlerId && currentUserId.value) {
      formData.handlerId = currentUserId.value
      const u = optionRefs.users.find((x: any) => x.id === currentUserId.value)
      formData.handlerName = u?.name || currentUserName.value || ''
    }
  }
  loadFormConfig()
  loadExtraOptions()
})
</script>

<style scoped>
/* 明细「费用编号」= 费用科目：整格可点，点击弹「会计科目选择」 */
.subject-cell {
  display: block;
  width: 100%;
  min-height: 22px;
  line-height: 22px;
  cursor: pointer;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.subject-cell .subject-cell-code {
  color: var(--text-3);
  margin-right: 6px;
  font-family: monospace;
}
.subject-cell.is-empty {
  color: var(--text-4);
}
/* 已记账/审批中：科目单元格不可点，去掉可点击的手型光标 */
.subject-cell.is-locked { cursor: default; }
.action-add-btn { color: var(--brand-500); padding: 0; font-size: 14px; }
.action-del-btn { color: var(--danger-500); padding: 0; font-size: 14px; }
.remark-section { padding: 4px 0; }
.remark-row { display: flex; align-items: center; gap: 8px; margin-bottom: 4px; }
.remark-label { font-size: 12px; color: var(--text-2); white-space: nowrap; min-width: 60px; }
.remark-input { flex: 1; }
.doc-info-row { display: flex; align-items: center; gap: 16px; padding: 6px 0; font-size: 12px; color: var(--text-3); border-top: 1px solid var(--border-subtle); flex-wrap: wrap; }
.config-hint { font-size: 12px; color: var(--text-3); margin-bottom: 8px; }
.more-account-hint { font-size: 12px; color: var(--text-3); margin-bottom: 8px; }
</style>
