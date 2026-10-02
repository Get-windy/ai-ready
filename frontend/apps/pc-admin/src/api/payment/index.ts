import request from '@/utils/request'
import type { PageResult, Result } from '@/api/common'

// 支付渠道枚举
export const PAYMENT_CHANNEL_MAP: Record<string, { name: string; color: string }> = {
  ALIPAY: { name: '支付宝', color: 'blue' },
  WECHAT: { name: '微信支付', color: 'green' },
  UNIONPAY: { name: '银联支付', color: 'orange' },
  BANK: { name: '银行转账', color: 'purple' },
  CASH: { name: '现金/线下', color: 'default' }
}

// 支付状态枚举
export const PAYMENT_STATUS_MAP: Record<number, { text: string; color: string }> = {
  0: { text: '待支付', color: 'warning' },
  1: { text: '支付中', color: 'processing' },
  2: { text: '已支付', color: 'success' },
  3: { text: '已取消', color: 'default' },
  4: { text: '支付失败', color: 'error' }
}

// 退款状态枚举
export const REFUND_STATUS_MAP: Record<number, { text: string; color: string }> = {
  0: { text: '待处理', color: 'warning' },
  1: { text: '处理中', color: 'processing' },
  2: { text: '已退款', color: 'success' },
  3: { text: '已拒绝', color: 'error' }
}

// ── 支付配置（设置 → 系统配置 → 支付配置，菜单 80623） ──
//
// 2026-09-18 重写：原实现在此「借用」/config/list + /config/save-value 暂存渠道参数，
// 而后端写路径只写缓存、读路径只返回内置 12 条 → 保存后重新打开抽屉永远为空（P0 假保存）。
// 现改为调用 core-payment 的专用端点 /payment/config/*，全部真实读写 sys_project_config。

export interface PaymentChannelParam {
  appId?: string
  merchantNo?: string
  appSecret?: string
  notifyUrl?: string
  enabled?: boolean

  // ── 回调验签凭据（2026-09-21 新增，与后端 cn.aiedge.payment.dto.PaymentChannelParam 对齐）──
  //
  // 前 5 个字段够「发起支付」，但**不够验签回调**：
  //   · 支付宝异步通知是 RSA2 签名，验签要**支付宝公钥**（不是应用私钥）；
  //   · 微信支付 APIv3 是「平台证书签名 + APIv3 密钥 AES-GCM 加密 resource」，
  //     验签要**平台证书公钥**，解 resource 还要 **APIv3 密钥**。
  //
  // ⚠️⚠️ 2026-09-23 更正：此处原写「不配这些，回调端点会 fail-closed 拒绝
  // （不会「不验签当成功」）」—— **与实现相反，会误导排障**。实测口径（见
  // TRADE_MODULE_AUDIT_20260923.md P0-2）：
  //   · 三个验签器类（AlipayCallbackVerifier / WechatCallbackVerifier /
  //     UnionPayCallbackVerifier）**只有单元测试引用，生产代码零调用**；
  //   · POST /api/payment/callback/{channel} 直接调渠道实现的 handleCallback，
  //     而 Alipay/Wechat/UnionPay/Cash 四个渠道实现都是 `record.setStatus(2)`
  //     的无条件成功桩 ⇒ **当前行为恰恰是「不验签当成功」**。
  // ⚠️ 2026-09-26 更新：验签器**已经接线**（core-payment 的回调改为 fail-closed，
  //    由 PaymentCallbackVerifier 分发；未配置凭据/验签失败一律拒绝改单）。
  //    故下面这些字段**配了就生效**；不配则对应的渠道回调会被拒绝（而不是"不验签当成功"）。

  // ⚠️ 2026-09-26 补「签名」凭据：只有公钥能**验**，没有私钥就**签不了** ——
  //    真接支付宝/银联后，下单/查单/退款都必须用应用（商户）私钥签名。
  /** 【签名·支付宝】应用私钥（PKCS8、Base64，可带 PEM 头尾） */
  alipayPrivateKey?: string
  /** 【可选·支付宝】网关地址（沙箱可覆盖，默认 openapi.alipay.com/gateway.do） */
  alipayGateway?: string
  /** 【验签·支付宝】支付宝公钥（Base64，可带 PEM 头尾） */
  alipayPublicKey?: string
  /** 【验签·微信】APIv3 密钥（32 位） */
  wechatApiV3Key?: string
  /**
   * 【验签·微信】平台证书表：JSON 对象，键=证书序列号，值=PEM 公钥。
   * 形如 `{"5157F09E…":"-----BEGIN PUBLIC KEY-----\n…\n-----END PUBLIC KEY-----"}`。
   * **为什么是表**：微信平台证书会轮换、轮换期新旧并存，回调头 `Wechatpay-Serial` 指定用哪张；
   * 只配一张的话，轮换当天全部回调验签失败。
   */
  wechatPlatformCerts?: string
  /**
   * 【验签·银联】平台证书表：JSON 对象，键=证书 ID（certId），值=PEM 公钥。
   * 银联回调报文带 `certId` 指明用哪张证书验签；证书换发时新旧并存，故同样是「表」。
   */
  unionPayCerts?: string
  /** 【签名·银联】商户私钥（PKCS8、Base64，可带 PEM 头尾） */
  unionPayMerchantPrivateKey?: string
  /** 【签名·银联】证书 ID（certId，随签名一起上送） */
  unionPayCertId?: string
  /** 【可选·银联】网关地址（默认银联全渠道正式网关） */
  unionPayGateway?: string
}

/** 「支付方式」Tab 的一行：渠道（来自后端渠道 Bean）+ 已保存的参数 */
export interface PaymentChannelConfigVO {
  channelCode: string
  channelName: string
  minAmount: number
  maxAmount: number
  /**
   * 本租户下是否可用 = 渠道自身可用 且 凭据就绪。
   *
   * 2026-09-21 口径变更：原为「渠道 Bean 的 isAvailable」，而所有渠道实现都无条件返回 true
   * ⇒ **没配任何凭据也显示「可用」**。现在未配凭据 / 凭据格式无效都算不可用。
   */
  available: boolean
  /**
   * 回调验签凭据是否已配置**且格式有效**（公钥能解析成 RSA key）。
   * 与 available 分开返回，用于区分「渠道不支持」与「渠道支持但你没配凭据」。
   * 现金/银行转账不走回调，恒为 true。
   */
  credentialReady?: boolean
  appId?: string
  merchantNo?: string
  notifyUrl?: string
  /** 密钥原文不在列表回传，只给「是否已配置」 */
  secretConfigured?: boolean
  enabled?: boolean
  updateTime?: string
}

/** 「微信公众号配置」/「在线退款」Tab 的一行：一个配置项 */
export interface PaymentConfigItemVO {
  itemKey: string
  itemName: string
  itemValue: string
  /** text（文本）/ boolean（开关）/ password（密钥，界面掩码） */
  valueType: string
  description?: string
  updateTime?: string
}

/** 「场景配置」Tab 的一行：一个支付场景 × 允许的渠道集合 */
export interface PaymentSceneVO {
  sceneCode: string
  sceneName: string
  channels: string[]
  updateTime?: string
}

export const paymentConfigApi = {
  // ── Tab② 支付方式 ──

  /** 渠道配置列表（渠道清单来自后端渠道 Bean，参数来自已落库的配置） */
  listChannels: (params?: { keyword?: string; enabled?: boolean }) =>
    request.get<Result<PaymentChannelConfigVO[]>>('/payment/config/channels', { params }),

  /** 单渠道参数（编辑抽屉回填，含密钥原文） */
  getChannelParam: (channelCode: string) =>
    request.get<Result<PaymentChannelParam>>(`/payment/config/channels/${channelCode}`),

  /** 保存渠道参数（真实落库；保存后必须重新 GET 回读） */
  saveChannelParam: (channelCode: string, data: PaymentChannelParam) =>
    request.post<Result<void>>(`/payment/config/channels/${channelCode}`, data),

  // ── Tab① 微信公众号配置 / Tab④ 在线退款 ──

  /** 配置项列表（tab: wechat / refund） */
  listItems: (tab: 'wechat' | 'refund', keyword?: string) =>
    request.get<Result<PaymentConfigItemVO[]>>('/payment/config/items', { params: { tab, keyword } }),

  /** 保存单个配置项 */
  saveItem: (itemKey: string, itemValue: string) =>
    request.post<Result<void>>('/payment/config/items', { itemKey, itemValue }),

  // ── Tab③ 场景配置 ──

  listScenes: (keyword?: string) =>
    request.get<Result<PaymentSceneVO[]>>('/payment/config/scenes', { params: { keyword } }),

  saveScene: (sceneCode: string, channels: string[]) =>
    request.post<Result<void>>(`/payment/config/scenes/${sceneCode}`, { channels }),

  // ── Tab④ 在线退款：说明文案（后端下发，逐字对标 ql361） ──

  refundNotes: () =>
    request.get<Result<string[]>>('/payment/config/refund-notes')
}

// 对账状态枚举（与后端 payment_reconciliation.status 注释一致；3「处理中」用于页面统计口径）
export const RECON_STATUS_MAP: Record<number, { text: string; color: string }> = {
  0: { text: '待对账', color: 'warning' },
  1: { text: '已对账', color: 'success' },
  2: { text: '有差异', color: 'error' },
  3: { text: '处理中', color: 'processing' }
}

// 支付请求类型
export interface PaymentRequest {
  id: number
  tenantId: number
  bizType: string
  bizId: number
  bizNo: string
  amount: number
  channel: string
  status: number
  channelOrderNo: string
  channelTradeNo: string
  expireTime: string
  paidTime: string
  remark: string
  payerId: number
  payerName: string
  createTime: string
}

// 支付记录类型
export interface PaymentRecord {
  id: number
  tenantId: number
  requestId: number
  channel: string
  channelOrderNo: string
  channelTradeNo: string
  amount: number
  status: number
  callbackTime: string
  callbackData: string
  errorCode: string
  errorMsg: string
  createTime: string
}

// 退款请求类型
export interface RefundRequest {
  id: number
  tenantId: number
  /** 支付请求ID；业务侧发起的线下退款登记为空（迁移 V11.576.0 起允许） */
  paymentId: number | null
  /** 业务来源类型：MALL_ORDER=商城订单；支付中心自建退款为空 */
  bizType?: string
  /** 业务来源单据ID */
  bizId?: number
  /** 业务来源单号快照 */
  bizNo?: string
  amount: number
  reason: string
  status: number
  channelRefundNo: string
  refundedTime: string
  applicantId: number
  applicantName: string
  approverId: number
  approveRemark: string
  createTime: string
}

// 退款记录类型
export interface RefundRecord {
  id: number
  tenantId: number
  requestId: number
  channel: string
  channelRefundNo: string
  amount: number
  status: number
  callbackTime: string
  callbackData: string
  errorCode: string
  errorMsg: string
  createTime: string
}

// 对账记录类型
export interface PaymentReconciliation {
  id: number
  tenantId: number
  reconcileDate: string
  channel: string
  totalCount: number
  totalAmount: number
  successCount: number
  successAmount: number
  diffCount: number
  diffAmount: number
  status: number
  reconciledTime: string
  remark: string
  createTime: string
}

// 渠道信息
export interface ChannelInfo {
  code: string
  name: string
  minAmount: number
  maxAmount: number
  available: boolean
}

// 支付请求 API
export const paymentApi = {
  // 创建支付请求
  create: (params: { bizType: string; bizId: number; bizNo: string; amount: number; channel: string }) =>
    request.post<Result<PaymentRequest>>('/payment/request', params),

  // 分页查询支付请求（业务类型 / 业务单号 / 渠道 / 状态 / 创建时间区间 / 付款人）
  pageRequest: (params: {
    pageNum: number
    pageSize: number
    bizType?: string
    bizNo?: string
    channel?: string
    status?: number
    startTime?: string
    endTime?: string
    /** 付款人（模糊）；后端 PaymentController#pagePaymentRequest 支持 */
    payerName?: string
  }) => request.get<Result<PageResult<PaymentRequest>>>('/payment/request/page', { params }),

  // 支付请求统计（后端聚合：待支付/成功/失败 + 累计金额）
  statRequest: (params?: { channel?: string }) =>
    request.get<Result<Record<string, any>>>('/payment/request/stat', { params }),

  // 查询支付请求详情
  getRequest: (id: number) =>
    request.get<Result<PaymentRequest>>(`/payment/request/${id}`),

  // 取消支付请求
  cancel: (id: number) =>
    request.post<Result<void>>(`/payment/request/${id}/cancel`),

  // 确认线下支付
  confirmOffline: (id: number, channelOrderNo: string) =>
    request.post<Result<void>>(`/payment/request/${id}/confirm`, null, { params: { channelOrderNo } }),

  // 确认支付
  confirmPayment: (id: number, params: { method?: string; remark?: string; channelOrderNo?: string }) =>
    request.post<Result<void>>(`/payment/request/${id}/confirm`, params),

  // 分页查询支付记录（渠道 / 状态 / 渠道订单号 / 支付时间区间）
  pageRecord: (params: {
    pageNum: number
    pageSize: number
    channel?: string
    status?: number
    channelOrderNo?: string
    startTime?: string
    endTime?: string
  }) => request.get<Result<PageResult<PaymentRecord>>>('/payment/record/page', { params }),

  // 支付记录统计（后端聚合：成功/失败笔数 + 成功金额合计）
  statRecord: (params?: { channel?: string }) =>
    request.get<Result<Record<string, any>>>('/payment/record/stat', { params }),

  // 获取可用支付渠道
  getChannels: (amount: number) =>
    request.get<Result<ChannelInfo[]>>('/payment/channels', { params: { amount } })
}

// 退款请求 API
export const refundApi = {
  // 创建退款请求
  create: (params: { paymentId: number; amount: number; reason: string }) =>
    request.post<Result<RefundRequest>>('/refund/request', params),

  // 分页查询退款请求（状态 / 单号 / 退款日期区间 / 渠道）
  pageRequest: (params: {
    pageNum: number
    pageSize: number
    status?: number
    refundNo?: string
    startTime?: string
    endTime?: string
    channel?: string
  }) => request.get<Result<PageResult<RefundRequest>>>('/refund/request/page', { params }),

  // 退款请求统计（后端聚合：待审批/已批准/已拒绝 + 退款金额合计）
  statRequest: (params?: { channel?: string }) =>
    request.get<Result<Record<string, any>>>('/refund/request/stat', { params }),

  // 查询退款请求详情
  getRequest: (id: number) =>
    request.get<Result<RefundRequest>>(`/refund/request/${id}`),

  // 审批退款
  approve: (id: number, approved: boolean, remark?: string) =>
    request.post<Result<void>>(`/refund/request/${id}/approve`, null, { params: { approved, remark } }),

  // 分页查询退款记录
  pageRecord: (params: { pageNum: number; pageSize: number; channel?: string }) =>
    request.get<Result<PageResult<RefundRecord>>>('/refund/record/page', { params })
}

// 对账 API
export const reconciliationApi = {
  // 执行日对账
  execute: (date: string, channel?: string) =>
    request.post<Result<PaymentReconciliation[]>>('/reconciliation/execute', null, { params: { date, channel } }),

  // 分页查询对账记录
  page: (params: { pageNum: number; pageSize: number; startDate?: string; endDate?: string; channel?: string; status?: number }) =>
    request.get<Result<PageResult<PaymentReconciliation>>>('/reconciliation/page', { params }),

  // 查询对账详情
  get: (id: number) =>
    request.get<Result<PaymentReconciliation>>(`/reconciliation/${id}`),

  // 处理差异（method：MANUAL手工调账 / IGNORE忽略差异 / REPROCESS重新对账）
  handleDifference: (id: number, params: { method: string; remark: string }) =>
    request.post<Result<void>>(`/reconciliation/${id}/handle`, null, { params }),

  // 对账统计（后端聚合：已对账/有差异/处理中 + 差异金额合计）
  stat: (params?: { startDate?: string; endDate?: string; channel?: string }) =>
    request.get<Result<Record<string, any>>>('/reconciliation/stat', { params }),

  // 获取待对账日期列表
  getPendingDates: (channel?: string) =>
    request.get<Result<string[]>>('/reconciliation/pending-dates', { params: { channel } })
}