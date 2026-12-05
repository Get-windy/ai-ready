<template>
  <PageContainer title="伙伴管理" full-height>
    <template #headerExtra>
      <a-space>
        <a-button size="small" :loading="loading" @click="loadPartners">刷新</a-button>
        <a-button type="primary" size="small" @click="openCreate">新建伙伴</a-button>
      </a-space>
    </template>

    <a-card size="small">
      <a-space wrap class="toolbar">
        <a-input
          v-model:value="query.keyword"
          placeholder="伙伴名称 / 编码"
          allow-clear
          style="width: 220px"
          @press-enter="reload"
        />
        <a-select
          v-model:value="query.status"
          placeholder="合作状态"
          allow-clear
          style="width: 140px"
          :options="statusOptions"
        />
        <a-button type="primary" @click="reload">查询</a-button>
        <a-button @click="resetQuery">重置</a-button>
      </a-space>
    </a-card>

    <a-table
      class="mt"
      size="small"
      row-key="id"
      :loading="loading"
      :data-source="records"
      :pagination="pagination"
      :scroll="{ x: 1280 }"
      @change="onTableChange"
    >
      <a-table-column title="伙伴编码" data-index="partnerCode" width="140" fixed="left" />
      <a-table-column title="伙伴名称" data-index="partnerName" width="200" fixed="left" />
      <a-table-column title="等级" data-index="partnerLevel" width="70" align="center" />
      <a-table-column title="合作状态" width="100" align="center">
        <template #default="{ record }">
          <a-tag :color="statusMeta(record.cooperationStatus).color">
            {{ statusMeta(record.cooperationStatus).text }}
          </a-tag>
        </template>
      </a-table-column>
      <a-table-column title="联系人" data-index="contactPerson" width="100" />
      <a-table-column title="联系电话" data-index="contactPhone" width="130" />
      <a-table-column title="合同期" width="210">
        <template #default="{ record }">
          {{ record.contractStart || '-' }} ~ {{ record.contractEnd || '-' }}
        </template>
      </a-table-column>
      <a-table-column title="结算周期" width="110" align="center">
        <template #default="{ record }">
          {{ record.settlementCycle === 'QUARTERLY' ? '季结' : '月结' }}
        </template>
      </a-table-column>
      <a-table-column title="最低结算额(元)" width="130" align="right">
        <template #default="{ record }">{{ formatMoney(record.minSettlementAmount) }}</template>
      </a-table-column>
      <a-table-column title="佣金基数" width="110" align="center">
        <template #default="{ record }">
          <a-tag :color="record.commissionBaseMode === 'EXCLUSIVE' ? 'cyan' : 'blue'">
            {{ baseModeText(record.commissionBaseMode) }}
          </a-tag>
        </template>
      </a-table-column>
      <a-table-column title="操作" width="330" fixed="right">
        <template #default="{ record }">
          <a-space size="small" wrap>
            <a @click="openEdit(record)">编辑</a>
            <a @click="openAccounts(record)">账号</a>
            <a @click="openRules(record)">规则</a>
            <a @click="openBindings(record)">归属客户</a>
            <a-popconfirm
              v-if="record.cooperationStatus !== 0"
              title="终止后账号停用、推广码失效、不再产生新佣金，确认？"
              ok-text="终止"
              ok-type="danger"
              @confirm="terminate(record)"
            >
              <a class="danger">终止合作</a>
            </a-popconfirm>
          </a-space>
        </template>
      </a-table-column>
    </a-table>

    <!-- 新建 / 编辑 -->
    <a-modal
      v-model:open="editOpen"
      :title="editing ? '编辑伙伴' : '新建伙伴'"
      width="820px"
      :confirm-loading="saving"
      destroy-on-close
      @ok="savePartner"
    >
      <a-form ref="formRef" :model="form" :rules="formRules" layout="vertical">
        <a-row :gutter="16">
          <a-col :span="8">
            <a-form-item label="伙伴编码" name="partnerCode">
              <a-input v-model:value="form.partnerCode" :disabled="!!editing" placeholder="留空自动生成" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="伙伴名称" name="partnerName">
              <a-input v-model:value="form.partnerName" placeholder="推广公司名称" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="等级" name="partnerLevel">
              <a-select v-model:value="form.partnerLevel" :options="levelOptions" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="联系人">
              <a-input v-model:value="form.contactPerson" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="联系电话">
              <a-input v-model:value="form.contactPhone" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="联系邮箱">
              <a-input v-model:value="form.contactEmail" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="合同开始">
              <a-date-picker v-model:value="form.contractStart" value-format="YYYY-MM-DD" style="width: 100%" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="合同结束">
              <a-date-picker v-model:value="form.contractEnd" value-format="YYYY-MM-DD" style="width: 100%" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="结算周期">
              <a-select
                v-model:value="form.settlementCycle"
                :options="[{ value: 'MONTHLY', label: '月结' }, { value: 'QUARTERLY', label: '季结' }]"
              />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="税率（不含税换算用）">
              <a-input-number v-model:value="form.taxRate" :min="0" :max="1" :step="0.01" style="width: 100%" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="最低结算额（分）">
              <a-input-number v-model:value="form.minSettlementAmount" :min="0" style="width: 100%" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="佣金基数">
              <a-select v-model:value="form.commissionBaseMode" :options="baseModeOptions" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="开户行">
              <a-input v-model:value="form.bankName" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="银行账号">
              <a-input v-model:value="form.bankAccount" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="户名">
              <a-input v-model:value="form.bankHolder" />
            </a-form-item>
          </a-col>
          <a-col :span="24">
            <a-form-item label="备注">
              <a-textarea v-model:value="form.remark" :rows="2" />
            </a-form-item>
          </a-col>
        </a-row>

        <template v-if="!editing">
          <a-divider orientation="left">负责人账号（伙伴门户登录）</a-divider>
          <a-row :gutter="16">
            <a-col :span="8">
              <a-form-item label="登录用户名" name="ownerUsername">
                <a-input v-model:value="form.ownerUsername" placeholder="至少 3 位" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="初始密码" name="ownerPassword">
                <a-input-password v-model:value="form.ownerPassword" placeholder="至少 8 位" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="显示名称">
                <a-input v-model:value="form.ownerDisplayName" />
              </a-form-item>
            </a-col>
          </a-row>
        </template>
      </a-form>
    </a-modal>

    <!-- 账号抽屉 -->
    <a-drawer v-model:open="accountsOpen" title="伙伴账号" width="620" destroy-on-close>
      <a-table size="small" row-key="id" :data-source="accounts" :pagination="false">
        <a-table-column title="用户名" data-index="username" />
        <a-table-column title="显示名称" data-index="displayName" />
        <a-table-column title="角色" data-index="roleCode" width="100" />
        <a-table-column title="状态" width="80">
          <template #default="{ record }">
            <a-tag :color="record.status === 1 ? 'green' : 'default'">
              {{ record.status === 1 ? '启用' : '停用' }}
            </a-tag>
          </template>
        </a-table-column>
        <a-table-column title="最近登录" data-index="lastLoginTime" width="170" />
      </a-table>
      <a-divider orientation="left">新增账号</a-divider>
      <a-form :model="accountForm" layout="vertical">
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="用户名">
              <a-input v-model:value="accountForm.username" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="初始密码">
              <a-input-password v-model:value="accountForm.password" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="显示名称">
              <a-input v-model:value="accountForm.displayName" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="角色">
              <a-select v-model:value="accountForm.roleCode" :options="roleOptions" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-button type="primary" :loading="accountSaving" @click="createAccount">创建账号</a-button>
      </a-form>
    </a-drawer>

    <!-- 规则抽屉 -->
    <a-drawer v-model:open="rulesOpen" title="佣金规则" width="720" destroy-on-close>
      <a-alert
        type="info"
        show-icon
        message="佣金按订单确认收款时点的生效规则计算，历史佣金保留快照，不受后续改规则影响。"
        class="mb"
      />
      <a-table size="small" row-key="id" :data-source="rules" :pagination="false">
        <a-table-column title="首年比例" width="100">
          <template #default="{ record }">{{ (Number(record.firstYearRate) * 100).toFixed(1) }}%</template>
        </a-table-column>
        <a-table-column title="续费比例" width="100">
          <template #default="{ record }">{{ (Number(record.renewalRate) * 100).toFixed(1) }}%</template>
        </a-table-column>
        <a-table-column title="生效日" data-index="effectiveFrom" width="120" />
        <a-table-column title="失效日" data-index="effectiveTo" width="120" />
        <a-table-column title="备注" data-index="remark" />
      </a-table>
      <a-divider orientation="left">新增规则</a-divider>
      <a-form :model="ruleForm" layout="vertical">
        <a-row :gutter="12">
          <a-col :span="6">
            <a-form-item label="首年比例">
              <a-input-number v-model:value="ruleForm.firstYearRate" :min="0" :max="1" :step="0.01" style="width: 100%" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="续费比例">
              <a-input-number v-model:value="ruleForm.renewalRate" :min="0" :max="1" :step="0.01" style="width: 100%" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="生效日">
              <a-date-picker v-model:value="ruleForm.effectiveFrom" value-format="YYYY-MM-DD" style="width: 100%" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="失效日">
              <a-date-picker v-model:value="ruleForm.effectiveTo" value-format="YYYY-MM-DD" style="width: 100%" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-button type="primary" :loading="ruleSaving" @click="addRule">保存规则</a-button>
      </a-form>
      <a-divider orientation="left">推广码</a-divider>
      <a-space class="mb">
        <a-input v-model:value="codeForm.code" placeholder="留空自动生成" style="width: 220px" />
        <a-input v-model:value="codeForm.name" placeholder="名称（选填）" style="width: 180px" />
        <a-button @click="createCode">生成推广码</a-button>
      </a-space>
      <a-table size="small" row-key="id" :data-source="codes" :pagination="false">
        <a-table-column title="推广码" data-index="code" />
        <a-table-column title="名称" data-index="name" />
        <a-table-column title="状态" width="90">
          <template #default="{ record }">
            <a-tag :color="record.status === 1 ? 'green' : 'default'">
              {{ record.status === 1 ? '有效' : '停用' }}
            </a-tag>
          </template>
        </a-table-column>
        <a-table-column title="操作" width="100">
          <template #default="{ record }">
            <a @click="toggleCode(record)">{{ record.status === 1 ? '停用' : '启用' }}</a>
          </template>
        </a-table-column>
      </a-table>
    </a-drawer>

    <!-- 归属客户抽屉 -->
    <a-drawer v-model:open="bindingsOpen" title="归属客户" width="860" destroy-on-close>
      <a-space class="mb" wrap>
        <a-input
          v-model:value="bindingQuery.tenantKeyword"
          placeholder="租户名称 / 编码"
          allow-clear
          style="width: 220px"
          @press-enter="loadBindings"
        />
        <a-button @click="loadBindings">查询</a-button>
      </a-space>
      <a-table
        size="small"
        row-key="id"
        :data-source="bindings"
        :pagination="bindingPagination"
        :scroll="{ x: 760 }"
        @change="onBindingTableChange"
      >
        <a-table-column title="租户" data-index="tenantName" width="180" />
        <a-table-column title="租户编码" data-index="tenantCode" width="140" />
        <a-table-column title="档位" data-index="tenantLevel" width="90" />
        <a-table-column title="来源" data-index="source" width="80" />
        <a-table-column title="归属时间" data-index="boundTime" width="170" />
      </a-table>
      <a-divider orientation="left">手工绑定 / 改绑</a-divider>
      <a-form :model="bindingForm" layout="vertical">
        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="租户 ID">
              <a-input-number v-model:value="bindingForm.tenantId" :min="1" style="width: 100%" />
            </a-form-item>
          </a-col>
          <a-col :span="10">
            <a-form-item label="备注">
              <a-input v-model:value="bindingForm.remark" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="强制改绑">
              <a-switch v-model:checked="bindingForm.force" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-button type="primary" :loading="bindingSaving" @click="bindTenant">绑定</a-button>
      </a-form>
    </a-drawer>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { message } from 'ant-design-vue'
import dayjs from 'dayjs'
import {
  partnerAdminApi,
  PARTNER_STATUS,
  formatMoney,
  type PartnerInfo,
  type PartnerAccount,
  type PartnerRule,
  type ReferralCode
} from '@/api/partnerAdmin'

defineOptions({ name: 'PartnerCenterPartners' })

const loading = ref(false)
const saving = ref(false)
const records = ref<PartnerInfo[]>([])
const total = ref(0)
const query = reactive<{ keyword?: string; status?: number; page: number; size: number }>({
  keyword: '',
  status: undefined,
  page: 1,
  size: 10
})

const pagination = computed(() => ({
  current: query.page,
  pageSize: query.size,
  total: total.value,
  showSizeChanger: true,
  showTotal: (t: number) => `共 ${t} 个伙伴`
}))

const statusOptions = [
  { value: 1, label: '合作中' },
  { value: 2, label: '观察期' },
  { value: 0, label: '已终止' }
]
const levelOptions = ['A', 'B', 'C'].map(v => ({ value: v, label: v }))
const baseModeOptions = [
  { value: 'INCLUSIVE', label: '含税实收（平台支出更高）' },
  { value: 'EXCLUSIVE', label: '不含税实收（按税率换算）' }
]
const roleOptions = [
  { value: 'OWNER', label: '负责人' },
  { value: 'FINANCE', label: '财务' },
  { value: 'SALES', label: '业务员' }
]

function statusMeta(status: number) {
  return PARTNER_STATUS[status] || { text: '-', color: 'default' }
}

function baseModeText(mode?: string) {
  return mode === 'EXCLUSIVE' ? '不含税' : '含税'
}

async function loadPartners() {
  loading.value = true
  try {
    const res: any = await partnerAdminApi.partners({
      keyword: query.keyword || undefined,
      status: query.status,
      page: query.page,
      size: query.size
    })
    records.value = res?.records || []
    total.value = Number(res?.total || 0)
  } finally {
    loading.value = false
  }
}

function reload() {
  query.page = 1
  loadPartners()
}

function resetQuery() {
  query.keyword = ''
  query.status = undefined
  reload()
}

function onTableChange(p: any) {
  query.page = p.current
  query.size = p.pageSize
  loadPartners()
}

// ── 新建 / 编辑 ────────────────────────────────────────
const editOpen = ref(false)
const editing = ref<PartnerInfo | null>(null)
const formRef = ref()
const form = reactive<Record<string, any>>({})
const formRules = computed(() => ({
  partnerName: [{ required: true, message: '请输入伙伴名称' }],
  partnerLevel: [{ required: true, message: '请选择等级' }],
  // 负责人账号只在新建时创建；编辑已有伙伴时表单里没有这两个字段，
  // 规则必须跟着收起，否则「保存编辑」会被空值校验拦住。
  ...(editing.value
    ? {}
    : {
        ownerUsername: [{ required: true, message: '请设置负责人登录名' }],
        ownerPassword: [{ required: true, min: 8, message: '密码至少 8 位' }]
      })
}))

function resetForm() {
  Object.keys(form).forEach(k => delete form[k])
  Object.assign(form, {
    partnerLevel: 'B',
    settlementCycle: 'MONTHLY',
    taxRate: 0.06,
    minSettlementAmount: 0,
    commissionBaseMode: 'INCLUSIVE'
  })
}

function openCreate() {
  editing.value = null
  resetForm()
  editOpen.value = true
}

function openEdit(record: PartnerInfo) {
  editing.value = record
  resetForm()
  Object.assign(form, {
    partnerCode: record.partnerCode,
    partnerName: record.partnerName,
    partnerLevel: record.partnerLevel,
    contactPerson: record.contactPerson,
    contactPhone: record.contactPhone,
    contactEmail: record.contactEmail,
    contractStart: record.contractStart,
    contractEnd: record.contractEnd,
    settlementCycle: record.settlementCycle,
    taxRate: record.taxRate,
    minSettlementAmount: record.minSettlementAmount,
    commissionBaseMode: record.commissionBaseMode || 'INCLUSIVE',
    bankName: record.bankName,
    bankAccount: record.bankAccount,
    bankHolder: record.bankHolder,
    remark: record.remark
  })
  editOpen.value = true
}

async function savePartner() {
  await formRef.value?.validate()
  saving.value = true
  try {
    if (editing.value) {
      await partnerAdminApi.updatePartner(editing.value.id, form)
      message.success('已保存')
    } else {
      await partnerAdminApi.createPartner(form)
      message.success('伙伴已创建')
    }
    editOpen.value = false
    loadPartners()
  } finally {
    saving.value = false
  }
}

async function terminate(record: PartnerInfo) {
  await partnerAdminApi.terminatePartner(record.id, `平台终止：${dayjs().format('YYYY-MM-DD HH:mm')}`)
  message.success('已终止合作')
  loadPartners()
}

// ── 账号 ──────────────────────────────────────────────
const accountsOpen = ref(false)
const accounts = ref<PartnerAccount[]>([])
const accountSaving = ref(false)
const currentPartner = ref<PartnerInfo | null>(null)
const accountForm = reactive({ username: '', password: '', displayName: '', roleCode: 'SALES' })

async function openAccounts(record: PartnerInfo) {
  currentPartner.value = record
  accountsOpen.value = true
  accounts.value = (await partnerAdminApi.accounts(record.id) as any) || []
}

async function createAccount() {
  if (!accountForm.username || !accountForm.password) {
    message.warning('用户名与密码必填')
    return
  }
  accountSaving.value = true
  try {
    await partnerAdminApi.createAccount(currentPartner.value!.id, accountForm)
    message.success('账号已创建')
    Object.assign(accountForm, { username: '', password: '', displayName: '', roleCode: 'SALES' })
    accounts.value = (await partnerAdminApi.accounts(currentPartner.value!.id) as any) || []
  } finally {
    accountSaving.value = false
  }
}

// ── 规则 / 推广码 ─────────────────────────────────────
const rulesOpen = ref(false)
const rules = ref<PartnerRule[]>([])
const codes = ref<ReferralCode[]>([])
const ruleSaving = ref(false)
const ruleForm = reactive<any>({ firstYearRate: 0.5, renewalRate: 0.1, effectiveFrom: dayjs().format('YYYY-MM-DD') })
const codeForm = reactive<any>({ code: '', name: '' })

async function openRules(record: PartnerInfo) {
  currentPartner.value = record
  rulesOpen.value = true
  await loadRulesAndCodes()
}

async function loadRulesAndCodes() {
  if (!currentPartner.value) return
  const [ruleRes, codeRes] = await Promise.all([
    partnerAdminApi.rules(currentPartner.value.id),
    partnerAdminApi.referralCodes(currentPartner.value.id)
  ])
  rules.value = (ruleRes as any) || []
  codes.value = (codeRes as any) || []
}

async function addRule() {
  ruleSaving.value = true
  try {
    await partnerAdminApi.addRule(currentPartner.value!.id, ruleForm)
    message.success('规则已保存')
    await loadRulesAndCodes()
  } finally {
    ruleSaving.value = false
  }
}

async function createCode() {
  await partnerAdminApi.createReferralCode(currentPartner.value!.id, codeForm)
  message.success('推广码已生成')
  Object.assign(codeForm, { code: '', name: '' })
  await loadRulesAndCodes()
}

async function toggleCode(record: ReferralCode) {
  await partnerAdminApi.updateReferralCodeStatus(record.id, record.status === 1 ? 0 : 1)
  await loadRulesAndCodes()
}

// ── 归属客户 ──────────────────────────────────────────
const bindingsOpen = ref(false)
const bindings = ref<any[]>([])
const bindingTotal = ref(0)
const bindingSaving = ref(false)
const bindingQuery = reactive<any>({ tenantKeyword: '', page: 1, size: 10 })
const bindingForm = reactive<any>({ tenantId: undefined, remark: '', force: false })

const bindingPagination = computed(() => ({
  current: bindingQuery.page,
  pageSize: bindingQuery.size,
  total: bindingTotal.value,
  showSizeChanger: true
}))

async function openBindings(record: PartnerInfo) {
  currentPartner.value = record
  bindingsOpen.value = true
  bindingQuery.page = 1
  await loadBindings()
}

async function loadBindings() {
  if (!currentPartner.value) return
  const res: any = await partnerAdminApi.bindings({
    partnerId: currentPartner.value.id,
    tenantKeyword: bindingQuery.tenantKeyword || undefined,
    page: bindingQuery.page,
    size: bindingQuery.size
  })
  bindings.value = res?.records || []
  bindingTotal.value = Number(res?.total || 0)
}

function onBindingTableChange(p: any) {
  bindingQuery.page = p.current
  bindingQuery.size = p.pageSize
  loadBindings()
}

async function bindTenant() {
  if (!bindingForm.tenantId) {
    message.warning('请输入租户 ID')
    return
  }
  bindingSaving.value = true
  try {
    await partnerAdminApi.bindTenant({
      tenantId: bindingForm.tenantId,
      partnerId: currentPartner.value!.id,
      force: bindingForm.force,
      remark: bindingForm.remark
    })
    message.success('绑定成功')
    bindingForm.tenantId = undefined
    bindingForm.remark = ''
    bindingForm.force = false
    await loadBindings()
  } finally {
    bindingSaving.value = false
  }
}

onMounted(loadPartners)
</script>

<style scoped>
.toolbar {
  width: 100%;
}
.mt {
  margin-top: 12px;
}
.mb {
  margin-bottom: 12px;
}
.danger {
  color: var(--error-500, #ff4d4f);
}
</style>
