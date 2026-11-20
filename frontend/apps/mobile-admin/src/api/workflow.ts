/**
 * 移动端审批中心 —— 工作流真实端点封装
 *
 * ⚠️ 本文件**不走** `@/api` 里的默认实例：那个实例的 baseURL 曾是后端并不存在的
 *    旧版管理端前缀（形如 v1/admin，全仓 grep 无命中），用它打任何审批接口都必 404。
 *    这里单独建实例、baseURL 用真实的 `/api`，与 pc-admin 的 `utils/request.ts` 完全一致；
 *    开发态由 vite proxy 把 `/api` 转发到 core-api（5655 端口）。
 *
 * 后端控制器：core/api/core-api/src/main/java/cn/aiedge/workflow/controller/WorkflowController.java
 * （@RequestMapping("/api/workflow")，行号对齐 2026-10-02）：
 *   GET /api/workflow/pending            :302 我的待办（workflow_task 表 assigneeId + status=0 + taskType=1）
 *   GET /api/workflow/approved           :322 我的已办（同表 status ∈ {1,2} + taskType=1）
 *   GET /api/workflow/my-applications    :340 我发起的（workflow_instance 表 applicantId）
 *   GET /api/workflow/pending/count      :358 待办数量（角标）
 *   GET /api/workflow/task/page          :370 任务分页（tab=todo/done，行内含 taskId + instanceId）
 *   POST /api/workflow/task/approve      :423 按任务审批（action=return 为真实节点回退）
 *   POST /api/workflow/{id}/approve      :540 审批通过（按**实例 ID**，非 taskId）
 *   POST /api/workflow/{id}/reject       :559 审批拒绝（同上）
 *   POST /api/workflow/{id}/transfer     :578 实例级转交（body { toUserId, comment }）
 * 全部用 Sa-Token（`resolveUserId` 在无 X-User-Id 头时回退 StpUtil.getLoginIdAsLong），
 * 因此移动端带 Bearer token 即可，无需额外请求头。
 *
 * 返回体：`ApiResponse<Map>`，业务数据在 `data` 里：
 *   { instances: WorkflowInstance[], total?, page, pageSize }
 * 字段口径见 WorkflowConverter.toModel（service/impl/WorkflowConverter.java:286）：
 *   workflowName←流程定义名 / businessType / businessData（原样透传发起时的 formData，含 amount）
 *   status（canonical 串：approving/approved/rejected/withdrawn/cancelled/suspended/terminated）
 *   applicantName / applyTime←createTime / completeTime←finishTime
 */

import axios from 'axios'
import { useUserStore } from '@/stores/user'

/** 工作流实例（后端 WorkflowInstance 模型；雪花 ID 一律按字符串处理，禁止 Number 转换） */
export interface WorkflowInstance {
  instanceId: string
  definitionId?: string
  workflowName?: string
  /** 业务类型：后端实发为 purchase_order / sale_order（其它单据暂未接工作流） */
  businessType?: string
  businessId?: string
  /** 发起时透传的业务数据（如 amount / orderNo / supplierName） */
  businessData?: Record<string, any>
  currentNodeId?: string
  currentNodeName?: string
  /** 规范状态串：approving / approved / rejected / withdrawn / cancelled / suspended / terminated */
  status?: string
  applicantId?: string
  applicantName?: string
  applyTime?: string
  completeTime?: string
  tenantId?: string
}

/**
 * 审批记录（WorkflowServiceImpl.getInstanceDetail:1095 逐条组装）
 * action 为后端原始动作串（approve / reject / intervene / ...）
 */
export interface WorkflowRecord {
  nodeName?: string
  approverName?: string
  action?: string
  comment?: string
  time?: string
}

/**
 * 流程实例详情（WorkflowServiceImpl.getInstanceDetail:1073 出参口径）
 * ⚠️ 后端**不返回**：附件、审批正文（富文本 content）、申请部门、流程节点定义（flowSteps）。
 *    businessData 为发起时透传的业务数据（采购：orderNo/amount/supplierId/supplierName；
 *    销售：orderNo/amount/customerId/customerName），由 WorkflowApprovalFacadeImpl 追加 bizNo。
 */
export interface WorkflowInstanceDetail {
  instanceId: string
  definitionId?: string
  /** 流程定义名（列表里的 workflowName 同源） */
  processName?: string
  /** 监控态（toMonitorStatus）：running / completed / rejected / withdrawn / ... */
  status?: string
  /** 规范态：approving / approved / rejected / withdrawn / cancelled / suspended / terminated */
  canonicalStatus?: string
  /** 申请人名（后端无姓名时回退为申请人 ID 字符串） */
  initiator?: string
  applicantId?: string
  startTime?: string
  endTime?: string
  currentNode?: string
  businessType?: string
  businessData?: Record<string, any>
  result?: string
  records?: WorkflowRecord[]
}

const request = axios.create({
  baseURL: '/api',
  timeout: 15000
})

request.interceptors.request.use(
  (config) => {
    const userStore = useUserStore()
    if (userStore.token) {
      config.headers.Authorization = `Bearer ${userStore.token}`
    }
    return config
  },
  (error) => Promise.reject(error)
)

request.interceptors.response.use(
  (response) => response.data,
  (error) => {
    if (error.response?.status === 401) {
      const userStore = useUserStore()
      userStore.logout()
    }
    return Promise.reject(error)
  }
)

/** 这三个端点后端只接受分页参数，没有 类型/时间/申请人 过滤入参 */
export interface WorkflowPageParams {
  page?: number
  pageSize?: number
}

function pageParams(params?: WorkflowPageParams) {
  return { page: params?.page ?? 1, pageSize: params?.pageSize ?? 20 }
}

/**
 * 我的待办任务分页（WorkflowController:370 `GET /api/workflow/task/page?tab=todo`）。
 * 任务行包含 taskId 与 instanceId 的对应关系，是任务级动作（退回）定位 taskId 的唯一入口。
 */
async function fetchTodoTasks(params?: WorkflowPageParams): Promise<WorkflowTaskPage> {
  const res: any = await request.get('/workflow/task/page', {
    params: { tab: 'todo', pageNum: params?.page ?? 1, pageSize: params?.pageSize ?? 100 }
  })
  const data = res?.data ?? {}
  return {
    records: Array.isArray(data.records) ? data.records : [],
    total: Number(data.total) || 0
  }
}

export const workflowApi = {
  /** 我的待办 */
  async getPending(params?: WorkflowPageParams): Promise<WorkflowInstance[]> {
    const res: any = await request.get('/workflow/pending', { params: pageParams(params) })
    return Array.isArray(res?.data?.instances) ? res.data.instances : []
  },

  /** 我的已办 */
  async getApproved(params?: WorkflowPageParams): Promise<WorkflowInstance[]> {
    const res: any = await request.get('/workflow/approved', { params: pageParams(params) })
    return Array.isArray(res?.data?.instances) ? res.data.instances : []
  },

  /** 我发起的 */
  async getMyApplications(params?: WorkflowPageParams): Promise<WorkflowInstance[]> {
    const res: any = await request.get('/workflow/my-applications', { params: pageParams(params) })
    return Array.isArray(res?.data?.instances) ? res.data.instances : []
  },

  /** 待办数量（Tab 角标） */
  async getPendingCount(): Promise<number> {
    const res: any = await request.get('/workflow/pending/count')
    const count = res?.data?.count
    return Number.isFinite(Number(count)) ? Number(count) : 0
  },

  /**
   * 流程实例详情（审批详情页用）。
   * 后端：WorkflowController:284 `GET /api/workflow/instance/detail?instanceId=`
   * （也兼容 `id` 参数，两者取其一即可）。返回体见下方 WorkflowInstanceDetail。
   */
  async getInstanceDetail(instanceId: string): Promise<WorkflowInstanceDetail | null> {
    const res: any = await request.get('/workflow/instance/detail', { params: { instanceId } })
    const data = res?.data
    return data && typeof data === 'object' ? (data as WorkflowInstanceDetail) : null
  },

  /**
   * 审批通过（按**实例 ID**，与 /pending /approved 返回的 instanceId 同一口径）。
   * 后端：WorkflowController:540 `POST /api/workflow/{instanceId}/approve`，
   * body 可空 `{ comment? }`；HTTP 恒 200，成败看 `data.success`。
   */
  async approve(instanceId: string, comment?: string): Promise<WorkflowTaskActionResult> {
    const res: any = await request.post(`/workflow/${instanceId}/approve`, { comment })
    return res?.data ?? { success: false, message: '审批失败' }
  },

  /** 审批拒绝（WorkflowController:559 `POST /api/workflow/{instanceId}/reject`） */
  async reject(instanceId: string, comment?: string): Promise<WorkflowTaskActionResult> {
    const res: any = await request.post(`/workflow/${instanceId}/reject`, { comment })
    return res?.data ?? { success: false, message: '操作失败' }
  },

  /**
   * 实例级转交（WorkflowController:578 `POST /api/workflow/{instanceId}/transfer`）。
   * body `{ toUserId, comment }`；后端 toUserId 为 Long，传数字或数字字符串均可。
   * 权限码 workflow:task:transfer（无权限时后端 403，调用方需展示真实错误）。
   */
  async transfer(
    instanceId: string,
    toUserId: number | string,
    comment?: string
  ): Promise<WorkflowTaskActionResult> {
    const res: any = await request.post(`/workflow/${instanceId}/transfer`, { toUserId, comment })
    return res?.data ?? { success: false, message: '转交失败' }
  },

  /**
   * 转交目标人员（WorkflowController `/workflow/transfer-targets`）。
   * 使用转交权限而非 tenant-admin:user:list，普通审批人可用；只返回 id/姓名。
   */
  async transferTargets(keyword?: string): Promise<Array<{
    userId: string
    username?: string
    nickname?: string
    realName?: string
  }>> {
    const res: any = await request.get('/workflow/transfer-targets', {
      params: keyword ? { keyword } : undefined
    })
    const data = res?.data ?? res
    return Array.isArray(data) ? data : []
  },

  /** 我的待办任务分页（见 fetchTodoTasks；任务行含 taskId + instanceId） */
  async getTodoTasks(params?: WorkflowPageParams): Promise<WorkflowTaskPage> {
    return fetchTodoTasks(params)
  },

  /**
   * 在「我的待办」里定位指定实例的 taskId。
   * 实例详情接口不返回 taskId，而任务级端点（退回）只认 taskId；
   * 按 100 条/页翻页查找，最多 20 页，找不到返回 null（调用方据此提示真实原因）。
   */
  async findMyPendingTaskId(instanceId: string): Promise<string | null> {
    const pageSize = 100
    const maxPages = 20
    for (let page = 1; page <= maxPages; page++) {
      const { records, total } = await fetchTodoTasks({ page, pageSize })
      const hit = records.find((r) => String(r.instanceId) === String(instanceId))
      if (hit?.taskId) return String(hit.taskId)
      if (!records.length || page * pageSize >= total) break
    }
    return null
  },

  /**
   * 任务级退回（WorkflowController:423 `POST /api/workflow/task/approve`，
   * action=return）。后端 returnNode 仅识别 "previous"（退回上一节点），
   * 其它值（含 "start"）一律按「退回至发起人」处理（WorkflowServiceImpl:1308）。
   * 权限码 workflow:task:approve。
   */
  async returnTask(
    taskId: string,
    returnNode: 'previous' | 'start',
    comment?: string
  ): Promise<WorkflowTaskActionResult> {
    const res: any = await request.post('/workflow/task/approve', {
      taskId,
      action: 'return',
      returnNode,
      comment
    })
    return res?.data ?? { success: false, message: '退回失败' }
  }
}

/** 审批动作返回体（HTTP 恒 200，成败在 success） */
export interface WorkflowTaskActionResult {
  success: boolean
  message: string
}

/**
 * 任务页行（WorkflowServiceImpl.toTaskRecord:2294 出参口径）。
 * 仅任务页 `/task/page` 返回 taskId / instanceId 的对应关系；
 * 实例详情 `/instance/detail` **不含** taskId，因此任务级动作需要先在这里定位待办。
 */
export interface WorkflowTaskRow {
  taskId: string
  instanceId?: string
  taskName?: string
  processName?: string
  assignee?: string
  /** 0=待处理 1=已处理 2=已转交 */
  status?: number
  action?: string
  comment?: string
  createTime?: string
  handleTime?: string
}

export interface WorkflowTaskPage {
  records: WorkflowTaskRow[]
  total: number
}

// ── 展示映射（与后端口径逐一对齐，禁止编造枚举） ────────────────

/** 业务类型 → 展示类型键 + 中文名；未知类型如实回退，不猜 */
export function resolveBizType(businessType?: string): { type: string; label: string } {
  const map: Record<string, { type: string; label: string }> = {
    purchase_order: { type: 'purchase', label: '采购' },
    sale_order: { type: 'sale', label: '销售' }
  }
  if (businessType && map[businessType]) return map[businessType]
  return { type: 'default', label: businessType || '审批' }
}

/** 实例状态 → 展示标签（WorkflowConverter.instanceStatusToString 的 7 值规范词表） */
export function resolveStatusLabel(status?: string): string {
  const map: Record<string, string> = {
    approving: '审批中',
    approved: '已通过',
    rejected: '已驳回',
    withdrawn: '已撤回',
    cancelled: '已取消',
    suspended: '已挂起',
    terminated: '已终止'
  }
  return (status && map[status]) || '审批中'
}

/** 待办列表的状态键（用于 van-tag 配色） */
export function resolveStatusKey(status?: string): string {
  if (status === 'approved') return 'approved'
  if (status === 'rejected' || status === 'terminated') return 'rejected'
  return 'pending'
}
