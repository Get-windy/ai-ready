<template>
  <div class="approval-detail-page">
    <van-nav-bar
      title="审批详情"
      left-arrow
      @click-left="goBack"
    >
      <template #right>
        <van-icon name="ellipsis" size="18" @click="showActions = true" />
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

    <van-action-bar v-if="approvalDetail?.canAct">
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
          <van-icon name="cross" @click="showRejectPopup = false" />
        </div>
        <van-field
          v-model="rejectReason"
          rows="4"
          autosize
          type="textarea"
          placeholder="请输入拒绝原因"
        />
        <div class="popup-actions">
          <van-button block type="primary" @click="confirmReject">确认拒绝</van-button>
        </div>
      </div>
    </van-popup>

  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { showConfirmDialog, showSuccessToast, showToast } from 'vant'
import dayjs from 'dayjs'
import { workflowApi, resolveBizType, resolveStatusLabel, resolveStatusKey } from '@/api/workflow'
import type { WorkflowInstanceDetail } from '@/api/workflow'

const router = useRouter()
const route = useRoute()

const showActions = ref(false)
const showRejectPopup = ref(false)
const rejectReason = ref('')
const loading = ref(false)
const loadError = ref(false)
/** 审批动作提交中 */
const acting = ref(false)
/** 后端流程实例详情原始数据 */
const detail = ref<WorkflowInstanceDetail | null>(null)

const actions = [
  { name: '转交', value: 'transfer' },
  { name: '加签', value: 'countersign' },
  { name: '退回', value: 'return' },
  { name: '打印', value: 'print' }
]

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
    canAct: d.canonicalStatus === 'approving',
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

const loadDetail = async () => {
  const id = String(route.params.id || '')
  if (!id) {
    loadError.value = true
    return
  }
  loading.value = true
  loadError.value = false
  try {
    detail.value = await workflowApi.getInstanceDetail(id)
    if (!detail.value) loadError.value = true
  } catch {
    detail.value = null
    loadError.value = true
    showToast('审批详情加载失败')
  } finally {
    loading.value = false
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
    // WorkflowController:495 POST /api/workflow/{instanceId}/approve
    const res = await workflowApi.approve(id)
    if (res.success) {
      showSuccessToast('审批通过')
      router.back()
    } else {
      showToast(res.message || '审批失败')
    }
  } catch {
    showToast('审批失败，请稍后重试')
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
    // WorkflowController:514 POST /api/workflow/{instanceId}/reject，body { comment }
    const res = await workflowApi.reject(id, rejectReason.value.trim())
    if (res.success) {
      showSuccessToast('已拒绝')
      showRejectPopup.value = false
      rejectReason.value = ''
      router.back()
    } else {
      showToast(res.message || '操作失败')
    }
  } catch {
    showToast('操作失败，请稍后重试')
  } finally {
    acting.value = false
  }
}

/**
 * 移动端暂未接入的审批动作统一提示（不伪造成功）。
 * - 转交：后端有 POST /api/workflow/{instanceId}/transfer，但需要真实人员 ID 选择接口，
 *   移动端当前用的是硬编码假人员列表，未接入 → 不做假成功。
 * - 加签：后端无对应端点（WorkflowController 无 countersign / add-sign）。
 * - 退回：后端仅有任务级 /api/workflow/task/* 的退回，实例级无端点。
 */
const NOT_WIRED_TIP = '该操作暂未在移动端接入，请到 PC 端处理'

const onActionSelect = (action: any) => {
  switch (action.value) {
    case 'transfer':
    case 'countersign':
    case 'return':
      showToast(NOT_WIRED_TIP)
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
  background: var(--surface-sunken, #f5f7fb);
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
  background: linear-gradient(135deg, var(--brand-500, #2f6bff) 0%, var(--brand-600, #1f55e0) 100%);
  color: #fff;

  &.approved {
    background: linear-gradient(135deg, var(--success-500, #16a34a) 0%, #10b981 100%);
  }

  &.rejected {
    background: linear-gradient(135deg, #ee0a24 0%, #ef4444 100%);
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
}

.content-box {
  padding: 12px 16px;
  font-size: 14px;
  line-height: 1.6;
  color: var(--text-1, #0f172a);
}

.file-icon {
  margin-right: 8px;
  color: var(--brand-500, #2f6bff);
}

.step-content {
  .step-title {
    font-size: 14px;
    font-weight: 500;
    color: var(--text-1, #0f172a);
  }

  .step-user {
    font-size: 12px;
    color: var(--text-2, #475569);
    margin-top: 4px;
  }

  .step-time {
    font-size: 12px;
    color: var(--text-3, #64748b);
    margin-top: 2px;
  }

  .step-remark {
    font-size: 12px;
    color: var(--brand-500, #2f6bff);
    margin-top: 4px;
    padding: 4px 8px;
    background: #f0f7ff;
    border-radius: 4px;
  }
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