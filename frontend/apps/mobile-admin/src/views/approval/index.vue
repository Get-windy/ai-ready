<template>
  <div class="approval-page">
    <van-search
      v-model="searchText"
      placeholder="搜索审批"
      show-action
      @search="onSearch"
      @cancel="onCancel"
    />

    <van-tabs v-model:active="activeTab" sticky @change="onTabChange">
      <van-tab title="待审批" :badge="pendingCount || ''">
        <van-pull-refresh v-model="refreshing" @refresh="onRefresh">
          <van-list
            v-model:loading="loading"
            :finished="finished"
            :finished-text="approvalList.length ? '没有更多了' : ''"
            @load="onLoad"
          >
            <van-cell-group inset>
              <van-swipe-cell v-for="item in approvalList" :key="item.id">
                <van-cell
                  :title="item.title"
                  :label="item.createTime"
                  is-link
                  @click="goDetail(item)"
                >
                  <template #icon>
                    <div class="approval-icon" :class="getTypeClass(item.type)">
                      <van-icon :name="getTypeIcon(item.type)" />
                    </div>
                  </template>
                  <template #value>
                    <div class="approval-info">
                      <div v-if="item.amount" class="approval-amount">{{ item.amount }}</div>
                      <van-tag :type="getStatusType(item.status)">
                        {{ item.statusLabel }}
                      </van-tag>
                    </div>
                  </template>
                  <template #title>
                    <div class="approval-title">
                      <span>{{ item.title }}</span>
                      <van-tag plain>{{ item.typeLabel }}</van-tag>
                    </div>
                  </template>
                </van-cell>
                <template #right>
                  <van-button square type="primary" text="通过" class="swipe-btn" :loading="actingId === item.id" @click="handleApprove(item)" />
                  <van-button square type="danger" text="拒绝" class="swipe-btn" :loading="actingId === item.id" @click="handleReject(item)" />
                </template>
              </van-swipe-cell>
            </van-cell-group>
            <van-empty v-if="!loading && !approvalList.length" description="暂无待审批数据" />
          </van-list>
        </van-pull-refresh>
      </van-tab>

      <van-tab title="已审批">
        <van-pull-refresh v-model="refreshing" @refresh="onRefresh">
          <van-list
            v-model:loading="loading"
            :finished="finished"
            :finished-text="approvedList.length ? '没有更多了' : ''"
            @load="onLoad"
          >
            <van-cell-group inset>
              <van-cell
                v-for="item in approvedList"
                :key="item.id"
                :title="item.title"
                :label="item.approveTime"
                is-link
                @click="goDetail(item)"
              >
                <template #icon>
                  <div class="approval-icon" :class="getTypeClass(item.type)">
                    <van-icon :name="getTypeIcon(item.type)" />
                  </div>
                </template>
                <template #value>
                  <div class="approval-result" :class="item.approveResult">
                    {{ item.approveResultLabel }}
                  </div>
                </template>
              </van-cell>
            </van-cell-group>
            <van-empty v-if="!loading && !approvedList.length" description="暂无已审批数据" />
          </van-list>
        </van-pull-refresh>
      </van-tab>

      <van-tab title="我发起的">
        <van-pull-refresh v-model="refreshing" @refresh="onRefresh">
          <van-list
            v-model:loading="loading"
            :finished="finished"
            :finished-text="myApprovalList.length ? '没有更多了' : ''"
            @load="onLoad"
          >
            <van-cell-group inset>
              <van-cell
                v-for="item in myApprovalList"
                :key="item.id"
                :title="item.title"
                :label="item.createTime"
                is-link
                @click="goDetail(item)"
              >
                <template #icon>
                  <div class="approval-icon" :class="getTypeClass(item.type)">
                    <van-icon :name="getTypeIcon(item.type)" />
                  </div>
                </template>
                <template #value>
                  <van-tag :type="getStatusType(item.status)">
                    {{ item.statusLabel }}
                  </van-tag>
                </template>
              </van-cell>
            </van-cell-group>
            <van-empty v-if="!loading && !myApprovalList.length" description="暂无我发起的审批" />
          </van-list>
        </van-pull-refresh>
      </van-tab>
    </van-tabs>

    <van-action-bar>
      <van-action-bar-button type="default" text="筛选" icon="filter-o" @click="showFilter = true" />
    </van-action-bar>

    <van-popup v-model:show="showFilter" position="bottom" round>
      <div class="filter-popup">
        <div class="filter-header">
          <span>筛选条件</span>
          <van-icon name="cross" @click="showFilter = false" />
        </div>
        <van-cell-group>
          <van-field label="审批类型">
            <template #input>
              <van-dropdown-menu>
                <van-dropdown-item v-model="filter.type" :options="typeOptions" />
              </van-dropdown-menu>
            </template>
          </van-field>
          <van-field label="时间范围">
            <template #input>
              <van-dropdown-menu>
                <van-dropdown-item v-model="filter.timeRange" :options="timeRangeOptions" />
              </van-dropdown-menu>
            </template>
          </van-field>
        </van-cell-group>
        <div class="filter-tip">
          当前审批端点仅支持分页参数，类型/时间筛选暂未开放
        </div>
        <div class="filter-actions">
          <van-button block type="default" @click="resetFilter">重置</van-button>
          <van-button block type="primary" @click="applyFilter">确定</van-button>
        </div>
      </div>
    </van-popup>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onActivated } from 'vue'
import { useRouter } from 'vue-router'
import { showConfirmDialog, showSuccessToast, showToast } from 'vant'
import dayjs from 'dayjs'
import {
  workflowApi,
  resolveBizType,
  resolveStatusKey,
  resolveStatusLabel
} from '@/api/workflow'
import type { WorkflowInstance } from '@/api/workflow'

const router = useRouter()

const searchText = ref('')
const activeTab = ref(0)
const refreshing = ref(false)
const loading = ref(true)
const finished = ref(false)
const showFilter = ref(false)
const pendingCount = ref(0)
/** 正在提交审批的行 ID（用于行内按钮 loading） */
const actingId = ref<string | null>(null)

const filter = reactive({
  type: 0,
  timeRange: 0
})

const typeOptions = [
  { text: '全部类型', value: 0 },
  { text: '采购审批', value: 1 },
  { text: '销售审批', value: 2 },
  { text: '费用报销', value: 3 },
  { text: '请假申请', value: 4 },
  { text: '合同审批', value: 5 }
]

const timeRangeOptions = [
  { text: '全部时间', value: 0 },
  { text: '今天', value: 1 },
  { text: '本周', value: 2 },
  { text: '本月', value: 3 }
]

/** 原始行（三个 Tab 各一份，来自真实接口） */
const pendingRaw = ref<any[]>([])
const approvedRaw = ref<any[]>([])
const mineRaw = ref<any[]>([])

/** 关键词过滤（端点上没有搜索入参，这里只对已加载的数据做本地筛选，不假装服务端搜索） */
function filterRows(rows: any[]) {
  const kw = searchText.value.trim().toLowerCase()
  if (!kw) return rows
  return rows.filter((r) =>
    `${r.title || ''}${r.typeLabel || ''}${r.statusLabel || ''}${r.applicant || ''}`
      .toLowerCase()
      .includes(kw)
  )
}

const approvalList = computed(() => filterRows(pendingRaw.value))
const approvedList = computed(() => filterRows(approvedRaw.value))
const myApprovalList = computed(() => filterRows(mineRaw.value))

// ── 字段映射：后端 WorkflowInstance → 页面展示字段 ────────────

const formatTime = (value?: string) => {
  if (!value) return '-'
  const d = dayjs(value)
  return d.isValid() ? d.format('YYYY-MM-DD HH:mm') : String(value)
}

/** businessData.amount 为发起时透传的业务金额；没有就留空，不编造 */
const formatAmount = (value: any) => {
  const n = Number(value)
  return Number.isFinite(n) ? `¥${n.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}` : ''
}

const toBaseRow = (inst: WorkflowInstance) => {
  const biz = resolveBizType(inst.businessType)
  return {
    id: inst.instanceId,
    title: inst.workflowName || inst.currentNodeName || '审批流程',
    type: biz.type,
    typeLabel: biz.label,
    status: resolveStatusKey(inst.status),
    statusLabel: resolveStatusLabel(inst.status),
    createTime: formatTime(inst.applyTime),
    applicant: inst.applicantName || '',
    amount: formatAmount(inst.businessData?.amount)
  }
}

/** 已办：状态串 → 结果标签（含撤回/取消等非通过/驳回终态，不硬编码成只有两种） */
const DONE_RESULT_MAP: Record<string, { result: string; label: string }> = {
  approved: { result: 'approved', label: '已通过' },
  rejected: { result: 'rejected', label: '已驳回' },
  terminated: { result: 'rejected', label: '已终止' },
  withdrawn: { result: 'withdrawn', label: '已撤回' },
  cancelled: { result: 'withdrawn', label: '已取消' },
  suspended: { result: 'withdrawn', label: '已挂起' }
}

const toDoneRow = (inst: WorkflowInstance) => {
  const base = toBaseRow(inst)
  const mapped = (inst.status && DONE_RESULT_MAP[inst.status]) || {
    result: 'withdrawn',
    label: resolveStatusLabel(inst.status)
  }
  return {
    ...base,
    approveResult: mapped.result,
    approveResultLabel: mapped.label,
    approveTime: formatTime(inst.completeTime || inst.applyTime)
  }
}

/**
 * 用 onActivated 而不是 onMounted：App.vue 对 router-view 启用了 keep-alive，
 * 从详情页 router.back() 回来时组件不会重新挂载，只有 onActivated 会触发
 * → 转交/退回/通过/拒绝后列表能立即反映最新状态。
 * （首次挂载时 onActivated 同样会执行，不会漏掉首屏加载。）
 */
onActivated(() => {
  loadData()
})

/** 只加载当前 Tab（后端这三个端点都不支持 类型/时间/关键词 过滤） */
const loadData = async () => {
  loading.value = true
  try {
    if (activeTab.value === 0) {
      const [list, count] = await Promise.all([
        workflowApi.getPending({ pageSize: 50 }),
        workflowApi.getPendingCount()
      ])
      pendingRaw.value = list.map(toBaseRow)
      pendingCount.value = count
    } else if (activeTab.value === 1) {
      approvedRaw.value = (await workflowApi.getApproved({ pageSize: 50 })).map(toDoneRow)
    } else {
      mineRaw.value = (await workflowApi.getMyApplications({ pageSize: 50 })).map(toBaseRow)
    }
  } catch {
    // 失败即置空，绝不回落到假数据
    if (activeTab.value === 0) {
      pendingRaw.value = []
      pendingCount.value = 0
    } else if (activeTab.value === 1) {
      approvedRaw.value = []
    } else {
      mineRaw.value = []
    }
    showToast('审批数据加载失败')
  } finally {
    loading.value = false
    finished.value = true
  }
}

const onRefresh = async () => {
  await loadData()
  refreshing.value = false
}

const onLoad = () => {
  loading.value = false
  finished.value = true
}

const onSearch = () => {
  // 本地筛选（见 filterRows），无需重新请求
}

const onCancel = () => {
  searchText.value = ''
}

const onTabChange = () => {
  loadData()
}

const getTypeClass = (type: string) => {
  const classes: Record<string, string> = {
    purchase: 'type-purchase',
    sale: 'type-sale',
    expense: 'type-expense',
    contract: 'type-contract',
    leave: 'type-leave',
    payment: 'type-payment',
    quotation: 'type-quotation'
  }
  return classes[type] || 'type-default'
}

const getTypeIcon = (type: string) => {
  const icons: Record<string, string> = {
    purchase: 'shopping-cart-o',
    sale: 'notes-o',
    expense: 'balance-list-o',
    contract: 'description',
    leave: 'clock-o',
    payment: 'paid',
    quotation: 'notes-o'
  }
  return icons[type] || 'todo-list-o'
}

type TagType = 'primary' | 'success' | 'danger' | 'warning' | 'default'

const getStatusType = (status: string): TagType => {
  const types: Record<string, TagType> = {
    pending: 'warning',
    approved: 'success',
    rejected: 'danger'
  }
  return types[status] || 'default'
}

const goDetail = (item: any) => {
  router.push(`/approval/${item.id}`)
}

const handleApprove = async (item: any) => {
  try {
    await showConfirmDialog({
      title: '确认通过',
      message: `确定要通过"${item.title}"吗？`
    })
  } catch {
    return // 用户取消
  }
  actingId.value = item.id
  try {
    const res = await workflowApi.approve(item.id)
    if (res.success) {
      showSuccessToast('审批通过')
      await loadData()
    } else {
      showToast(res.message || '审批失败')
    }
  } catch {
    showToast('审批失败，请稍后重试')
  } finally {
    actingId.value = null
  }
}

const handleReject = async (item: any) => {
  try {
    await showConfirmDialog({
      title: '确认拒绝',
      message: `确定要拒绝"${item.title}"吗？`
    })
  } catch {
    return // 用户取消
  }
  actingId.value = item.id
  try {
    const res = await workflowApi.reject(item.id)
    if (res.success) {
      showSuccessToast('已拒绝')
      await loadData()
    } else {
      showToast(res.message || '操作失败')
    }
  } catch {
    showToast('操作失败，请稍后重试')
  } finally {
    actingId.value = null
  }
}

const resetFilter = () => {
  filter.type = 0
  filter.timeRange = 0
}

const applyFilter = () => {
  showFilter.value = false
  // 端点不支持这些筛选入参，这里只收起弹窗（见弹窗内提示文案）
}
</script>

<style scoped lang="scss">
.approval-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
  padding-bottom: 60px;
}

.approval-icon {
  width: 40px;
  height: 40px;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  margin-right: 12px;
  font-size: 18px;

  &.type-purchase {
    background: #e8f4ff;
    color: var(--brand-500, #2f6bff);
  }

  &.type-sale {
    background: #f0e8ff;
    color: #7232dd;
  }

  &.type-expense {
    background: #fff7e8;
    color: var(--warning-500, #f59e0b);
  }

  &.type-contract {
    background: #e8ffea;
    color: var(--success-500, #16a34a);
  }

  &.type-leave {
    background: var(--surface-sunken, #f5f7fb);
    color: var(--text-3, #64748b);
  }

  &.type-payment {
    background: #ffe8e8;
    color: #ee0a24;
  }

  &.type-quotation {
    background: #f0e8ff;
    color: #7232dd;
  }
}

.approval-title {
  display: flex;
  align-items: center;
  gap: 8px;
}

.approval-info {
  text-align: right;

  .approval-amount {
    font-size: 14px;
    font-weight: 500;
    color: var(--text-1, #0f172a);
    margin-bottom: 4px;
  }
}

.approval-result {
  font-size: 14px;
  font-weight: 500;

  &.approved {
    color: var(--success-500, #16a34a);
  }

  &.rejected {
    color: #ee0a24;
  }

  &.withdrawn {
    color: var(--text-3, #64748b);
  }
}

.swipe-btn {
  height: 100%;
}

.filter-popup {
  padding: 16px;

  .filter-tip {
    margin-top: 8px;
    font-size: 12px;
    color: var(--text-3, #64748b);
    line-height: 1.5;
  }

  .filter-header {
    display: flex;
    justify-content: space-between;
    align-items: center;
    font-size: 16px;
    font-weight: 500;
    margin-bottom: 16px;
  }

  .filter-actions {
    display: flex;
    gap: 12px;
    margin-top: 16px;
  }
}
</style>