/**
 * WMS PDA API 客户端
 * 与后端控制器映射对齐
 * 后端所有 PDA 接口前缀: /api/v1/warehouse
 */
import axios from 'axios'
import type { AxiosInstance } from 'axios'
import { showToast } from 'vant'
import { useUserStore } from '@/stores/user'
import type { PdaTaskItem, ReceiptTask, CheckTask, InventoryRecord } from '@/types'

/**
 * 统一 PDA 请求客户端：同一个鉴权/401 处理，按后端前缀区分实例。
 *
 * <p>仓储 PDA 接口在 `/api/v1/warehouse/**`；ERP 侧接口（如批次）在 `/api/erp/**`，
 * 两者都必须带 Sa-Token，不允许页面里裸 fetch。</p>
 */
/** 403 全局提示节流：3 秒内只弹一次，避免并发请求刷屏 */
let lastForbiddenAt = 0
function notifyForbidden(message = '无权限执行该操作') {
  const now = Date.now()
  if (now - lastForbiddenAt < 3000) return
  lastForbiddenAt = now
  showToast(message)
}

function createClient(baseURL: string): AxiosInstance {
  const client = axios.create({ baseURL, timeout: 10000 })
  client.interceptors.request.use(
    (config) => {
      const userStore = useUserStore()
      if (userStore.token) {
        config.headers.Authorization = `Bearer ${userStore.token}`
      }
      return config
    },
    (error) => Promise.reject(error)
  )
  client.interceptors.response.use(
    (response) => {
      const body: any = response.data
      // 后端统一返回 Result<T> = { code: number, message, data }。
      // 页面普遍按「载荷即数组/对象」使用（res.map / tasks.filter），
      // 因此成功时在这里解包。
      // 注意 ERP 批次接口用的是 BatchApiResponse：code 为字符串
      // "SUCCESS"/"CREATED"/"ERROR"，这里一并识别，避免把信封原样当载荷。
      const isNumericEnvelope = typeof body?.code === 'number'
      const isStringEnvelope =
        typeof body?.code === 'string' &&
        ['SUCCESS', 'CREATED', 'ERROR'].includes(body.code)

      if (
        body &&
        typeof body === 'object' &&
        !Array.isArray(body) &&
        (isNumericEnvelope || isStringEnvelope) &&
        ('data' in body || 'message' in body)
      ) {
        const ok = isNumericEnvelope
          ? body.code === 200
          : body.code === 'SUCCESS' || body.code === 'CREATED'
        if (!ok) {
          const message = body.message || '请求失败'
          if (body.code === 403) notifyForbidden(message)
          return Promise.reject(new Error(message))
        }
        return 'data' in body ? body.data : body
      }
      return body
    },
    (error) => {
      if (error.response?.status === 403) {
        notifyForbidden(error.response?.data?.message || '无权限执行该操作')
      }
      if (error.response?.status === 401) {
        const userStore = useUserStore()
        userStore.logout()
        // 与管理端一致：401 清会话后回登录页，并记住原地址
        if (!window.location.pathname.startsWith('/login')) {
          const redirect = window.location.pathname + window.location.search
          window.location.replace(`/login?redirect=${encodeURIComponent(redirect)}`)
        }
      }
      return Promise.reject(error)
    }
  )
  return client
}

const request = createClient('/api/v1/warehouse')
const erpRequest = createClient('/api')

export const api = {
  /** PdaTaskController — 任务聚合 */
  task: {
    getList: () => request.get<any, PdaTaskItem[]>('/tasks'),
    getDetail: (id: number, taskType: string) =>
      request.get<any, Record<string, any>>(`/tasks/${id}`, { params: { taskType } }),
    start: (id: number, taskType: string) =>
      request.put(`/tasks/${id}/start`, { taskType }),
    complete: (id: number, taskType: string) =>
      request.put(`/tasks/${id}/complete`, { taskType }),
  },

  /** PdaReceiveController — 收货 */
  receive: {
    getList: () => request.get<any, ReceiptTask[]>('/receive'),
    getDetail: (id: number) => request.get<any, Record<string, any>>(`/receive/${id}`),
    scanProduct: (id: number, barcode: string, locationCode?: string) =>
      request.post(`/receive/${id}/scan`, { barcode, locationCode }),
    confirmReceive: (id: number, locationCode?: string) =>
      request.post(`/receive/${id}/confirm`, { locationCode }),
    reportException: (id: number, data: Record<string, any>) =>
      request.post(`/receive/${id}/exception`, data),
  },

  /** PdaPutawayController — 上架 */
  putaway: {
    getList: () => request.get<any, any[]>('/putaway'),
    getDetail: (id: number) => request.get(`/putaway/${id}`),
    scan: (id: number, barcode: string) =>
      request.post(`/putaway/${id}/scan`, { barcode }),
    confirm: (id: number) =>
      request.post(`/putaway/${id}/confirm`),
  },

  /** PdaPickController — 拣货 */
  pick: {
    getList: () => request.get<any, any[]>('/pick'),
    getDetail: (id: number) => request.get(`/pick/${id}`),
    verifyScan: (id: number, itemId: number, barcode: string) =>
      request.post(`/pick/${id}/verify`, { itemId, barcode }),
    confirmItem: (itemId: number, quantity: number) =>
      request.put(`/pick/item/${itemId}`, { quantity }),
    completePick: (id: number) =>
      request.put(`/pick/${id}/complete`),
    reportException: (id: number, reason: string) =>
      request.post(`/pick/${id}/exception`, { reason }),
  },

  /** PdaCheckController — 盘点 */
  check: {
    getList: () => request.get<any, CheckTask[]>('/check'),
    getDetail: (id: number) => request.get<any, Record<string, any>>(`/check/${id}`),
    scanLocation: (id: number, barcode: string) =>
      request.post(`/check/${id}/scan-location`, { barcode }),
    scanProduct: (id: number, barcode: string, quantity?: number) =>
      request.post(`/check/${id}/scan-product`, { barcode, quantity }),
    submitResult: (id: number) =>
      request.put(`/check/${id}/submit`),
  },

  /** PdaShipController — 发货 */
  ship: {
    getList: () => request.get<any, any[]>('/ship'),
    getDetail: (id: number) => request.get<any, Record<string, any>>(`/ship/${id}`),
    start: (id: number) => request.put(`/ship/${id}/start`),
    scan: (id: number, barcode: string, quantity?: number) =>
      request.post(`/ship/${id}/scan`, { barcode, quantity }),
    confirm: (id: number) =>
      request.put(`/ship/${id}/confirm`),
  },

  /** PdaMoveController — 移库 */
  move: {
    create: (data: Record<string, any>) => request.post('/move', data),
    getDetail: (id: number) => request.get(`/move/${id}`),
    execute: (id: number) => request.post(`/move/${id}/execute`),
  },

  /** PdaInventoryController — 库存查询 */
  inventory: {
    query: (params?: { productCode?: string; locationCode?: string }) =>
      request.get<any, InventoryRecord[]>('/inventory/query', { params }),
  },

  /**
   * 认证：与管理端/司机端同一套账号体系（`POST /api/auth/login`）。
   * ⚠️ 后端登录**强制图形验证码**，且要求 body 传 `captcha/captchaKey`；
   *    原实现走 `/api/v1/warehouse/auth/login?username=&password=`，既没有验证码，
   *    也不是统一登录端点 —— 登录必然失败。这里改走 `/api` 前缀的 erpRequest。
   */
  auth: {
    getCaptcha: () => erpRequest.get('/auth/captcha'),
    login: (data: { username: string; password: string; captcha?: string; captchaKey?: string }) =>
      erpRequest.post('/auth/login', data),
    logout: () => erpRequest.post('/auth/logout'),
  },

  /**
   * ERP 批次（`BatchNumberController` → `/api/erp/batch-sn/batches`）。
   *
   * <p>PDA 不再自造 `/api/v1/erp-batch-sn/batches`：该前缀没有控制器。
   * 批次状态对齐 `BatchStatusEnum`（ACTIVE/EXPIRED/QUARANTINED/CANCELLED）；
   * 质量状态对齐实体注释与建表默认值（NORMAL/QUARANTINED/DEFECTIVE）。</p>
   */
  batch: {
    page: (params: {
      batchNo?: string
      productCode?: string
      status?: string
      page?: number
      size?: number
    }) => erpRequest.get<any, any>('/erp/batch-sn/batches/page', { params }),
    /** 批次详情；id 为雪花字符串，直接拼进路径，不做 Number 转换 */
    getDetail: (id: string | number) =>
      erpRequest.get<any, any>(`/erp/batch-sn/batches/${id}`),
    /**
     * 质检提交：`POST /api/erp/batch-sn/batches/{id}/quality-inspection`。
     * status 写入 batch_number.quality_status，取值 NORMAL(合格) / DEFECTIVE(不合格) / QUARANTINED(待检)。
     */
    qualityInspection: (
      id: string | number,
      data: { status: string; inspectorId: string; inspectorName: string }
    ) =>
      erpRequest.post<any, any>(`/erp/batch-sn/batches/${id}/quality-inspection`, null, {
        params: data,
      }),
    updateStatus: (batchIds: (string | number)[], newStatus: string) =>
      erpRequest.patch('/erp/batch-sn/batches/status', batchIds, { params: { newStatus } }),
  },

  /** PdaLocationController — 库位查询（按仓库/关键字） */
  location: {
    getList: (params?: { warehouseId?: number; keyword?: string }) =>
      request.get<any, any[]>('/location/list', { params }),
    /** 某库位下的库存商品（移库选商品用） */
    getProducts: (code: string) => request.get<any, any[]>('/inventory/query', { params: { locationCode: code } }),
  },
}

export default api
