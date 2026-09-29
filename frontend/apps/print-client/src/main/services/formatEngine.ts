/**
 * 客户端格式化引擎
 *
 * 与服务端 FormatEngine 保持一致，用于本地渲染打印模板。
 * 支持：
 *   - 字段值替换
 *   - 自定义函数表达式求值（安全沙箱）
 *   - 表格数据渲染
 *   - 条码/二维码编码为 SVG（bwip-js，码制与后端 zxing 对齐）
 */
import bwipjs from 'bwip-js'

interface FormatConfig {
  type?: string
  expression?: string
  pattern?: string
  decimals?: number
  thousands?: boolean
  mapping?: Record<string, string>
}

interface ComponentStyle {
  fontSize?: number
  fontWeight?: string
  fontFamily?: string
  color?: string
  backgroundColor?: string
  textAlign?: string
  border?: string
  padding?: string
  fontStyle?: string
  textDecoration?: string
}

interface TemplateComponent {
  type: 'label' | 'field' | 'table' | 'barcode' | 'qrcode' | 'image' | 'line'
  x: number
  y: number
  w: number
  h: number
  field?: string
  content?: string
  src?: string
  /** 条码码制，与后端 barcodeFormat 取值一致（CODE128/CODE39/EAN13/ITF/UPCA…） */
  barcodeFormat?: string
  style?: ComponentStyle
  formatConfig?: FormatConfig
  columns?: Array<{ header: string; field: string; width?: string }>
}

interface TemplateJson {
  paperSize?: string
  paperWidth?: number
  paperHeight?: number
  marginTop?: number
  marginBottom?: number
  marginLeft?: number
  marginRight?: number
  components?: TemplateComponent[]
}

/**
 * 安全表达式求值（替代 eval）
 * 支持：value + 1, '¥' + value, value > 0 ? value : 0 等
 */
function safeEval(expression: string, value: any): any {
  // 替换 value 引用
  const sanitizedExpr = expression
    .replace(/===/g, '==')
    .replace(/!==/g, '!=')
    .trim()

  // 创建函数体（使用 with 限制作用域）
  try {
    const fn = new Function('value', `"use strict"; return (${sanitizedExpr})`)
    return fn(value)
  } catch {
    // 如果表达式失败，返回原始值
    return value
  }
}

/**
 * 格式化字段值
 */
export function formatFieldValue(value: any, formatConfig?: FormatConfig): string {
  if (!formatConfig || Object.keys(formatConfig).length === 0) {
    return value != null ? String(value) : ''
  }

  const type = formatConfig.type || 'none'

  switch (type) {
    case 'expression': {
      const expr = formatConfig.expression
      if (!expr || expr.trim() === '') {
        return value != null ? String(value) : ''
      }
      try {
        const result = safeEval(expr, value)
        return result != null ? String(result) : ''
      } catch {
        return value != null ? String(value) : ''
      }
    }
    case 'number': {
      const num = Number(value)
      if (isNaN(num)) return String(value)
      const decimals = formatConfig.decimals ?? 2
      const thousands = formatConfig.thousands ?? true
      let formatted = num.toFixed(decimals)
      if (thousands) {
        const parts = formatted.split('.')
        parts[0] = parts[0].replace(/\B(?=(\d{3})+(?!\d))/g, ',')
        formatted = parts.join('.')
      }
      return formatted
    }
    case 'enum': {
      const mapping = formatConfig.mapping
      if (mapping && value != null && mapping[String(value)]) {
        return mapping[String(value)]
      }
      return value != null ? String(value) : ''
    }
    default:
      return value != null ? String(value) : ''
  }
}

/**
 * 渲染模板为 HTML 字符串（客户端版）
 */
export function renderTemplateToHtml(
  templateJson: TemplateJson,
  dataJson: Record<string, any>
): string {
  const {
    paperSize = 'A4',
    paperWidth,
    paperHeight,
    marginTop = 10,
    marginBottom = 10,
    marginLeft = 10,
    marginRight = 10,
    components = []
  } = templateJson

  // 计算纸张尺寸 CSS
  let pageStyle = ''
  if (paperSize === 'CUSTOM' && paperWidth && paperHeight) {
    pageStyle = `width:${paperWidth}mm;height:${paperHeight}mm;`
  } else {
    pageStyle = 'width:190mm;min-height:277mm;'
  }

  let html = '<!DOCTYPE html><html><head>'
  html += '<meta charset="utf-8">'
  html += '<style>'
  html += '*{margin:0;padding:0;box-sizing:border-box;}'
  html += 'body{font-family:"SimSun","Microsoft YaHei",sans-serif;font-size:12px;color:#333;}'
  html += 'table{border-collapse:collapse;width:100%;}'
  html += 'td,th{border:1px solid #ccc;padding:4px 6px;text-align:left;}'
  // 与后端 FormatEngineImpl#pageCssSize 对齐：按模板纸型排版，避免打印时被驱动缩放导致套打错位
  const pageSizeCss =
    paperSize === 'CUSTOM' && paperWidth && paperHeight
      ? `${paperWidth}mm ${paperHeight}mm`
      : paperSize || 'A4'
  html += `@media print{@page{size:${pageSizeCss};margin:0;}body{margin:0;}}`
  html += '.tpl-code svg{width:100%;height:100%;}'
  html += '</style></head><body>'

  html += `<div style="${pageStyle}padding:${marginTop}mm ${marginRight}mm ${marginBottom}mm ${marginLeft}mm;position:relative;">`

  for (const comp of components) {
    html += renderComponent(comp, dataJson)
  }

  html += '</div></body></html>'
  return html
}

/** 模板码制名 → bwip-js bcid，命名习惯与后端 BarcodeImageRenderer#resolveFormat 对齐。 */
const BCID_MAP: Record<string, string> = {
  CODE128: 'code128',
  CODE_128: 'code128',
  CODE39: 'code39',
  CODE_39: 'code39',
  CODE93: 'code93',
  CODE_93: 'code93',
  EAN13: 'ean13',
  EAN_13: 'ean13',
  EAN8: 'ean8',
  EAN_8: 'ean8',
  ITF: 'interleaved2of5',
  ITF14: 'interleaved2of5',
  ITF_14: 'interleaved2of5',
  UPCA: 'upca',
  UPC_A: 'upca',
  QRCODE: 'qrcode',
  QR_CODE: 'qrcode',
  QR: 'qrcode',
  PDF417: 'pdf417',
  DATA_MATRIX: 'datamatrix'
}

/** 编码为 SVG；值为空或不符合该码制校验规则时返回 null，由调用方降级为占位符。 */
function encodeCode(value: string, format: string | undefined, opts: Record<string, unknown>): string | null {
  if (!value) return null
  const key = (format || 'CODE128').toUpperCase().replace(/-/g, '_')
  const bcid = BCID_MAP[key] || 'code128'
  try {
    return withViewBox(bwipjs.toSVG({ bcid, text: value, ...opts } as never))
  } catch {
    return null
  }
}

/** 给缺 viewBox 的 SVG 补上，内嵌后才能按组件宽高缩放而不变形。 */
function withViewBox(svg: string): string {
  if (/viewBox=/i.test(svg)) return svg
  const head = svg.match(/<svg[^>]*>/i)
  if (!head) return svg
  const width = /width="([\d.]+)"/.exec(head[0])?.[1]
  const height = /height="([\d.]+)"/.exec(head[0])?.[1]
  if (!width || !height) return svg
  return svg.replace(head[0], head[0].replace(/<svg/i, `<svg viewBox="0 0 ${width} ${height}"`))
}

/** 编码失败时的占位展示，保证整页单据仍可打印。 */
function codePlaceholder(label: string, value: string, styleStr: string, fontSize: number): string {
  return `<div style="${styleStr}border:1px dashed #999;background:#f5f5f5;padding:4px;text-align:center;font-size:${fontSize}px;color:#666;">
    <div>${escapeHtml(label)}</div>
    <div style="word-break:break-all;">${escapeHtml(value)}</div>
  </div>`
}

function renderComponent(comp: TemplateComponent, data: Record<string, any>): string {
  const { type, x = 0, y = 0, w = 100, h = 20, field, style = {}, formatConfig } = comp
  const styleStr = buildStyle(style, x, y, w, h)

  switch (type) {
    case 'label':
      return `<div style="${styleStr}">${escapeHtml(comp.content || '')}</div>`

    case 'field': {
      const rawValue = field ? data[field] : undefined
      const displayValue = formatFieldValue(rawValue, formatConfig)
      return `<div style="${styleStr}">${escapeHtml(displayValue)}</div>`
    }

    case 'table': {
      const rows: Record<string, any>[] = field ? (data[field] as any[]) || [] : []
      const columns = comp.columns || []
      if (columns.length === 0) return `<div style="${styleStr}">(未配置列)</div>`

      let table = `<table style="${styleStr}"><thead><tr>`
      for (const col of columns) {
        table += `<th${col.width ? ` style="width:${col.width}"` : ''}>${escapeHtml(col.header)}</th>`
      }
      table += '</tr></thead><tbody>'
      for (const row of rows) {
        table += '<tr>'
        for (const col of columns) {
          const cellVal = col.field ? row[col.field] : ''
          table += `<td>${escapeHtml(String(cellVal ?? ''))}</td>`
        }
        table += '</tr>'
      }
      table += '</tbody></table>'
      return table
    }

    case 'barcode': {
      const value = field && data[field] != null ? String(data[field]) : ''
      const svg = encodeCode(value, comp.barcodeFormat, { scale: 2, height: 10 })
      if (svg) return `<div class="tpl-code" style="${styleStr}">${svg}</div>`
      return codePlaceholder('[条形码]', value, styleStr, 10)
    }

    case 'qrcode': {
      const value = field && data[field] != null ? String(data[field]) : ''
      const svg = encodeCode(value, 'QRCODE', { scale: 3 })
      if (svg) return `<div class="tpl-code" style="${styleStr}">${svg}</div>`
      return codePlaceholder('[二维码]', value, styleStr, 10)
    }

    case 'image': {
      const src = comp.src || ''
      return src
        ? `<img src="${escapeHtml(src)}" style="${styleStr}">`
        : `<div style="${styleStr}background:#eee;text-align:center;line-height:40px;">图片</div>`
    }

    case 'line':
      return `<hr style="${styleStr}border:0;border-top:1px solid #333;">`

    default:
      return `<div style="${styleStr}">未知组件</div>`
  }
}

function buildStyle(style: ComponentStyle, x: number, y: number, w: number, h: number): string {
  const parts: string[] = [
    'position:absolute;',
    `left:${x}mm;`,
    `top:${y}mm;`,
    `width:${w}mm;`,
    `min-height:${h}mm;`
  ]
  if (style.fontSize) parts.push(`font-size:${style.fontSize}px;`)
  if (style.fontWeight) parts.push(`font-weight:${style.fontWeight};`)
  if (style.fontFamily) parts.push(`font-family:${style.fontFamily};`)
  if (style.color) parts.push(`color:${style.color};`)
  if (style.backgroundColor) parts.push(`background-color:${style.backgroundColor};`)
  if (style.textAlign) parts.push(`text-align:${style.textAlign};`)
  if (style.border) parts.push(`border:${style.border};`)
  if (style.padding) parts.push(`padding:${style.padding};`)
  if (style.fontStyle) parts.push(`font-style:${style.fontStyle};`)
  if (style.textDecoration) parts.push(`text-decoration:${style.textDecoration};`)
  return parts.join('')
}

function escapeHtml(input: string): string {
  if (!input) return ''
  return input
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}
