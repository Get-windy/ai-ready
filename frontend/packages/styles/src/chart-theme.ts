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
  danger: '#d93a3f',
  info: '#5b6a80',
  purple: '#6d5ef8',
  cyan: '#14b8a6',
  orange: '#ff6b35',
  /* 坐标轴/刻度：与 --border-default、--text-3 同值，白底小字仍可读 */
  axis: '#e2e8f0',
  label: '#5b6a80',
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
