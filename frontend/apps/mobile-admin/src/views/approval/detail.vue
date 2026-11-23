<template>
  <div class="approval-detail-page">
    <van-nav-bar
      title="审批详情"
      left-arrow
      @click-left="goBack"
    >
      <template #right>
        <van-icon name="ellipsis" size="18" role="button" tabindex="0" aria-label="更多操作"
          @click="showActions = true" @keyup.enter="showActions = true" />
      </template>
    </van-nav-bar>

    <div v-if="loading" class="detail-state">
      <van-loading size="24" vertical>加载中...</van-loading>
    </div>
    <van-empty v-else-if="loadError" description="审批详情加载失败或流程实例不存在" />

    <div class="detail-content" v-else-if="approvalDetail">
      <div class="status-card" :class="approvalDetail.status">
        <div class="status-icon">
          <van-icon :name="getStatusIcon(approvalDetail.status)" size="32" />
        </div>
        <div class="status-text">{{ approvalDetail.statusLabel }}</div>
        <div class="status-time">{{ approvalDetail.createTime }}</div>
        <div v-if="approvalDetail.status === 'pending' && !canAct" class="status-hint">
          {{ canActLoading ? '正在确认操作权限...' : '只读查看：当前审批不由你处理' }}
        </div>
      </div>

      <van-cell-group inset title="基本信息">
        <van-cell title="审批类型" :value="approvalDetail.typeLabel" />
        <van-cell title="审批标题" :value="approvalDetail.title" />
        <van-cell title="申请金额" :value="approvalDetail.amount" />
        <van-cell title="申请人" :value="approvalDetail.applicant" />
        <van-cell title="当前节点" :value="approvalDetail.currentNode" />
        <van-cell title="申请时间" :value="approvalDetail.createTime" />
      </van-cell-group>

      <van-cell-group inset title="审批内容">
        <!-- 后端 /api/workflow/instance/detail 不返回审批正文（content），此处如实留空 -->
        <van-empty v-if="!approvalDetail.content" image-size="60" description="后端未提供审批正文" />
        <div v-else class="content-box">
          {{ approvalDetail.content }}
        </div>
      </van-cell-group>

      <van-cell-group inset title="附件">
        <van-cell v-for="file in approvalDetail.attachments" :key="file.id" :title="file.name">
          <template #icon>
            <van-icon :name="getFileIcon(file.type)" size="20" class="file-icon" />
          </template>
          <template #value>
            <van-button size="small" type="primary" plain @click="previewFile(file)">预览</van-button>
          </template>
        </van-cell>
        <van-empty v-if="!approvalDetail.attachments?.length" image-size="60" description="暂无附件（后端详情未提供附件字段）" />
      </van-cell-group>

      <van-cell-group inset title="审批流程">
        <van-steps direction="vertical" :active="approvalDetail.currentStep">
          <van-step v-for="step in approvalDetail.flowSteps" :key="step.id">
            <div class="step-content">
              <div class="step-title">{{ step.title }}</div>
              <div class="step-user">{{ step.userName }}</div>
              <div class="step-time">{{ step.time }}</div>
              <div class="step-remark" v-if="step.remark">{{ step.remark }}</div>
            </div>
          </van-step>
        </van-steps>
        <van-empty v-if="!approvalDetail.flowSteps.length" image-size="60" description="暂无审批流转记录" />
      </van-cell-group>

      <van-cell-group inset title="审批记录">
        <van-cell
          v-for="record in approvalDetail.records"
          :key="record.id"
          :title="record.userName"
          :label="record.time"
        >
          <template #icon>
            <van-icon :name="record.action === 'approve' ? 'success' : 'records'" />
          </template>
          <template #value>
            <van-tag :type="record.actionType">
              {{ record.actionText }}
            </van-tag>
          </template>
        </van-cell>
        <van-empty v-if="!approvalDetail.records.length" image-size="60" description="暂无审批记录" />
      </van-cell-group>
    </div>

    <van-action-bar v-if="approvalDetail && canAct">
      <van-action-bar-button type="danger" text="拒绝" :loading="acting" @click="handleReject" />
      <van-action-bar-button type="primary" text="通过" :loading="acting" @click="handleApprove" />
    </van-action-bar>

    <van-action-sheet
      v-model:show="showActions"
      :actions="actions"
      cancel-text="取消"
      close-on-click-action
      @select="onActionSelect"
    />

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
          <van-button block type="primary" @click="confirmReject">确认拒绝</van-button>
        </div>
      </div>
    </van-popup>

    <!-- 转交：选择目标人员 + 备注，提交实例级 POST /api/workflow/{instanceId}/transfer -->
    <van-popup v-model:show="showTransferPopup" position="bottom" round :style="{ height: '80%' }">
      <div class="transfer-popup">
        <div class="popup-header">
          <span>转交审批</span>
          <van-icon name="cross" role="button" tabindex="0" aria-label="关闭转交审批弹窗"
            @click="showTransferPopup = false" @keyup.enter="showTransferPopup = false" />
        </div>
        <van-search
          v-model="userKeyword"
          placeholder="搜索用户名"
          @search="reloadUsers"
          @clear="reloadUsers"
        />
        <div class="user-list">
          <div v-if="userLoading" class="list-state">
            <van-loading size="20">加载中...</van-loading>
          </div>
          <van-empty v-else-if="!userOptions.length" image-size="60" description="没有可选用户" />
          <van-cell-group v-else inset>
            <van-cell
              v-for="u in userOptions"
              :key="u.id"
              :title="u.name"
              :label="u.isSelf ? '本人账号（不可转交给自己）' : u.label"
              :class="{ 'user-cell-disabled': u.isSelf }"
              clickable
              @click="selectUser(u)"
            >
              <template #right-icon>
                <van-tag v-if="u.isSelf" type="default">本人</van-tag>
                <van-icon
                  v-else-if="transferTarget?.id === u.id"
                  name="success"
                  color="#2f6bff"
                />
              </template>
            </van-cell>
          </van-cell-group>
          <div v-if="hasMoreUsers && !userLoading" class="load-more">
            <van-button size="small" plain type="primary" @click="loadMoreUsers">加载更多</van-button>
          </div>
        </div>
        <div class="transfer-form">
          <van-field
            v-model="transferComment"
            rows="2"
            autosize
            type="textarea"
            maxlength="200"
            show-word-limit
            placeholder="转交备注（可选）"
          />
          <van-button
            block
            type="primary"
            :loading="transferring"
            :disabled="!transferTarget"
            @click="confirmTransfer"
          >
            {{ transferTarget ? `确认转交给 ${transferTarget.name}` : '请选择目标人员' }}
          </van-button>
        </div>
      </div>
    </van-popup>

    <!-- 退回：任务级 action=return，先按实例定位当前用户的待办 taskId -->
    <van-popup v-model:show="showReturnPopup" position="bottom" round>
      <div class="return-popup">
        <div class="popup-header">
          <span>退回</span>
          <van-icon name="cross" role="button" tabindex="0" aria-label="关闭退回弹窗"
            @click="showReturnPopup = false" @keyup.enter="showReturnPopup = false" />
        </div>
        <van-radio-group v-model="returnNode" direction="horizontal" class="return-options">
          <van-radio name="previous">退回至上一节点</van-radio>
          <van-radio name="start">退回至发起人</van-radio>
        </van-radio-group>
        <van-field
          v-model="returnComment"
          rows="3"
          autosize
          type="textarea"
          maxlength="200"
          show-word-limit
          placeholder="退回意见（可选）"
        />
        <div class="popup-actions">
          <van-button block type="primary" :loading="returning" @click="confirmReturn">
            确认退回
          </van-button>
        </div>
      </div>
    </van-popup>

  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, watch } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { showConfirmDialog, showSuccessToast, showToast } from 'vant'
import dayjs from 'dayjs'
import { workflowApi, resolveBizType, resolveStatusLabel, resolveStatusKey } from '@/api/workflow'
import type { WorkflowInstanceDetail } from '@/api/workflow'
import { useUserStore } from '@/stores/user'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()

const showActions = ref(false)
const showRejectPopup = ref(false)
const rejectReason = ref('')
const loading = ref(false)
const loadError = ref(false)
/** 审批动作提交中 */
const acting = ref(false)
/** 后端流程实例详情原始数据 */
const detail = ref<WorkflowInstanceDetail | null>(null)

/**
 * 当前登录用户在该实例上是否确实有待办。
 * WorkflowServiceImpl.getInstanceDetail（:1194）只返回实例/记录，不含 currentTasks / assigneeId，
 * 因此只能按「我的待办」列表匹配 instanceId（见 resolveCanAct）；查询失败一律按只读处理。
 */
const canAct = ref(false)
const canActLoading = ref(false)

/**
 * 可用动作：转交（实例级端点）、退回（任务级端点）、打印。
 * 「加签」后端无对应端点（WorkflowController 只有节点配置项的 countersign 审批模式，
 * 没有运行时加签动作），故不展示入口，避免死菜单。
 * 转交/退回仅对「当前用户有待办」的实例开放；打印始终可用。
 */
const actions = computed(() => {
  const list = [{ name: '打印', value: 'print' }]
  if (canAct.value) {
    list.unshift({ name: '转交', value: 'transfer' }, { name: '退回', value: 'return' })
  }
  return list
})

// ── 转交人员选择 ────────────────────────────────────────────────
const showTransferPopup = ref(false)
const userKeyword = ref('')
const userLoading = ref(false)
/** 目标人员候选（当前租户、状态正常的用户；本人不可选） */
const userOptions = ref<Array<{ id: string; name: string; label: string; isSelf: boolean }>>([])
const userPageNum = ref(1)
const userTotal = ref(0)
const hasMoreUsers = computed(() => userOptions.value.length < userTotal.value)
const transferTarget = ref<{ id: string; name: string } | null>(null)
const transferComment = ref('')
const transferring = ref(false)

// ── 退回 ────────────────────────────────────────────────────────
const showReturnPopup = ref(false)
/** 后端只识别 "previous"；"start" 走「退回至发起人」分支 */
const returnNode = ref('previous')
const returnComment = ref('')
const returning = ref(false)

const currentUserId = computed(() => String(userStore.user?.id ?? ''))

/** 后端错误优先取信封 message（Sa-Token 403 / 参数校验也走同一信封） */
const getErrorMessage = (e: any, fallback: string) => {
  const data = e?.response?.data
  if (typeof data === 'string' && data.trim()) return data
  return data?.message || data?.msg || fallback
}

const formatTime = (value?: string) => {
  if (!value) return '-'
  const d = dayjs(value)
  return d.isValid() ? d.format('YYYY-MM-DD HH:mm') : String(value)
}

/** businessData.amount 为发起时透传的业务金额；没有则留空，不编造 */
const formatAmount = (value: any) => {
  const n = Number(value)
  return Number.isFinite(n)
    ? `¥${n.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`
    : ''
}

/** 后端原始动作串 → 展示文案/配色（不把未知动作硬塞成「拒绝」） */
const ACTION_LABEL: Record<string, { text: string; type: 'success' | 'danger' | 'warning' | 'default' }> = {
  approve: { text: '通过', type: 'success' },
  reject: { text: '拒绝', type: 'danger' },
  transfer: { text: '转交', type: 'default' },
  return: { text: '退回', type: 'warning' },
  intervene: { text: '干预', type: 'warning' },
  submit: { text: '提交', type: 'default' }
}
const actionMeta = (action?: string) =>
  (action && ACTION_LABEL[action]) || { text: action || '-', type: 'default' }

/**
 * 展示模型：仅用后端真实字段（WorkflowController:284 /api/workflow/instance/detail）。
 * 后端详情不返回：附件、审批正文（content）、申请部门、流程节点定义，
 * 这些一律留空态/占位，不编造。
 */
const approvalDetail = computed(() => {
  const d = detail.value
  if (!d) return null
  const biz = resolveBizType(d.businessType)
  const records = Array.isArray(d.records) ? d.records : []
  return {
    id: d.instanceId,
    status: resolveStatusKey(d.canonicalStatus),
    statusLabel: resolveStatusLabel(d.canonicalStatus),
    typeLabel: biz.label,
    title: d.processName || d.currentNode || '审批流程',
    amount: formatAmount(d.businessData?.amount) || '-',
    applicant: d.initiator || '-',
    // 后端详情不返回申请部门
    department: '-',
    createTime: formatTime(d.startTime),
    // 后端不返回审批正文
    content: '',
    currentNode: d.currentNode || '-',
    canAct: canAct.value,
    // 后端不返回附件
    attachments: [] as any[],
    currentStep: records.length,
    // 流程步骤由真实审批记录还原（nodeName / approverName / comment）
    flowSteps: records.map((r, i) => ({
      id: i + 1,
      title: r.nodeName || '审批节点',
      userName: r.approverName || '',
      time: formatTime(r.time),
      remark: r.comment || ''
    })),
    records: records.map((r, i) => {
      const meta = actionMeta(r.action)
      return {
        id: i + 1,
        userName: r.approverName || '',
        action: r.action,
        actionText: meta.text,
        actionType: meta.type,
        time: formatTime(r.time),
        remark: r.comment || ''
      }
    })
  }
})

onMounted(() => {
  loadDetail()
})

/**
 * App.vue 对 router-view 启用了 keep-alive：从列表进入另一条审批时组件实例被复用，
 * onMounted 不会再次执行 → 监听路由参数重新拉详情，避免展示上一条审批的数据。
 */
watch(
  () => route.params.id,
  (id) => {
    if (id) loadDetail()
  }
)

/** 待办匹配分页：一页 200；整页都不是本实例就继续翻，最多 5 页（1000 条待办） */
const CAN_ACT_PAGE_SIZE = 200
const CAN_ACT_MAX_PAGES = 5

/** 在「我的待办」里按 instanceId 匹配当前实例（findMyPendingTaskId 走的是任务页，这里贴近实例视图） */
const myPendingContains = async (instanceId: string): Promise<boolean> => {
  for (let p = 1; p <= CAN_ACT_MAX_PAGES; p++) {
    const rows = await workflowApi.getPending({ page: p, pageSize: CAN_ACT_PAGE_SIZE })
    if (rows.some((row) => String(row.instanceId) === instanceId)) return true
    if (rows.length < CAN_ACT_PAGE_SIZE) return false
  }
  return false
}

/**
 * 只有「实例处于审批中」且「当前用户的待办里确有该实例」才允许通过/拒绝/转交/退回。
 * 详情接口（WorkflowServiceImpl.getInstanceDetail）不含当前任务信息，只能查真实待办；
 * 查询失败按只读处理，绝不盲目显示操作按钮。
 */
const resolveCanAct = async (d: WorkflowInstanceDetail): Promise<boolean> => {
  if (d.canonicalStatus !== 'approving') return false
  try {
    return await myPendingContains(String(d.instanceId))
  } catch {
    return false
  }
}

/** 请求代号：路由参数快速切换时让旧请求结果作废 */
let detailSeq = 0

const loadDetail = async () => {
  const id = String(route.params.id || '')
  if (!id) {
    loadError.value = true
    return
  }
  const seq = ++detailSeq
  loading.value = true
  loadError.value = false
  canAct.value = false
  canActLoading.value = false
  try {
    const data = await workflowApi.getInstanceDetail(id)
    if (seq !== detailSeq) return
    if (!data) {
      detail.value = null
      loadError.value = true
      return
    }
    detail.value = data
    loading.value = false
    if (data.canonicalStatus === 'approving') {
      canActLoading.value = true
      const allowed = await resolveCanAct(data)
      if (seq !== detailSeq) return
      canAct.value = allowed
    }
  } catch {
    if (seq !== detailSeq) return
    detail.value = null
    loadError.value = true
    showToast('审批详情加载失败')
  } finally {
    if (seq === detailSeq) {
      loading.value = false
      canActLoading.value = false
    }
  }
}

const getStatusIcon = (status: string) => {
  const icons: Record<string, string> = {
    pending: 'clock-o',
    approved: 'passed',
    rejected: 'close'
  }
  return icons[status] || 'todo-list-o'
}

const getFileIcon = (type: string) => {
  const icons: Record<string, string> = {
    excel: 'description',
    pdf: 'description',
    word: 'description',
    image: 'photo-o'
  }
  return icons[type] || 'description'
}

const previewFile = (file: any) => {
  showToast(`预览文件: ${file.name}`)
}

const goBack = () => {
  router.back()
}

const handleApprove = async () => {
  try {
    await showConfirmDialog({
      title: '确认通过',
      message: '确定要通过该审批吗？'
    })
  } catch {
    return // 用户取消
  }
  const id = approvalDetail.value?.id
  if (!id) return
  acting.value = true
  try {
    // WorkflowController:540 POST /api/workflow/{instanceId}/approve
    const res = await workflowApi.approve(id)
    if (res.success) {
      showSuccessToast('审批通过')
      router.back()
    } else {
      showToast(res.message || '审批失败')
    }
  } catch (e: any) {
    showToast(getErrorMessage(e, '审批失败，请稍后重试'))
  } finally {
    acting.value = false
  }
}

const handleReject = () => {
  showRejectPopup.value = true
}

const confirmReject = async () => {
  if (!rejectReason.value.trim()) {
    showToast('请输入拒绝原因')
    return
  }
  const id = approvalDetail.value?.id
  if (!id) return
  acting.value = true
  try {
    // WorkflowController:559 POST /api/workflow/{instanceId}/reject，body { comment }
    const res = await workflowApi.reject(id, rejectReason.value.trim())
    if (res.success) {
      showSuccessToast('已拒绝')
      showRejectPopup.value = false
      rejectReason.value = ''
      router.back()
    } else {
      showToast(res.message || '操作失败')
    }
  } catch (e: any) {
    showToast(getErrorMessage(e, '操作失败，请稍后重试'))
  } finally {
    acting.value = false
  }
}

/**
 * 人员候选：GET /api/workflow/transfer-targets。
 * 使用转交权限（workflow:task:transfer），普通审批人也能用；只返回 id/姓名。
 * 后端 LIMIT 100，这里按关键字过滤，不再分页。
 */
const loadUsers = async (reset: boolean) => {
  if (reset) {
    userPageNum.value = 1
    userTotal.value = 0
    userOptions.value = []
  }
  userLoading.value = true
  try {
    const rows = (await workflowApi.transferTargets(userKeyword.value.trim() || undefined)).map((u) => {
      const id = String(u.userId)
      const name = u.nickname || u.realName || u.username || `用户${id}`
      const label = [u.username, u.nickname && u.realName ? u.realName : ''].filter(Boolean).join(' · ')
      return { id, name, label, isSelf: id === currentUserId.value }
    })
    userOptions.value = rows
    userTotal.value = rows.length
  } catch (e: any) {
    if (reset) {
      userOptions.value = []
      userTotal.value = 0
    }
    showToast(getErrorMessage(e, '用户列表加载失败'))
  } finally {
    userLoading.value = false
  }
}

const reloadUsers = () => loadUsers(true)
const loadMoreUsers = () => loadUsers(false)

const openTransfer = () => {
  if (!approvalDetail.value?.canAct) {
    showToast('当前审批不可操作')
    return
  }
  transferTarget.value = null
  transferComment.value = ''
  showTransferPopup.value = true
  reloadUsers()
}

const selectUser = (u: { id: string; isSelf: boolean }) => {
  if (u.isSelf) {
    showToast('不能转交给自己')
    return
  }
  const hit = userOptions.value.find((item) => item.id === u.id)
  if (hit) transferTarget.value = { id: hit.id, name: hit.name }
}

/** 雪花 ID 超出安全整数时保留字符串（后端 Long 可由 Jackson 从数字字符串转换） */
const toIdPayload = (id: string) => {
  const n = Number(id)
  return Number.isSafeInteger(n) ? n : id
}

const confirmTransfer = async () => {
  const id = approvalDetail.value?.id
  if (!id || !transferTarget.value) return
  transferring.value = true
  try {
    // WorkflowController:578 POST /api/workflow/{instanceId}/transfer，权限 workflow:task:transfer
    const res = await workflowApi.transfer(
      id,
      toIdPayload(transferTarget.value.id),
      transferComment.value.trim() || undefined
    )
    if (res.success) {
      showSuccessToast(res.message || '转交成功')
      showTransferPopup.value = false
      router.back()
    } else {
      showToast(res.message || '转交失败')
    }
  } catch (e: any) {
    showToast(getErrorMessage(e, '转交失败，请稍后重试'))
  } finally {
    transferring.value = false
  }
}

/**
 * 退回走任务级端点（WorkflowController:423 POST /api/workflow/task/approve，action=return）。
 * 实例详情不返回 taskId，先在自己的待办里按 instanceId 定位 taskId；
 * 找不到说明当前用户在该实例上没有待办（已被处理/不是自己的任务），如实提示而不伪造成功。
 */
const confirmReturn = async () => {
  const id = approvalDetail.value?.id
  if (!id) return
  returning.value = true
  try {
    const taskId = await workflowApi.findMyPendingTaskId(id)
    if (!taskId) {
      showToast('未找到你的待办任务，无法退回（可能已被处理）')
      return
    }
    const res = await workflowApi.returnTask(
      taskId,
      returnNode.value === 'previous' ? 'previous' : 'start',
      returnComment.value.trim() || undefined
    )
    if (res.success) {
      showSuccessToast(res.message || '已退回')
      showReturnPopup.value = false
      router.back()
    } else {
      showToast(res.message || '退回失败')
    }
  } catch (e: any) {
    showToast(getErrorMessage(e, '退回失败，请稍后重试'))
  } finally {
    returning.value = false
  }
}

const onActionSelect = (action: any) => {
  switch (action.value) {
    case 'transfer':
      openTransfer()
      break
    case 'return':
      if (!approvalDetail.value?.canAct) {
        showToast('当前审批不可操作')
        break
      }
      showReturnPopup.value = true
      break
    case 'print':
      try {
        window.print()
      } catch {
        showToast('当前环境不支持打印')
      }
      break
  }
}
</script>

<style scoped lang="scss">
.approval-detail-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 60px;
}

.detail-state {
  display: flex;
  justify-content: center;
  padding-top: 120px;
}

.status-card {
  padding: 24px;
  text-align: center;
  background: linear-gradient(135deg, var(--brand-500) 0%, var(--brand-600) 100%);
  color: #fff;

  &.approved {
    background: linear-gradient(135deg, var(--success-500) 0%, #10b981 100%);
  }

  &.rejected {
    background: linear-gradient(135deg, var(--danger-500) 0%, #ef4444 100%);
  }

  .status-icon {
    margin-bottom: 8px;
  }

  .status-text {
    font-size: 18px;
    font-weight: 500;
    margin-bottom: 4px;
  }

  .status-time {
    font-size: 12px;
    opacity: 0.8;
  }

  .status-hint {
    margin-top: 8px;
    font-size: 12px;
    opacity: 0.85;
  }
}

.content-box {
  padding: 12px 16px;
  font-size: 14px;
  line-height: 1.6;
  color: var(--text-1);
}

.file-icon {
  margin-right: 8px;
  color: var(--brand-500);
}

.step-content {
  .step-title {
    font-size: 14px;
    font-weight: 500;
    color: var(--text-1);
  }

  .step-user {
    font-size: 12px;
    color: var(--text-2);
    margin-top: 4px;
  }

  .step-time {
    font-size: 12px;
    color: var(--text-3);
    margin-top: 2px;
  }

  .step-remark {
    font-size: 12px;
    color: var(--brand-500);
    margin-top: 4px;
    padding: 4px 8px;
    background: #f0f7ff;
    border-radius: 4px;
  }
}

.reject-popup,
.return-popup {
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

.return-options {
  padding: 4px 0 12px;
  gap: 16px;
}

.transfer-popup {
  display: flex;
  flex-direction: column;
  height: 100%;
  padding-top: 16px;

  .popup-header {
    display: flex;
    justify-content: space-between;
    align-items: center;
    font-size: 16px;
    font-weight: 500;
    padding: 0 16px 8px;
  }

  .user-list {
    flex: 1;
    overflow-y: auto;
    min-height: 0;
  }

  .list-state {
    display: flex;
    justify-content: center;
    padding: 40px 0;
  }

  .user-cell-disabled {
    opacity: 0.5;
  }

  .load-more {
    display: flex;
    justify-content: center;
    padding: 12px 0 20px;
  }

  .transfer-form {
    padding: 12px 16px calc(16px + env(safe-area-inset-bottom));
    border-top: 1px solid var(--border-1, #eef1f6);
    background: var(--surface);
  }
}
</style>