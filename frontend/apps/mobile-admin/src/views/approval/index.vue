<template>
  <div class="approval-page">
    <van-search
      v-model="searchText"
      placeholder="搜索已加载的审批"
      show-action
      @search="onSearch"
      @cancel="onCancel"
    />

    <van-tabs v-model:active="activeTab" sticky @change="onTabChange">
      <van-tab title="待审批" :badge="pendingCount || ''">
        <van-pull-refresh v-model="refreshing" @refresh="onRefresh">
          <van-list
            v-model:loading="loading"
            :immediate-check="false"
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
                  <van-button square type="danger" text="拒绝" class="swipe-btn" @click="handleReject(item)" />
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
            :immediate-check="false"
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
            :immediate-check="false"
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

    <van-popup v-model:show="showRejectPopup" position="bottom" round>
      <div class="reject-popup">
        <div class="popup-header">
          <span>拒绝原因</span>
          <van-icon name="cross" role="button" tabindex="0" aria-label="关闭拒绝原因弹窗"
            @click="showRejectPopup = false" @keyup.enter="showRejectPopup = false" />
        </div>
        <van-field
          v-model="rejectReason"
          rows="4"
          autosize
          type="textarea"
          maxlength="200"
          show-word-limit
          placeholder="请输入拒绝原因（必填）"
        />
        <div class="popup-actions">
          <van-button block type="danger" :loading="rejecting" @click="confirmReject">
            确认拒绝
          </van-button>
        </div>
      </div>
    </van-popup>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onActivated } from 'vue'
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

/** 每页条数：后端 /pending /approved /my-applications 只认 page / pageSize */
const PAGE_SIZE = 10

const searchText = ref('')
const activeTab = ref(0)
const refreshing = ref(false)
const loading = ref(false)
const finished = ref(false)
/** 当前 Tab 已加载到第几页（0 = 尚未加载） */
const page = ref(0)
const pendingCount = ref(0)
/** 正在提交审批的行 ID（用于行内按钮 loading） */
const actingId = ref<string | null>(null)

/** 拒绝原因弹窗（后端 reject 支持 comment，空原因不提交） */
const showRejectPopup = ref(false)
const rejectReason = ref('')
const rejecting = ref(false)
const rejectItem = ref<any | null>(null)

/** 原始行（三个 Tab 各一份，来自真实接口；切换/刷新时重置分页） */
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

/** 后端错误优先取信封 message */
const getErrorMessage = (e: any, fallback: string) => {
  const data = e?.response?.data
  if (typeof data === 'string' && data.trim()) return data
  return data?.message || data?.msg || fallback
}

/** 三个端点签名一致：只传 page / pageSize */
const fetchPage = (tab: number, pageNo: number): Promise<WorkflowInstance[]> => {
  if (tab === 0) return workflowApi.getPending({ page: pageNo, pageSize: PAGE_SIZE })
  if (tab === 1) return workflowApi.getApproved({ page: pageNo, pageSize: PAGE_SIZE })
  return workflowApi.getMyApplications({ page: pageNo, pageSize: PAGE_SIZE })
}

const getRows = (tab: number) =>
  tab === 0 ? pendingRaw : tab === 1 ? approvedRaw : mineRaw

/** 追加/替换一页结果；同一实例可能对应多条任务，按 id 去重 */
const applyPage = (tab: number, instances: WorkflowInstance[], replace: boolean) => {
  const mapped = tab === 1 ? instances.map(toDoneRow) : instances.map(toBaseRow)
  const target = getRows(tab)
  if (replace) {
    target.value = mapped
    return
  }
  const seen = new Set(target.value.map((row) => String(row.id)))
  target.value = target.value.concat(mapped.filter((row) => !seen.has(String(row.id))))
}

/** 待办角标失败不影响列表，静默保留旧值 */
const refreshPendingCount = async () => {
  try {
    pendingCount.value = await workflowApi.getPendingCount()
  } catch {
    /* 角标不是关键路径 */
  }
}

/** 请求代号：切换 Tab / 刷新时让旧请求结果作废，避免串数据 */
let requestSeq = 0

/**
 * 用 onActivated 而不是 onMounted：App.vue 对 router-view 启用了 keep-alive，
 * 从详情页 router.back() 回来时组件不会重新挂载，只有 onActivated 会触发
 * → 转交/退回/通过/拒绝后列表能立即反映最新状态。
 */
onActivated(() => {
  resetAndLoad()
})

/** 重置分页并加载当前 Tab 的第 1 页（切换 Tab / 下拉刷新都走这里） */
const resetAndLoad = async () => {
  const tab = activeTab.value
  const seq = ++requestSeq
  loading.value = true
  finished.value = false
  page.value = 0
  getRows(tab).value = []
  void refreshPendingCount()
  try {
    const instances = await fetchPage(tab, 1)
    if (seq !== requestSeq) return
    page.value = 1
    applyPage(tab, instances, true)
    // 后端列表不回 total：不足一页即到底（刚好整页时多一次空请求，不会死循环）
    finished.value = instances.length < PAGE_SIZE
  } catch (e: any) {
    if (seq !== requestSeq) return
    getRows(tab).value = []
    if (tab === 0) pendingCount.value = 0
    finished.value = true
    showToast(getErrorMessage(e, '审批数据加载失败'))
  } finally {
    if (seq === requestSeq) loading.value = false
  }
}

const onRefresh = async () => {
  try {
    await resetAndLoad()
  } finally {
    refreshing.value = false
  }
}

/** van-list 滚动到底部：加载下一页（第 1 页由 resetAndLoad 负责） */
const onLoad = async () => {
  const tab = activeTab.value
  if (finished.value || page.value < 1) {
    loading.value = false
    return
  }
  const seq = requestSeq
  const nextPage = page.value + 1
  try {
    const instances = await fetchPage(tab, nextPage)
    if (seq !== requestSeq || tab !== activeTab.value) return
    page.value = nextPage
    applyPage(tab, instances, false)
    finished.value = instances.length < PAGE_SIZE
  } catch (e: any) {
    if (seq !== requestSeq || tab !== activeTab.value) return
    finished.value = true
    showToast(getErrorMessage(e, '加载更多失败'))
  } finally {
    if (seq === requestSeq && tab === activeTab.value) loading.value = false
  }
}

const onSearch = () => {
  // 端点没有关键词入参：只对已加载的数据做本地筛选
  if (searchText.value.trim()) {
    showToast('仅筛选已加载的数据，可继续下拉加载更多')
  }
}

const onCancel = () => {
  searchText.value = ''
}

const onTabChange = () => {
  resetAndLoad()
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
      await resetAndLoad()
    } else {
      showToast(res.message || '审批失败')
    }
  } catch (e: any) {
    showToast(getErrorMessage(e, '审批失败，请稍后重试'))
  } finally {
    actingId.value = null
  }
}

/** 拒绝必须先填原因：弹窗收集 comment，空原因不提交 */
const handleReject = (item: any) => {
  rejectItem.value = item
  rejectReason.value = ''
  showRejectPopup.value = true
}

const confirmReject = async () => {
  const item = rejectItem.value
  if (!item) return
  const reason = rejectReason.value.trim()
  if (!reason) {
    showToast('请输入拒绝原因')
    return
  }
  rejecting.value = true
  try {
    const res = await workflowApi.reject(item.id, reason)
    if (res.success) {
      showSuccessToast('已拒绝')
      showRejectPopup.value = false
      rejectItem.value = null
      rejectReason.value = ''
      await resetAndLoad()
    } else {
      showToast(res.message || '操作失败')
    }
  } catch (e: any) {
    showToast(getErrorMessage(e, '操作失败，请稍后重试'))
  } finally {
    rejecting.value = false
  }
}
</script>

<style scoped lang="scss">
.approval-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 60px;
}

.approval-icon {
  width: 40px;
  height: 40px;
  border-radius: var(--radius-control);
  display: flex;
  align-items: center;
  justify-content: center;
  margin-right: 12px;
  font-size: 18px;

  &.type-purchase {
    background: var(--brand-50);
    color: var(--brand-500);
  }

  &.type-sale {
    background: color-mix(in srgb, var(--accent-violet) 10%, var(--surface));
    color: var(--accent-violet);
  }

  &.type-expense {
    background: var(--warning-50);
    color: var(--warning-500);
  }

  &.type-contract {
    background: var(--success-50);
    color: var(--success-500);
  }

  &.type-leave {
    background: var(--surface-sunken);
    color: var(--text-3);
  }

  &.type-payment {
    background: var(--danger-50);
    color: var(--danger-500);
  }

  &.type-quotation {
    background: color-mix(in srgb, var(--accent-violet) 10%, var(--surface));
    color: var(--accent-violet);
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
    color: var(--text-1);
    margin-bottom: 4px;
  }
}

.approval-result {
  font-size: 14px;
  font-weight: 500;

  &.approved {
    color: var(--success-500);
  }

  &.rejected {
    color: var(--danger-500);
  }

  &.withdrawn {
    color: var(--text-3);
  }
}

.swipe-btn {
  height: 100%;
}

.reject-popup {
  padding: 16px;

  .popup-header {
    display: flex;
    justify-content: space-between;
    align-items: center;
    font-size: 16px;
    font-weight: 500;
    margin-bottom: 16px;
  }

  .popup-actions {
    margin-top: 16px;
  }
}
</style>