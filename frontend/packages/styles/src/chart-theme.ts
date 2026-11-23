/**
 * 图表主题色板
 * 与设计 token（tokens.css）同源，供 ECharts 等图表统一取色，
 * 避免各页面散落硬编码色值导致视觉不一致。
 */

export const CHART_COLORS = {
  brand: '#2f6bff',
  brandLight: '#6d8eff',
  success: '#16a34a',
  warning: '#f59e0b',
  danger: '#e5484d',
  info: '#64748b',
  purple: '#722ed1',
  cyan: '#13a8a8',
  orange: '#ff6b35',
  axis: '#e8e8e8',
  label: '#999999',
  white: '#ffffff',
  text: '#0f172a'
} as const

/** 系列色（多系列图表按顺序取色） */
export const CHART_SERIES = [
  CHART_COLORS.brand,
  CHART_COLORS.success,
  CHART_COLORS.warning,
  CHART_COLORS.purple,
  CHART_COLORS.cyan,
  CHART_COLORS.orange,
  CHART_COLORS.danger,
  CHART_COLORS.info
]

export type ChartColor = typeof CHART_COLORS[keyof typeof CHART_COLORS]
