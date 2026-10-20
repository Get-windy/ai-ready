/**
 * 标签设计器共用类型与常量。
 *
 * 坐标约定：x / y / w / h 一律是毫米（mm），与后端模板 JSON 一致；
 * 缩放只影响画布显示，不改变数据。
 */

/** 标签画布支持的组件类型（label 即「文本」，与后端引擎 type=label 对齐） */
export type LabelComponentType =
  | 'label'
  | 'field'
  | 'barcode'
  | 'qrcode'
  | 'image'
  | 'line'
  | 'rect'

export interface LabelComponent {
  type: LabelComponentType
  /** 距纸张左边（mm） */
  x: number
  /** 距纸张上边（mm） */
  y: number
  /** 宽（mm） */
  w: number
  /** 高（mm） */
  h: number
  /** 文本内容（type=label） */
  content?: string
  /** 绑定字段名（field / barcode / qrcode） */
  field?: string
  /** 图片地址（type=image） */
  src?: string
  /** 字号（px，按 100% 缩放时的视觉尺寸） */
  fontSize?: number
  /** 字重：normal / bold */
  fontWeight?: string
  /** 对齐：left / center / right */
  textAlign?: 'left' | 'center' | 'right'
  /** 字体 */
  fontFamily?: string
  /** 文字颜色 */
  color?: string
  /** 背景色（矩形也用这个） */
  backgroundColor?: string
  /** 是否显示边框 */
  border?: boolean
  /** 边框宽度（px） */
  borderWidth?: number
  /** 边框颜色 */
  borderColor?: string
  /** 内边距（px） */
  padding?: number
  /** 条码码制，取值与后端 BarcodeImageRenderer 一致 */
  barcodeFormat?: string
  /** 二维码纠错级别 L / M / Q / H（后端引擎预留） */
  errorCorrectionLevel?: string
  /** 组合标识：同组组件一起选中、一起拖动 */
  groupId?: string
  /** 与后端引擎约定的样式白名单，保存时由设计器补齐 */
  style?: Record<string, any>
  [key: string]: any
}

/** 辅助线（mm）：h=水平线（按 y 定位），v=垂直线（按 x 定位） */
export interface LabelGuides {
  h: number[]
  v: number[]
}

/** 空辅助线 */
export function emptyGuides(): LabelGuides {
  return { h: [], v: [] }
}

/** 条码码制：与后端 BarcodeImageRenderer.resolveFormat 支持的取值一致 */
export const BARCODE_FORMATS = [
  'CODE128',
  'CODE39',
  'CODE93',
  'EAN13',
  'EAN8',
  'ITF',
  'UPCA',
  'PDF417',
  'DATA_MATRIX',
] as const

/** 二维码纠错级别 */
export const QR_ERROR_LEVELS = [
  { label: 'L（约 7%）', value: 'L' },
  { label: 'M（约 15%）', value: 'M' },
  { label: 'Q（约 25%）', value: 'Q' },
  { label: 'H（约 30%）', value: 'H' },
]

/** 常用标签纸预设（mm） */
export const LABEL_PRESETS = [
  { label: '40 × 30', width: 40, height: 30 },
  { label: '60 × 40', width: 60, height: 40 },
  { label: '100 × 50', width: 100, height: 50 },
  { label: '100 × 80', width: 100, height: 80 },
]

/** 各标签场景的默认纸型：先给一个最常用的规格，用户可随时改 */
export const SCENE_DEFAULT_PAPER: Record<string, { width: number; height: number }> = {
  BOX: { width: 100, height: 80 },
  LOGISTICS: { width: 100, height: 100 },
  BARCODE: { width: 60, height: 40 },
  COMBO_BARCODE: { width: 80, height: 50 },
  BATCH_BARCODE: { width: 60, height: 40 },
  LOCATION_BARCODE: { width: 60, height: 30 },
}

/** 新建标签组件时的默认尺寸（mm） */
export function defaultLabelComponent(type: LabelComponentType, x: number, y: number): LabelComponent {
  const base: LabelComponent = {
    type,
    x,
    y,
    w: 30,
    h: 8,
    fontSize: 10,
    fontWeight: 'normal',
    textAlign: 'left',
  }
  switch (type) {
    case 'label':
      base.content = '文本'
      break
    case 'field':
      base.field = ''
      base.w = 30
      break
    case 'barcode':
      base.field = ''
      base.barcodeFormat = 'CODE128'
      base.w = 40
      base.h = 15
      break
    case 'qrcode':
      base.field = ''
      base.errorCorrectionLevel = 'M'
      base.w = 20
      base.h = 20
      break
    case 'image':
      base.src = ''
      base.w = 20
      base.h = 20
      break
    case 'line':
      base.w = 30
      base.h = 0.5
      base.borderColor = '#333333'
      break
    case 'rect':
      base.w = 30
      base.h = 15
      base.border = true
      base.borderWidth = 1
      base.borderColor = '#333333'
      break
    default:
      break
  }
  return base
}
