/**
 * 客户端格式化引擎
 *
 * 与后端 FormatEngineImpl 保持同一套口径，用于本地渲染打印模板：
 *   - v1 自由布局：components 绝对坐标（mm）
 *   - v2 分区流式：sections（pageHeader/docHeader/items/summary/pageFooter）
 *   - 真条码/二维码（bwip-js 输出 SVG）
 *   - 水印 / 公章 / 明细价格隐藏
 *   - copies 多联（每联注入 copyName/copyLabel，联间强制分页）
 *
 * 后端是唯一的基准实现；这里只做「同样输入 → 同样的关键结构/文本」，
 * HTML 细节（如 img 与 svg）允许不同，契约测试覆盖关键结构。
 */
import bwipjs from 'bwip-js'

export interface FormatConfig {
  type?: string
  expression?: string
  pattern?: string
  decimals?: number
  thousands?: boolean
  mapping?: Record<string, string>
}

export interface ComponentStyle {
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
  lineHeight?: string | number
}

export interface TemplateComponent {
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
  columns?: Array<Record<string, any>>
}

/** 分区流式元素（页眉/页脚/单据头/合计区共用） */
export interface SectionItem {
  type?: 'label' | 'field' | 'barcode' | 'qrcode' | 'image' | 'pageNumber'
  field?: string
  label?: string
  content?: string
  src?: string
  /** 栅格跨度（单据头/合计区），默认 1 */
  span?: number
  /** 小数位（数值列） */
  digits?: number
  formatConfig?: FormatConfig
  barcodeFormat?: string
  /** 页码格式，默认「第{0}页 / 共{1}页」 */
  format?: string
  style?: ComponentStyle
}

export interface ItemsSection {
  field?: string
  columns?: Array<Record<string, any>>
  /** 列定义从数据里取（结果集打印），取不到时回落模板 columns */
  columnsFrom?: string
  rowsPerPage?: number
  rowHeight?: number
  fillBlankRows?: boolean
  repeatHeader?: boolean
  border?: boolean
  showTotal?: boolean
  totalLabel?: string
  emptyWhenNoData?: boolean
}

export interface FieldGridSection {
  items?: SectionItem[]
  columns?: number
  labelSpan?: number
  border?: boolean
}

export interface FlowSection {
  items?: SectionItem[]
  height?: number
  repeat?: boolean
  position?: 'bottom' | 'flow'
}

export interface SectionsConfig {
  pageHeader?: FlowSection
  docHeader?: FieldGridSection
  items?: ItemsSection
  summary?: FieldGridSection
  pageFooter?: FlowSection
}

export interface WatermarkConfig {
  text?: string
  image?: string
  opacity?: number
  angle?: number
  fontSize?: number
  color?: string
  repeat?: boolean
}

export interface StampConfig {
  src?: string
  x?: number
  y?: number
  w?: number
  h?: number
  opacity?: number
}

export interface CopySpec {
  name?: string
  label?: string
}

export interface TemplateJson {
  paperSize?: string
  paperWidth?: number
  paperHeight?: number
  pageWidth?: number
  pageHeight?: number
  marginTop?: number
  marginBottom?: number
  marginLeft?: number
  marginRight?: number
  /** v2 分区模板的边距对象，优先于 marginTop 等扁平字段 */
  margin?: { top?: number; right?: number; bottom?: number; left?: number }
  /** 套打偏移（mm） */
  offsetX?: number
  offsetY?: number
  freeLayout?: boolean
  components?: TemplateComponent[]
  sections?: SectionsConfig
  watermark?: WatermarkConfig
  stamp?: StampConfig
  hidePrices?: boolean
  priceVisibility?: 'HIDE' | 'MASK' | string
  /** 多联配置：[{name,label}] */
  copies?: CopySpec[]
  scene?: string
  templateMode?: string
}

// ══════════════════════════════════════════════════════════════════════
// 工具函数
// ══════════════════════════════════════════════════════════════════════

function str(v: any, fallback = ''): string {
  if (v === null || v === undefined) return fallback
  const s = String(v)
  return s === '' ? fallback : s
}

function numOf(v: any, fallback: number): number {
  if (typeof v === 'number' && isFinite(v)) return v
  if (v === null || v === undefined) return fallback
  const n = Number(v)
  return isFinite(n) ? n : fallback
}

function intOf(v: any, fallback: number): number {
  if (typeof v === 'number' && isFinite(v)) return Math.trunc(v)
  if (v === null || v === undefined) return fallback
  const n = Number(v)
  return isFinite(n) ? Math.trunc(n) : fallback
}

function boolOf(v: any, fallback: boolean): boolean {
  if (v === null || v === undefined) return fallback
  if (typeof v === 'boolean') return v
  return String(v).toLowerCase() !== 'false'
}

/** mm 数值去掉多余的 .0，避免 210.0mm 这种脏输出 */
function fmt(v: number): string {
  if (Number.isInteger(v)) return String(v)
  return String(Math.round(v * 100) / 100)
}

function clamp(v: number, min: number, max: number): number {
  return Math.max(min, Math.min(max, v))
}

function escapeHtml(input: any): string {
  if (input === null || input === undefined) return ''
  return String(input)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

/** 与后端 formatNumber(Object,int) 一致：千分位 + 固定小数位 */
function formatNumberFixed(value: any, digits: number): string {
  if (value === null || value === undefined) return ''
  const n = Number(value)
  if (!isFinite(n)) return String(value)
  const negative = n < 0
  const fixed = Math.abs(n).toFixed(digits)
  const parts = fixed.split('.')
  parts[0] = parts[0].replace(/\B(?=(\d{3})+(?!\d))/g, ',')
  return (negative ? '-' : '') + parts.join('.')
}

/**
 * 受限表达式求值（替代 eval / new Function）。
 *
 * <p>打印模板的 {@code formatConfig.expression} 来自可编辑模板；此前直接
 * {@code new Function(...)} 会在 Electron 主进程执行任意 JS（等同 RCE）。
 * 这里只实现模板需要的语法子集，**不存在**属性访问、函数调用、new、await 等入口：
 * <pre>
 *   字面量   数字 / '字符串' / "字符串" / true / false / null / undefined
 *   变量     仅 value
 *   运算     + - * / %  == != === !== &gt; &gt;= &lt; &lt;=  &amp;&amp; || !  ?:  括号
 * </pre>
 *
 * <p>语义对齐 JS 的常用行为：{@code +} 任一侧为字符串即拼接，比较运算按数值优先。
 * 任何不支持的字符/语法都抛错，由 {@link formatFieldValue} 回退为原值。</p>
 */
type ExprToken = { kind: 'num' | 'str' | 'id' | 'op'; text: string; num?: number }

function tokenizeExpression(src: string): ExprToken[] {
  const tokens: ExprToken[] = []
  let i = 0
  while (i < src.length) {
    const c = src[i]
    if (/\s/.test(c)) {
      i++
      continue
    }
    if (c === '"' || c === "'") {
      const quote = c
      let j = i + 1
      let out = ''
      while (j < src.length && src[j] !== quote) {
        if (src[j] === '\\' && j + 1 < src.length) {
          out += src[j + 1]
          j += 2
          continue
        }
        out += src[j]
        j++
      }
      if (j >= src.length) throw new Error('unterminated string literal')
      tokens.push({ kind: 'str', text: out })
      i = j + 1
      continue
    }
    if (/[0-9]/.test(c) || (c === '.' && /[0-9]/.test(src[i + 1] || ''))) {
      const m = /^(?:\d+(?:\.\d+)?|\.\d+)/.exec(src.slice(i))
      if (!m) throw new Error('invalid number')
      tokens.push({ kind: 'num', text: m[0], num: Number(m[0]) })
      i += m[0].length
      continue
    }
    if (/[A-Za-z_$]/.test(c)) {
      const m = /^[A-Za-z_$][A-Za-z0-9_$]*/.exec(src.slice(i))
      if (!m) throw new Error('invalid identifier')
      tokens.push({ kind: 'id', text: m[0] })
      i += m[0].length
      continue
    }
    const three = src.slice(i, i + 3)
    if (three === '===' || three === '!==') {
      tokens.push({ kind: 'op', text: three })
      i += 3
      continue
    }
    const two = src.slice(i, i + 2)
    if (['==', '!=', '>=', '<=', '&&', '||'].includes(two)) {
      tokens.push({ kind: 'op', text: two })
      i += 2
      continue
    }
    if ('+-*/%!<>?:()'.includes(c)) {
      tokens.push({ kind: 'op', text: c })
      i++
      continue
    }
    throw new Error(`unsupported character: ${c}`)
  }
  return tokens
}

/** JS 宽松相等（只覆盖模板会用到的类型） */
function looseEquals(a: any, b: any): boolean {
  if (a === b) return true
  if (a === null || a === undefined || b === null || b === undefined) {
    return (a === null || a === undefined) && (b === null || b === undefined)
  }
  if (typeof a === 'number' && typeof b === 'number') return a === b
  if (typeof a === 'number' || typeof b === 'number') return Number(a) === Number(b)
  if (typeof a === 'boolean' || typeof b === 'boolean') return Boolean(a) === Boolean(b)
  return String(a) === String(b)
}

function toNumber(v: any): number {
  if (typeof v === 'number') return v
  if (v === null || v === undefined || v === '') return 0
  return Number(v)
}

class ExpressionParser {
  private pos = 0

  constructor(
    private readonly tokens: ExprToken[],
    private readonly value: any
  ) {}

  parse(): any {
    const result = this.ternary()
    if (this.pos !== this.tokens.length) {
      throw new Error('unexpected token: ' + this.tokens[this.pos].text)
    }
    return result
  }

  private peek(): ExprToken | undefined {
    return this.tokens[this.pos]
  }

  private matchOp(...ops: string[]): boolean {
    const token = this.peek()
    if (token && token.kind === 'op' && ops.includes(token.text)) {
      this.pos++
      return true
    }
    return false
  }

  private expectOp(op: string): void {
    if (!this.matchOp(op)) {
      throw new Error(`expected ${op}`)
    }
  }

  private ternary(): any {
    const cond = this.binaryOr()
    if (this.matchOp('?')) {
      const whenTrue = this.ternary()
      this.expectOp(':')
      const whenFalse = this.ternary()
      return cond ? whenTrue : whenFalse
    }
    return cond
  }

  private binaryOr(): any {
    let left = this.binaryAnd()
    while (this.matchOp('||')) {
      const right = this.binaryAnd()
      left = left || right
    }
    return left
  }

  private binaryAnd(): any {
    let left = this.equality()
    while (this.matchOp('&&')) {
      const right = this.equality()
      left = left && right
    }
    return left
  }

  private equality(): any {
    let left = this.relational()
    for (let op = this.peek(); op && op.kind === 'op' && ['==', '!=', '===', '!=='].includes(op.text); op = this.peek()) {
      this.pos++
      const right = this.relational()
      const equal = looseEquals(left, right)
      left = op.text === '==' || op.text === '===' ? equal : !equal
    }
    return left
  }

  private relational(): any {
    let left = this.additive()
    for (let op = this.peek(); op && op.kind === 'op' && ['>', '>=', '<', '<='].includes(op.text); op = this.peek()) {
      this.pos++
      const right = this.additive()
      if (op.text === '>') left = left > right
      else if (op.text === '>=') left = left >= right
      else if (op.text === '<') left = left < right
      else left = left <= right
    }
    return left
  }

  private additive(): any {
    let left = this.multiplicative()
    for (let op = this.peek(); op && op.kind === 'op' && (op.text === '+' || op.text === '-'); op = this.peek()) {
      this.pos++
      const right = this.multiplicative()
      if (op.text === '+') {
        left = typeof left === 'string' || typeof right === 'string' ? String(left) + String(right) : toNumber(left) + toNumber(right)
      } else {
        left = toNumber(left) - toNumber(right)
      }
    }
    return left
  }

  private multiplicative(): any {
    let left = this.unary()
    for (let op = this.peek(); op && op.kind === 'op' && ['*', '/', '%'].includes(op.text); op = this.peek()) {
      this.pos++
      const right = this.unary()
      if (op.text === '*') left = toNumber(left) * toNumber(right)
      else if (op.text === '/') left = toNumber(left) / toNumber(right)
      else left = toNumber(left) % toNumber(right)
    }
    return left
  }

  private unary(): any {
    if (this.matchOp('!')) return !this.unary()
    if (this.matchOp('-')) return -toNumber(this.unary())
    return this.primary()
  }

  private primary(): any {
    const token = this.peek()
    if (!token) throw new Error('unexpected end of expression')
    this.pos++
    if (token.kind === 'num') return token.num
    if (token.kind === 'str') return token.text
    if (token.kind === 'id') {
      switch (token.text) {
        case 'value':
          return this.value
        case 'true':
          return true
        case 'false':
          return false
        case 'null':
          return null
        case 'undefined':
          return undefined
        default:
          // 只允许模板变量 value；其它标识符一律拒绝（杜绝 window/process/globalThis 之类入口）
          throw new Error(`unknown identifier: ${token.text}`)
      }
    }
    if (token.text === '(') {
      const inner = this.ternary()
      this.expectOp(')')
      return inner
    }
    throw new Error('unexpected token: ' + token.text)
  }
}

function safeEval(expression: string, value: any): any {
  try {
    const source = String(expression ?? '').trim()
    if (!source || source.length > 500) return value
    return new ExpressionParser(tokenizeExpression(source), value).parse()
  } catch {
    return value
  }
}

/** 人民币金额大写（与后端 FormatEngineImpl#rmbUpper 同口径） */
export function rmbUpper(value: any): string {
  if (value === null || value === undefined || value === '') return ''
  const DIGITS = ['零', '壹', '贰', '叁', '肆', '伍', '陆', '柒', '捌', '玖']
  const SUB = ['', '拾', '佰', '仟']
  const SEC = ['', '万', '亿', '万亿']

  const raw = String(value).trim().replace(/,/g, '')
  if (!/^-?\d+(\.\d+)?$/.test(raw)) return String(value)
  const negative = raw.startsWith('-')
  const unsigned = negative ? raw.slice(1) : raw
  const parts = unsigned.split('.')
  const intPart = parts[0].replace(/^0+(?=\d)/, '')
  const decimal = (parts[1] || '').padEnd(2, '0').slice(0, 2)
  const jiao = Number(decimal[0])
  const fen = Number(decimal[1])

  if (intPart.length > 15) {
    return (negative ? '-' : '') + unsigned + '元'
  }

  const intToUpper = (digits: string): string => {
    const len = digits.length
    let out = ''
    let zeroPending = false
    for (let i = 0; i < len; i++) {
      const d = Number(digits[i])
      const pos = len - 1 - i
      if (d === 0) {
        if (out) zeroPending = true
        continue
      }
      if (zeroPending) {
        out += DIGITS[0]
        zeroPending = false
      }
      out += DIGITS[d] + SUB[pos % 4] + SEC[Math.floor(pos / 4)]
    }
    return out || DIGITS[0]
  }

  let result = ''
  const yuan = intPart === '' ? 0 : Number(intPart)
  if (negative) result += '负'
  if (yuan === 0 && jiao === 0 && fen === 0) return result + '零元整'
  if (yuan > 0) result += intToUpper(intPart) + '元'
  if (jiao === 0 && fen === 0) {
    result += '整'
  } else if (jiao > 0 && fen === 0) {
    result += DIGITS[jiao] + '角整'
  } else if (jiao === 0) {
    if (yuan > 0) result += '零'
    result += DIGITS[fen] + '分'
  } else {
    result += DIGITS[jiao] + '角' + DIGITS[fen] + '分'
  }
  return result
}

/** 日期格式化，兼容 LocalDate / LocalDateTime 的序列化形式 */
function formatDateValue(value: any, pattern = 'yyyy-MM-dd'): string {
  if (value === null || value === undefined) return ''
  const raw = String(value)
  const m = /^(\d{4})-(\d{2})-(\d{2})(?:[T ](\d{2}):(\d{2})(?::(\d{2}))?)?/.exec(raw)
  if (!m) return raw
  const [, y, mo, d, hh = '00', mi = '00', ss = '00'] = m
  const pad = (n: string) => String(n).padStart(2, '0')
  const tokens: Record<string, string> = {
    yyyy: y,
    MM: mo,
    dd: d,
    HH: hh,
    mm: mi,
    ss
  }
  // 只替换后端常用 token，避免误伤普通文本
  return pattern.replace(/yyyy|MM|dd|HH|mm|ss/g, token => tokens[token] ?? token)
}

/** 格式化字段值（与后端 FormatEngineImpl#format 对齐） */
export function formatFieldValue(value: any, formatConfig?: FormatConfig): string {
  if (!formatConfig || Object.keys(formatConfig).length === 0) {
    return value !== null && value !== undefined ? String(value) : ''
  }

  switch (formatConfig.type || 'none') {
    case 'expression': {
      const expr = formatConfig.expression
      if (!expr || expr.trim() === '') {
        return value !== null && value !== undefined ? String(value) : ''
      }
      const result = safeEval(expr, value)
      return result !== null && result !== undefined ? String(result) : ''
    }
    case 'date':
      return formatDateValue(value, formatConfig.pattern || 'yyyy-MM-dd')
    case 'number': {
      if (value === null || value === undefined) return '0'
      const num = Number(value)
      if (!isFinite(num)) return String(value)
      const decimals = formatConfig.decimals ?? 2
      const thousands = formatConfig.thousands ?? true
      if (!thousands) return num.toFixed(decimals)
      return formatNumberFixed(num, decimals)
    }
    case 'enum': {
      const mapping = formatConfig.mapping
      if (mapping && value !== null && value !== undefined && mapping[String(value)] !== undefined) {
        return mapping[String(value)]
      }
      return value !== null && value !== undefined ? String(value) : ''
    }
    case 'rmbUpper':
      return rmbUpper(value)
    default:
      return value !== null && value !== undefined ? String(value) : ''
  }
}

// ══════════════════════════════════════════════════════════════════════
// 条码 / 二维码
// ══════════════════════════════════════════════════════════════════════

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

/** 编码为 SVG；值为空或不符合该码制校验规则时返回 null，由调用方降级。 */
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
  const width = /width="([\d.]+)(?:mm|px)?"/.exec(head[0])?.[1]
  const height = /height="([\d.]+)(?:mm|px)?"/.exec(head[0])?.[1]
  if (!width || !height) return svg
  return svg.replace(head[0], head[0].replace(/<svg/i, `<svg viewBox="0 0 ${width} ${height}"`))
}

/** 给 SVG 根节点补展示尺寸（流式区没有组件 w/h 可依赖）。 */
function styleSvg(svg: string, style: string): string {
  const head = svg.match(/<svg[^>]*>/i)
  if (!head) return svg
  const tag = head[0]
  const next = /style="/i.test(tag)
    ? tag.replace(/style="([^"]*)"/i, (_match, css) => `style="${css};${style}"`)
    : tag.replace(/<svg/i, `<svg style="${style}"`)
  return svg.replace(tag, next)
}

/** 编码失败时的占位展示，保证整页单据仍可打印（仅异常兜底）。 */
function codePlaceholder(label: string, value: string, styleStr: string, fontSize: number): string {
  return `<div style="${styleStr}border:1px dashed #999;background:#f5f5f5;padding:4px;text-align:center;font-size:${fontSize}px;color:#666;">`
    + `<div>${escapeHtml(label)}</div>`
    + `<div style="word-break:break-all;">${escapeHtml(value)}</div>`
    + '</div>'
}

function renderBarcodeHtml(value: string, format: string | undefined, styleStr: string, label = '[条码]'): string {
  const svg = encodeCode(value, format, { scale: 2, height: 10 })
  if (svg) {
    return `<div class="tpl-code" style="${styleStr}">${svg}</div>`
  }
  return codePlaceholder(label, value, styleStr, 10)
}

function renderQrcodeHtml(value: string, styleStr: string, label = '[二维码]'): string {
  const svg = encodeCode(value, 'QRCODE', { scale: 3 })
  if (svg) {
    return `<div class="tpl-code" style="${styleStr}">${svg}</div>`
  }
  return codePlaceholder(label, value, styleStr, 10)
}

// ══════════════════════════════════════════════════════════════════════
// 价格隐藏
// ══════════════════════════════════════════════════════════════════════

const PRICE_PATTERN = /(price|amount|money|单价|金额)/i

type PriceMode = 'NONE' | 'HIDE' | 'MASK'

interface PriceMask {
  mode: PriceMode
  matches(field?: string, header?: string): boolean
  replacement(): string
}

function priceMaskOf(template: TemplateJson): PriceMask {
  let mode: PriceMode = 'NONE'
  const visibility = String(template.priceVisibility || '').trim().toUpperCase()
  if (visibility === 'MASK') mode = 'MASK'
  else if (visibility === 'HIDE') mode = 'HIDE'
  else if (template.hidePrices === true || String(template.hidePrices).toLowerCase() === 'true') mode = 'HIDE'

  return {
    mode,
    matches(field?: string, header?: string): boolean {
      if (mode === 'NONE') return false
      if (field && PRICE_PATTERN.test(field)) return true
      return !!header && PRICE_PATTERN.test(header)
    },
    replacement(): string {
      return mode === 'MASK' ? '***' : ''
    }
  }
}

// ══════════════════════════════════════════════════════════════════════
// 水印 / 公章
// ══════════════════════════════════════════════════════════════════════

/** 图片地址白名单：http/https、data:image、站内相对路径。 */
function sanitizeImageUrl(raw: any): string {
  const url = str(raw).trim()
  if (!url) return ''
  const lower = url.toLowerCase()
  const allowed = lower.startsWith('http://') || lower.startsWith('https://')
    || lower.startsWith('data:image/') || url.startsWith('/')
  if (!allowed) return ''
  return url.replace(/["'<>`\s]/g, '')
}

function safeColor(raw: any): string {
  const color = str(raw).trim()
  if (/^#[0-9a-fA-F]{3,8}$/.test(color)) return color
  if (/^rgba?\([0-9.,%\s]+\)$/.test(color)) return color
  if (/^[a-zA-Z]{2,20}$/.test(color)) return color
  return '#999'
}

/** 叠加层 HTML：没有配置时返回空串。 */
function buildOverlays(template: TemplateJson): string {
  let html = ''
  if (template.watermark && typeof template.watermark === 'object') {
    html += buildWatermark(template.watermark)
  }
  if (template.stamp && typeof template.stamp === 'object') {
    html += buildStamp(template.stamp)
  }
  return html
}

function buildWatermark(cfg: WatermarkConfig): string {
  const text = str(cfg.text)
  const image = sanitizeImageUrl(cfg.image)
  if (!text && !image) return ''
  const opacity = clamp(numOf(cfg.opacity, 0.08), 0, 1)
  const angle = clamp(numOf(cfg.angle, -30), -180, 180)
  const fontSize = clamp(numOf(cfg.fontSize, 40), 6, 300)
  const color = safeColor(cfg.color || '#999')
  const repeat = cfg.repeat !== false

  let html = '<div class="print-watermark-layer" aria-hidden="true" style="position:absolute;'
    + 'left:0;top:0;width:100%;height:100%;pointer-events:none;overflow:hidden;z-index:9998;">'

  if (image) {
    html += `<div style="position:absolute;left:0;top:0;width:100%;height:100%;opacity:${fmt(opacity)};`
      + `background-image:url('${escapeHtml(image)}');background-repeat:${repeat ? 'repeat' : 'no-repeat'};`
      + `background-position:center;background-size:${repeat ? 'auto' : 'contain'};"></div>`
  }

  if (text) {
    const cols = repeat ? 3 : 1
    const rows = repeat ? 5 : 1
    for (let r = 0; r < rows; r++) {
      for (let c = 0; c < cols; c++) {
        const cx = (c + 0.5) * 100 / cols
        const cy = (r + 0.5) * 100 / rows
        html += '<div class="print-watermark-text" style="position:absolute;'
          + `left:${fmt(cx)}%;top:${fmt(cy)}%;`
          + `transform:translate(-50%,-50%) rotate(${fmt(angle)}deg);font-size:${fmt(fontSize)}px;`
          + `color:${color};opacity:${fmt(opacity)};white-space:nowrap;`
          + `font-family:'SimHei','Microsoft YaHei',sans-serif;">${escapeHtml(text)}</div>`
      }
    }
  }

  return html + '</div>'
}

function buildStamp(cfg: StampConfig): string {
  const src = sanitizeImageUrl(cfg.src)
  if (!src) return ''
  const x = numOf(cfg.x, 0)
  const y = numOf(cfg.y, 0)
  const w = clamp(numOf(cfg.w, 40), 1, 500)
  const h = clamp(numOf(cfg.h, 40), 1, 500)
  const opacity = clamp(numOf(cfg.opacity, 1), 0, 1)
  return '<img class="print-stamp" alt="" src="' + escapeHtml(src) + '" style="position:absolute;'
    + `left:${fmt(x)}mm;top:${fmt(y)}mm;width:${fmt(w)}mm;height:${fmt(h)}mm;opacity:${fmt(opacity)};`
    + 'pointer-events:none;z-index:9999;">'
}

// ══════════════════════════════════════════════════════════════════════
// 样式
// ══════════════════════════════════════════════════════════════════════

/** 自由布局组件样式（position:absolute + mm） */
function buildStyle(style: ComponentStyle | undefined, x: number, y: number, w: number, h: number): string {
  const parts: string[] = [
    'position:absolute;',
    `left:${fmt(x)}mm;`,
    `top:${fmt(y)}mm;`,
    `width:${fmt(w)}mm;`,
    `min-height:${fmt(h)}mm;`
  ]
  if (style) {
    if (style.fontSize !== undefined) parts.push(`font-size:${style.fontSize}px;`)
    if (style.fontWeight) parts.push(`font-weight:${style.fontWeight};`)
    if (style.fontFamily) parts.push(`font-family:${style.fontFamily};`)
    if (style.color) parts.push(`color:${style.color};`)
    if (style.backgroundColor) parts.push(`background-color:${style.backgroundColor};`)
    if (style.textAlign) parts.push(`text-align:${style.textAlign};`)
    if (style.border) parts.push(`border:${style.border};`)
    if (style.padding) parts.push(`padding:${style.padding};`)
    if (style.fontStyle) parts.push(`font-style:${style.fontStyle};`)
    if (style.textDecoration) parts.push(`text-decoration:${style.textDecoration};`)
  }
  return parts.join('')
}

/** 流式区块只认这几个 style key（避免模板塞任意 CSS） */
function styleCss(style: ComponentStyle | undefined): string {
  if (!style) return ''
  const parts: string[] = []
  if (style.fontSize !== undefined) parts.push(`font-size:${style.fontSize}px;`)
  if (style.fontWeight) parts.push(`font-weight:${style.fontWeight};`)
  if (style.fontFamily) parts.push(`font-family:${style.fontFamily};`)
  if (style.color) parts.push(`color:${style.color};`)
  if (style.backgroundColor) parts.push(`background-color:${style.backgroundColor};`)
  if (style.textAlign) parts.push(`text-align:${style.textAlign};`)
  if (style.border) parts.push(`border:${style.border};`)
  if (style.padding) parts.push(`padding:${style.padding};`)
  if (style.fontStyle) parts.push(`font-style:${style.fontStyle};`)
  if (style.lineHeight !== undefined) parts.push(`line-height:${style.lineHeight};`)
  return parts.join('')
}

// ══════════════════════════════════════════════════════════════════════
// 渲染入口
// ══════════════════════════════════════════════════════════════════════

/**
 * 渲染模板为完整 HTML 文档。
 * copies 非空时按联次重复渲染，每联注入 copyName/copyLabel 并强制分页。
 */
export function renderTemplateToHtml(
  templateJson: TemplateJson,
  dataJson: Record<string, any>
): string {
  const template = templateJson || {}
  const data = dataJson || {}
  const copies = Array.isArray(template.copies)
    ? template.copies.filter(c => c && (str(c.name) || str(c.label)))
    : []

  if (copies.length === 0) {
    return renderSingleDocument(template, data)
  }

  const documents: string[] = []
  for (let index = 0; index < copies.length; index++) {
    const copy = copies[index]
    const label = str(copy.label) || str(copy.name)
    let name = str(copy.name) || label
    if (!name) name = `第${index + 1}联`
    const copyLabel = label || name
    documents.push(renderSingleDocument(template, {
      ...data,
      copyName: name,
      copyLabel
    }))
  }
  return combineDocuments(documents)
}

/** 合并多份完整文档：保留首份 head/body 骨架，其余只取 body 内容。 */
function combineDocuments(documents: string[]): string {
  if (documents.length === 1) return documents[0]

  const bodies: string[] = []
  let prefix: string | null = null
  for (const document of documents) {
    const matcher = /^([\s\S]*?<body[^>]*>)([\s\S]*)<\/body>[\s\S]*$/i.exec(document)
    if (!matcher) {
      // 渲染结果不是完整文档，退化为顺序拼接
      return documents.join('<div style="page-break-after:always;"></div>')
    }
    if (prefix === null) prefix = matcher[1]
    bodies.push(matcher[2])
  }

  let html = prefix || ''
  for (let index = 0; index < bodies.length; index++) {
    html += '<div class="print-copy" style="'
    if (index < bodies.length - 1) html += 'page-break-after:always;'
    html += '">' + bodies[index] + '</div>'
  }
  return html + '</body></html>'
}

/** 单联渲染：有 sections 且非 freeLayout 走分区流式，否则走自由布局。 */
function renderSingleDocument(template: TemplateJson, data: Record<string, any>): string {
  const overlays = buildOverlays(template)
  const priceMask = priceMaskOf(template)

  if (template.freeLayout === true || !template.sections) {
    return renderFreeLayout(template, data, overlays, priceMask)
  }
  return renderSections(template, data, overlays, priceMask)
}

// ══════════════════════════════════════════════════════════════════════
// v1：自由布局
// ══════════════════════════════════════════════════════════════════════

function pageCssSize(paperSize: string, paperWidth?: number, paperHeight?: number): string {
  if (paperSize === 'CUSTOM' && paperWidth && paperHeight) {
    return `${fmt(paperWidth)}mm ${fmt(paperHeight)}mm`
  }
  return (paperSize || 'A4').replace(/"/g, '')
}

function renderFreeLayout(
  template: TemplateJson,
  data: Record<string, any>,
  overlays: string,
  priceMask: PriceMask
): string {
  const paperSize = str(template.paperSize, 'A4')
  const marginTop = numOf(template.marginTop, 10)
  const marginBottom = numOf(template.marginBottom, 10)
  const marginLeft = numOf(template.marginLeft, 10)
  const marginRight = numOf(template.marginRight, 10)
  const offsetX = numOf(template.offsetX, 0)
  const offsetY = numOf(template.offsetY, 0)
  const components = Array.isArray(template.components) ? template.components : []

  let html = '<!DOCTYPE html><html><head>'
  html += '<meta charset="utf-8">'
  html += '<style>'
  // 与后端 pageCssSize 对齐：按模板纸型排版，避免打印时被驱动缩放导致套打错位
  html += `@page{size:${pageCssSize(paperSize, template.paperWidth, template.paperHeight)};margin:0;}`
  html += '*{margin:0;padding:0;box-sizing:border-box;}'
  html += 'body{font-family:"SimSun","Microsoft YaHei",sans-serif;font-size:12px;color:#333;}'
  html += 'table{border-collapse:collapse;width:100%;}'
  html += 'td,th{border:1px solid #ccc;padding:4px 6px;text-align:left;}'
  html += 'thead{display:table-header-group;}'
  html += 'tr{page-break-inside:avoid;}'
  html += '.tpl-code svg{width:100%;height:100%;}'
  html += '</style></head><body>'

  if (paperSize === 'CUSTOM' && template.paperWidth && template.paperHeight) {
    html += `<div style="width:${fmt(template.paperWidth)}mm;height:${fmt(template.paperHeight)}mm;`
  } else {
    html += '<div style="width:190mm;min-height:277mm;'
  }
  html += `padding:${fmt(marginTop)}mm ${fmt(marginRight)}mm ${fmt(marginBottom)}mm ${fmt(marginLeft)}mm;position:relative;`
  if (offsetX !== 0 || offsetY !== 0) {
    html += `left:${fmt(offsetX)}mm;top:${fmt(offsetY)}mm;`
  }
  html += '">'

  for (const comp of components) {
    html += renderComponent(comp, data, priceMask)
  }

  html += overlays
  html += '</div></body></html>'
  return html
}

function renderComponent(comp: TemplateComponent, data: Record<string, any>, priceMask: PriceMask): string {
  const type = comp.type || 'label'
  const styleStr = buildStyle(comp.style, numOf(comp.x, 0), numOf(comp.y, 0), numOf(comp.w, 100), numOf(comp.h, 20))

  switch (type) {
    case 'label':
      return `<div style="${styleStr}">${escapeHtml(comp.content || '')}</div>`

    case 'field': {
      const rawValue = comp.field ? data[comp.field] : undefined
      const displayValue = comp.formatConfig && Object.keys(comp.formatConfig).length
        ? formatFieldValue(rawValue, comp.formatConfig)
        : (rawValue !== null && rawValue !== undefined ? String(rawValue) : '')
      return `<div style="${styleStr}">${escapeHtml(displayValue)}</div>`
    }

    case 'table': {
      const rows: Record<string, any>[] = comp.field && Array.isArray(data[comp.field])
        ? data[comp.field]
        : []
      const columns = Array.isArray(comp.columns) ? comp.columns : []
      if (columns.length === 0) {
        return `<div style="${styleStr}">表格（未配置列）</div>`
      }
      let table = `<table style="${styleStr}"><thead><tr>`
      for (const col of columns) {
        const width = str(col.width)
        table += `<th${width ? ` style="width:${escapeHtml(width)}"` : ''}>${escapeHtml(col.header || '')}</th>`
      }
      table += '</tr></thead><tbody>'
      for (const row of rows) {
        table += '<tr>'
        for (const col of columns) {
          const field = str(col.field)
          let display = field && row[field] !== null && row[field] !== undefined ? String(row[field]) : ''
          // 价格隐藏只替换明细单元格，列定义/合计逻辑不动
          if (priceMask.matches(field, str(col.header))) {
            display = priceMask.replacement()
          }
          table += `<td>${escapeHtml(display)}</td>`
        }
        table += '</tr>'
      }
      table += '</tbody></table>'
      return table
    }

    case 'barcode': {
      const value = comp.field && data[comp.field] !== null && data[comp.field] !== undefined
        ? String(data[comp.field])
        : ''
      return renderBarcodeHtml(value, comp.barcodeFormat, styleStr)
    }

    case 'qrcode': {
      const value = comp.field && data[comp.field] !== null && data[comp.field] !== undefined
        ? String(data[comp.field])
        : ''
      return renderQrcodeHtml(value, styleStr)
    }

    case 'image': {
      const src = str(comp.src)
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

// ══════════════════════════════════════════════════════════════════════
// v2：分区流式
// ══════════════════════════════════════════════════════════════════════

function paperMm(paperSize: string): [number, number] {
  switch ((paperSize || '').toUpperCase()) {
    case 'A3': return [297, 420]
    case 'A5': return [148, 210]
    case 'A6': return [105, 148]
    case 'B5': return [176, 250]
    case 'LETTER': return [216, 279]
    case 'A4':
    default: return [210, 297]
  }
}

function renderSections(
  template: TemplateJson,
  data: Record<string, any>,
  overlays: string,
  priceMask: PriceMask
): string {
  const sections: SectionsConfig = template.sections || {}
  const paperSize = str(template.paperSize, 'A4')
  const [defaultW, defaultH] = paperMm(paperSize)
  const pageW = numOf(template.pageWidth, defaultW)
  const pageH = numOf(template.pageHeight, defaultH)
  const margin = template.margin
  const mt = margin ? numOf(margin.top, 10) : numOf(template.marginTop, 10)
  const mr = margin ? numOf(margin.right, 10) : numOf(template.marginRight, 10)
  const mb = margin ? numOf(margin.bottom, 10) : numOf(template.marginBottom, 10)
  const ml = margin ? numOf(margin.left, 10) : numOf(template.marginLeft, 10)

  const headerCfg = sections.pageHeader
  const docCfg = sections.docHeader
  const itemsCfg = sections.items
  const summaryCfg = sections.summary
  const footerCfg = sections.pageFooter

  // ── 明细数据 ──
  let allRows: Record<string, any>[] = []
  if (itemsCfg) {
    const itemsField = str(itemsCfg.field, 'items')
    const raw = data[itemsField]
    if (Array.isArray(raw)) {
      allRows = raw.filter(row => row && typeof row === 'object')
    }
  }
  const emptyWhenNoData = itemsCfg === undefined || itemsCfg.emptyWhenNoData !== false
  const renderTable = !!itemsCfg && Object.keys(itemsCfg).length > 0
    && (allRows.length > 0 || !emptyWhenNoData)

  // ── 每页行数：>0 用模板给的（套打），<=0 按纸高自动估算 ──
  let rowsPerPage = itemsCfg ? intOf(itemsCfg.rowsPerPage, 0) : 0
  if (rowsPerPage <= 0) {
    const usable = pageH - mt - mb
    const rowH = itemsCfg ? numOf(itemsCfg.rowHeight, 8) : 8
    const occupied = flowHeight(headerCfg) + gridHeight(docCfg) + flowHeight(footerCfg)
      + gridHeight(summaryCfg) + 8 /* 表头 */
    const auto = Math.floor((usable - occupied) / Math.max(4, rowH))
    rowsPerPage = Math.max(1, Math.min(auto, 200))
  }
  const fillBlank = !!itemsCfg && itemsCfg.fillBlankRows === true

  const pages = applyRowPaging(allRows, rowsPerPage, fillBlank)
  const totalPages = pages.length

  const headerRepeat = !headerCfg || headerCfg.repeat !== false
  const footerRepeat = !footerCfg || footerCfg.repeat !== false

  let html = '<!DOCTYPE html><html><head><meta charset="utf-8"><style>'
  html += `@page{size:${fmt(pageW)}mm ${fmt(pageH)}mm;margin:0;}`
  html += '*{margin:0;padding:0;box-sizing:border-box;}'
  html += 'body{font-family:"SimSun","宋体","Microsoft YaHei",sans-serif;font-size:12px;color:#000;background:#fff;}'
  html += '.print-page{background:#fff;font-size:12px;}'
  html += 'table{border-collapse:collapse;}'
  html += 'td,th{font-size:12px;vertical-align:middle;word-break:break-all;}'
  html += 'thead{display:table-header-group;}'
  html += '.tpl-code svg{width:100%;height:100%;}'
  html += '</style></head><body>'

  for (let p = 0; p < totalPages; p++) {
    const first = p === 0
    const last = p === totalPages - 1
    html += `<div class="print-page" style="width:${fmt(pageW)}mm;height:${fmt(pageH)}mm;`
    html += `padding:${fmt(mt)}mm ${fmt(mr)}mm ${fmt(mb)}mm ${fmt(ml)}mm;position:relative;overflow:hidden;`
    if (!last) html += 'page-break-after:always;'
    html += '">'

    if (headerCfg && Object.keys(headerCfg).length > 0 && (first || headerRepeat)) {
      html += '<div style="position:relative;'
      if (headerCfg.height !== undefined) html += `height:${fmt(numOf(headerCfg.height, 0))}mm;overflow:hidden;`
      html += '">' + renderFlowSection(headerCfg, data, p + 1, totalPages) + '</div>'
    }
    if (docCfg && Object.keys(docCfg).length > 0 && first) {
      html += renderFieldGrid(docCfg, data)
    }
    if (renderTable && itemsCfg) {
      html += renderItemsTable(itemsCfg, resolveColumns(itemsCfg, data), pages[p], allRows, last, priceMask)
    }
    if (summaryCfg && Object.keys(summaryCfg).length > 0 && last) {
      html += renderFieldGrid(summaryCfg, data)
    }
    if (footerCfg && Object.keys(footerCfg).length > 0 && (first || footerRepeat)) {
      html += renderPageFooter(footerCfg, data, p + 1, totalPages)
    }
    // 水印/公章逐页叠加：每页是独立的固定纸高容器，绝对定位不会跨页漂移
    html += overlays
    html += '</div>'
  }

  return html + '</body></html>'
}

/** 单据头 / 合计区：字段按栅格自动排布 */
function renderFieldGrid(cfg: FieldGridSection, data: Record<string, any>): string {
  const items = Array.isArray(cfg.items) ? cfg.items : []
  if (items.length === 0) return ''
  const columns = Math.max(1, intOf(cfg.columns, 12))
  const labelSpan = Math.max(1, intOf(cfg.labelSpan, 1))
  const border = cfg.border !== false
  const bd = border ? 'border:1px solid #333;' : ''
  const base = bd + 'padding:3px 5px;'

  let html = `<table style="width:100%;table-layout:fixed;border-collapse:collapse;${bd}">`
  for (const rowItems of layoutGrid(items, columns)) {
    const used = rowItems.reduce((sum, it) => sum + Math.max(1, intOf(it.span, 1)), 0)
    html += '<tr>'
    for (const it of rowItems) {
      const span = Math.max(1, intOf(it.span, 1))
      const type = str(it.type, 'field')
      const extra = styleCss(it.style)
      if (type === 'label') {
        html += `<td colspan="${span}" style="${base}${extra}">${escapeHtml(str(it.content))}</td>`
        continue
      }
      const ls = Math.min(labelSpan, Math.max(1, span - 1))
      let vs = Math.max(1, span - ls)
      const label = str(it.label)
      if (label) {
        html += `<td colspan="${ls}" style="${base}text-align:right;white-space:nowrap;color:#333;">${escapeHtml(label)}</td>`
      } else {
        vs += ls
      }
      const value = cellValue(it, data)
      html += `<td colspan="${vs}" style="${base}${extra}">${value ? escapeHtml(value) : '&nbsp;'}</td>`
    }
    const filler = columns - used
    if (filler > 0) {
      html += `<td colspan="${filler}" style="${bd}">&nbsp;</td>`
    }
    html += '</tr>'
  }
  return html + '</table>'
}

/** 明细列：模板定列，或 columnsFrom 从数据取列（取不到回落模板） */
function resolveColumns(cfg: ItemsSection, data: Record<string, any>): Array<Record<string, any>> {
  const fromKey = str(cfg.columnsFrom)
  if (fromKey && data) {
    const raw = data[fromKey]
    if (Array.isArray(raw)) {
      const resolved: Array<Record<string, any>> = []
      for (const element of raw) {
        if (!element || typeof element !== 'object') continue
        const source = element as Record<string, any>
        const field = source.field !== undefined ? source.field : source.key
        if (field === null || field === undefined || String(field) === '') continue
        const header = source.header !== undefined ? source.header : source.title
        const column: Record<string, any> = {
          field: String(field),
          header: header === null || header === undefined ? String(field) : String(header)
        }
        for (const key of ['width', 'align', 'digits', 'agg']) {
          if (source[key] === undefined || source[key] === null) continue
          column[key] = key === 'width' ? withPx(source[key]) : source[key]
        }
        resolved.push(column)
      }
      if (resolved.length > 0) return resolved
    }
  }
  return Array.isArray(cfg.columns) ? cfg.columns : []
}

/** 宽度没带单位时补 px */
function withPx(width: any): string {
  if (typeof width === 'number') return `${fmt(width)}px`
  const text = String(width).trim()
  if (!text) return text
  return /^-?\d+(\.\d+)?$/.test(text) ? text + 'px' : text
}

/** 明细表：thead 每页重印 + tbody 本页行 + tfoot 末页合计 */
function renderItemsTable(
  cfg: ItemsSection,
  columns: Array<Record<string, any>>,
  rows: Record<string, any>[],
  allRows: Record<string, any>[],
  showTotal: boolean,
  priceMask: PriceMask
): string {
  if (columns.length === 0) return ''
  const border = cfg.border !== false
  const bd = border ? 'border:1px solid #333;' : ''
  const alignOf = (col: Record<string, any>) => {
    const a = str(col.align, 'left')
    return a === 'center' || a === 'right' ? a : 'left'
  }

  let html = `<table style="width:100%;table-layout:fixed;border-collapse:collapse;${bd}">`
  html += '<colgroup>'
  for (const col of columns) {
    const width = str(col.width)
    html += '<col'
    if (width && width.toLowerCase() !== 'auto') html += ` style="width:${escapeHtml(width)}"`
    html += '>'
  }
  html += '</colgroup>'

  const repeatHeader = cfg.repeatHeader !== false
  if (repeatHeader) {
    html += '<thead><tr>'
    for (const col of columns) {
      html += `<th style="${bd}padding:4px 5px;font-weight:bold;background:#f2f2f2;`
        + `text-align:${alignOf(col)};white-space:nowrap;">${escapeHtml(str(col.header))}</th>`
    }
    html += '</tr></thead>'
  }

  html += '<tbody>'
  for (const row of rows) {
    const blank = row.__blank === true
    html += '<tr>'
    for (const col of columns) {
      const field = str(col.field)
      let value = blank ? '' : cellValue(col, row)
      // 只遮明细单元格；tfoot 合计走 allRows 原值，不受影响
      if (!blank && priceMask.matches(field, str(col.header))) {
        value = priceMask.replacement()
      }
      html += `<td style="${bd}padding:3px 5px;text-align:${alignOf(col)};">`
        + `${value ? escapeHtml(value) : '&nbsp;'}</td>`
    }
    html += '</tr>'
  }
  html += '</tbody>'

  const hasAgg = columns.some(col => col.agg === 'sum')
  if (showTotal && (hasAgg || cfg.showTotal === true)) {
    const totalLabel = str(cfg.totalLabel, '合计')
    let labelPlaced = false
    html += '<tfoot style="page-break-inside:avoid;"><tr>'
    for (const col of columns) {
      let text: string
      if (col.agg === 'sum') {
        text = formatNumberFixed(sumOf(allRows, str(col.field)), intOf(col.digits, 2))
      } else if (!labelPlaced) {
        text = totalLabel
        labelPlaced = true
      } else {
        text = ''
      }
      html += `<td style="${bd}padding:4px 5px;font-weight:bold;text-align:${alignOf(col)};">`
        + `${escapeHtml(text)}</td>`
    }
    html += '</tr></tfoot>'
  }

  return html + '</table>'
}

/** 页眉 / 页脚：纵向流式排布（页码、签字栏都在这） */
function renderFlowSection(
  cfg: FlowSection,
  data: Record<string, any>,
  pageNo: number,
  totalPages: number
): string {
  const items = Array.isArray(cfg.items) ? cfg.items : []
  let html = ''
  for (const it of items) {
    const type = str(it.type, 'label')
    const css = styleCss(it.style)
    switch (type) {
      case 'pageNumber': {
        const pattern = str(it.format, '第{0}页 / 共{1}页')
        const text = pattern.replace('{0}', String(pageNo)).replace('{1}', String(totalPages))
        html += `<div style="text-align:center;${css}">${escapeHtml(text)}</div>`
        break
      }
      case 'field': {
        // 没给 label 时不打标签，结果集打印的标题就是「只用值」的用法
        const label = str(it.label)
        html += `<div style="${css}">`
        if (label) html += escapeHtml(label) + '：'
        html += escapeHtml(cellValue(it, data)) + '</div>'
        break
      }
      case 'barcode': {
        const raw = cellValue(it, data)
        const svg = encodeCode(raw, str(it.barcodeFormat, 'CODE128'), { scale: 2, height: 10 })
        html += `<div style="text-align:center;${css}">`
        html += svg ? styleSvg(svg, 'height:14mm;width:auto;max-width:100%;') : escapeHtml(raw)
        html += '</div>'
        break
      }
      case 'qrcode': {
        const raw = cellValue(it, data)
        const svg = encodeCode(raw, 'QR_CODE', { scale: 3 })
        html += `<div style="text-align:center;${css}">`
        html += svg ? styleSvg(svg, 'height:20mm;width:20mm;') : escapeHtml(raw)
        html += '</div>'
        break
      }
      case 'image': {
        const src = str(it.src)
        html += `<div style="text-align:center;${css}">`
        html += src ? `<img src="${escapeHtml(src)}" style="max-height:20mm;max-width:100%;">` : '[图片]'
        html += '</div>'
        break
      }
      default: {
        const content = str(it.content)
        if (!content) {
          html += '<div style="height:6mm;"></div>'
          break
        }
        html += `<div style="${css}">${escapeHtml(content)}</div>`
      }
    }
  }
  return html
}

/** 页脚默认吸在纸底（签字栏必须在固定位置），position=flow 时跟着内容走 */
function renderPageFooter(
  cfg: FlowSection,
  data: Record<string, any>,
  pageNo: number,
  totalPages: number
): string {
  const bottom = str(cfg.position, 'bottom').toLowerCase() !== 'flow'
  const css = bottom ? 'position:absolute;left:0;right:0;bottom:0;' : 'margin-top:6mm;'
  return `<div style="${css}">${renderFlowSection(cfg, data, pageNo, totalPages)}</div>`
}

/** 固定行数切页；fillBlankRows 时末页补空行（套打用） */
function applyRowPaging(
  rows: Record<string, any>[],
  rowsPerPage: number,
  fillBlankRows: boolean
): Record<string, any>[][] {
  const pages: Record<string, any>[][] = []
  if (rowsPerPage <= 0) {
    pages.push([...rows])
    return pages
  }
  if (rows.length === 0) {
    pages.push(fillBlankRows ? blankRows(rowsPerPage) : [])
    return pages
  }
  for (let i = 0; i < rows.length; i += rowsPerPage) {
    const chunk = rows.slice(i, Math.min(rows.length, i + rowsPerPage))
    if (fillBlankRows) {
      while (chunk.length < rowsPerPage) chunk.push({ __blank: true })
    }
    pages.push(chunk)
  }
  return pages
}

/** 按 span 把栅格元素折行 */
function layoutGrid(items: SectionItem[], columns: number): SectionItem[][] {
  const rows: SectionItem[][] = []
  let current: SectionItem[] = []
  let used = 0
  for (const item of items) {
    const span = Math.max(1, intOf(item.span, 1))
    if (used + span > columns && current.length > 0) {
      rows.push(current)
      current = []
      used = 0
    }
    current.push(item)
    used += span
  }
  if (current.length > 0) rows.push(current)
  return rows
}

/** 栅格区估算高度（mm）：行数 × 7mm + 边框 */
function gridHeight(cfg?: FieldGridSection): number {
  if (!cfg) return 0
  const items = Array.isArray(cfg.items) ? cfg.items : []
  if (items.length === 0) return 0
  const columns = Math.max(1, intOf(cfg.columns, 12))
  return layoutGrid(items, columns).length * 7 + 2
}

/** 页眉页脚估算高度（mm）：给了 height 就照用，否则按行数估 */
function flowHeight(cfg?: FlowSection): number {
  if (!cfg) return 0
  if (cfg.height !== undefined) return numOf(cfg.height, 0)
  const items = Array.isArray(cfg.items) ? cfg.items : []
  return items.length === 0 ? 0 : items.length * 7 + 2
}

function blankRows(n: number): Record<string, any>[] {
  return Array.from({ length: n }, () => ({ __blank: true }))
}

/** 取字段值并按 formatConfig / digits 格式化 */
function cellValue(item: { field?: string; formatConfig?: FormatConfig; digits?: number }, data: Record<string, any>): string {
  const field = str(item.field)
  const raw = field ? data[field] : undefined
  if (item.formatConfig && Object.keys(item.formatConfig).length > 0) {
    return formatFieldValue(raw, item.formatConfig)
  }
  if (item.digits !== undefined) {
    return formatNumberFixed(raw, intOf(item.digits, 0))
  }
  return raw !== null && raw !== undefined ? String(raw) : ''
}

/** 全量求和（合计行用，不能只算本页） */
function sumOf(rows: Record<string, any>[], field: string): number {
  let sum = 0
  for (const row of rows) {
    const v = row[field]
    if (v === null || v === undefined) continue
    const n = Number(v)
    if (isFinite(n)) sum += n
  }
  return sum
}
