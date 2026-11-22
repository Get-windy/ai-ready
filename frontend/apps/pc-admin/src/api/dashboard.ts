import request, { type ApiResponse, type RequestOptions } from '@/utils/request'

// ── 类型定义 ────────────────────────────────────────────

/**
 * KPI 统计数据（2026-10-02 Layer 3 整改后的完整形状）。
 *
 * 对象形状（todaySales/todayPurchase/pendingApprovals/stockAlerts）是给旧消费方的兼容面；
 * 扁平数字（todayIncome…paymentAmount）是给工作台「实时数据」卡片与 KPI 指标条直接取用的
 * —— 这些字段此前在前端是**硬编码的假数**。
 *
 * ⚠️ 字段缺失表示「本系统没有该口径的数据源」，前端应显示 `—` 而不是 `0`：
 * 显示 0 会让人以为"统计到了、结果是 0"，那是另一种"装作有"。
 *
 * ⚠️ 财务 / 经营汇总字段（收入、成本、费用、毛利、纯利、月度销售与采购）需要
 * `finance:report:view`；无权限的账号（销售员、客服、仓管等）**拿不到这些键**，
 * 而不是拿到 0。工作台据此隐藏整块卡片。
 */
export interface DashboardStats {
  todaySales: { value: number; trend: number; trendType: 'up' | 'down' | 'warn' }
  yesterdaySales: { value: number; trend: number; trendType: 'up' | 'down' | 'warn' }
  monthSales: { value: number; trend: number; trendType: 'up' | 'down' | 'warn' }
  todayPurchase: { value: number; trend: number; trendType: 'up' | 'down' | 'warn' }
  yesterdayPurchase: { value: number; trend: number; trendType: 'up' | 'down' | 'warn' }
  monthPurchase: { value: number; trend: number; trendType: 'up' | 'down' | 'warn' }
  pendingApprovals: { value: number; trendType: 'up' | 'down' | 'warn' }
  stockAlerts: { value: number; trend: number; trendType: 'up' | 'down' | 'warn' }

  // ── 扁平数字（工作台直接消费）──
  todayIncome?: number
  monthlyIncome?: number
  todayExpense?: number
  monthlyExpense?: number
  /** 毛利（2026-10-18 起语义明确为「收入 − 营业成本」；旧字段名保留兼容） */
  todayProfit?: number
  monthlyProfit?: number
  // ── 会计口径明细（利润表逐级）──
  todayCost?: number
  monthlyCost?: number
  todayGrossProfit?: number
  monthlyGrossProfit?: number
  /** 期间费用 = 销售 + 管理 + 研发 + 财务费用 */
  todayPeriodExpense?: number
  monthlyPeriodExpense?: number
  todayTaxSurcharge?: number
  monthlyTaxSurcharge?: number
  todayNonOperatingIncome?: number
  monthlyNonOperatingIncome?: number
  todayNonOperatingExpense?: number
  monthlyNonOperatingExpense?: number
  todayOperatingProfit?: number
  monthlyOperatingProfit?: number
  todayTotalProfit?: number
  monthlyTotalProfit?: number
  todayIncomeTax?: number
  monthlyIncomeTax?: number
  todayNetProfit?: number
  monthlyNetProfit?: number
  salesAmount?: number
  orderAmount?: number
  returnAmount?: number
  paymentAmount?: number
  customerCount?: number
  pendingShip?: number
  pendingReceive?: number
  stockAlert?: number
  pendingApproval?: number
}

/** 趋势图数据 */
export interface TrendChartData {
  /** 本次返回的天数（后端按它生成 categories，前端不要再自己造日期轴） */
  days?: number
  categories: string[]
  series: TrendSeries[]
}

export interface TrendSeries {
  name: string
  data: number[]
}

/** 销售排行条目 */
export interface RankingItem {
  id: string | number
  code?: string
  name?: string
  amount: number
  quantity?: number
  orders?: number
}

export interface RankingResult {
  type: 'product' | 'customer' | 'employee'
  range: string
  fromDate: string
  toDate: string
  /** 榜内金额合计（只统计 limit 内的条目，不是区间总额） */
  total: number
  items: RankingItem[]
}

/** 待办事项 */
export interface TodoItem {
  id: number
  title: string
  time: string
  type: 'approval' | 'alert' | 'info'
}

/** 库存预警 */
export interface StockAlertItem {
  id: number
  code: string
  name: string
  current: number
  safe: number
  level: 'high' | 'low'
}

// ── API 方法 ────────────────────────────────────────────

export const dashboardApi = {
  /**
   * 获取仪表盘 KPI 统计数据。
   *
   * @param options.timeout 可选：工作台用它把聚合接口的等待压到 15s，
   *   超时后局部显示「—」，不再拖住趋势图与排行的加载。
   * @param options.maxRetries 可选：工作台传 0 —— 聚合接口很重，超时重试会放大成并发。
   */
  getStats(
    params?: { startDate?: string; endDate?: string },
    options?: RequestOptions,
  ): Promise<ApiResponse<DashboardStats>> {
    return request.get('/dashboard/stats', params, options)
  },

  /**
   * 获取销售趋势图数据。
   * @param days 天数（含今天），1~92；工作台的「本月/本周/本季度」用它表达
   */
  getTrend(params?: { days?: number }): Promise<ApiResponse<TrendChartData>> {
    return request.get('/dashboard/trend', { params })
  },

  /** 销售排行（商品 / 客户 / 员工） */
  getRankings(params: {
    type: 'product' | 'customer' | 'employee'
    range?: 'today' | 'month'
    limit?: number
  }): Promise<ApiResponse<RankingResult>> {
    return request.get('/dashboard/rankings', { params })
  },

  /** 获取待办事项列表 */
  getTodos(): Promise<ApiResponse<TodoItem[]>> {
    return request.get('/dashboard/todos')
  },

  /** 获取库存预警列表 */
  getAlerts(): Promise<ApiResponse<StockAlertItem[]>> {
    return request.get('/dashboard/alerts')
  }
}
