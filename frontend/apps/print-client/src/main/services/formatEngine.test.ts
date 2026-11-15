/**
 * 渲染引擎契约测试
 *
 * 同一份 templateJson + dataJson，断言客户端产出的关键结构/文本与
 * 后端 FormatEngineImpl / DocumentPrintServiceImpl#renderCopies 的固定期望一致。
 * 这里不真正调用后端，期望值取自后端实现的输出口径。
 */
import { describe, it, expect } from 'vitest'
import { renderTemplateToHtml, formatFieldValue, rmbUpper, TemplateJson } from './formatEngine'

function count(html: string, needle: RegExp): number {
  return (html.match(needle) || []).length
}

describe('自由布局（v1 兼容）', () => {
  const template: TemplateJson = {
    paperSize: 'A4',
    offsetX: 2,
    offsetY: 1,
    components: [
      { type: 'label', x: 10, y: 10, w: 50, h: 8, content: '销售出库单' },
      {
        type: 'field', x: 10, y: 20, w: 50, h: 8, field: 'amount',
        formatConfig: { type: 'number', decimals: 2, thousands: true }
      },
      { type: 'field', x: 10, y: 30, w: 80, h: 8, field: 'customerName' }
    ]
  }

  it('保留绝对坐标、套打偏移与数值格式化', () => {
    const html = renderTemplateToHtml(template, { amount: 12345.6, customerName: '张三' })
    expect(html).toContain('position:absolute;left:10mm;top:10mm;width:50mm;')
    expect(html).toContain('left:2mm;top:1mm;')
    expect(html).toContain('销售出库单')
    expect(html).toContain('12,345.60')
    expect(html).toContain('张三')
    expect(html).toContain('@page{size:A4;margin:0;}')
  })
})

describe('分区流式（sections）', () => {
  const makeTemplate = (extra: Partial<TemplateJson> = {}): TemplateJson => ({
    paperSize: 'A4',
    margin: { top: 10, right: 8, bottom: 10, left: 8 },
    sections: {
      pageHeader: {
        items: [
          { type: 'label', content: '销售单' },
          { type: 'pageNumber', format: '第{0}页 / 共{1}页' }
        ]
      },
      docHeader: {
        columns: 12,
        items: [
          { label: '客户', field: 'customerName', span: 6 },
          { label: '日期', field: 'orderDate', span: 6, formatConfig: { type: 'date' } }
        ]
      },
      items: {
        field: 'items',
        rowsPerPage: 2,
        repeatHeader: true,
        border: true,
        columns: [
          { field: 'productName', header: '商品', width: '50%' },
          { field: 'qty', header: '数量', align: 'right' },
          { field: 'price', header: '单价', align: 'right', digits: 2, agg: 'sum' }
        ]
      },
      summary: {
        items: [{ label: '合计', field: 'total', span: 6 }]
      },
      pageFooter: {
        items: [{ type: 'pageNumber' }]
      }
    },
    hidePrices: true,
    ...extra
  })

  const data = {
    customerName: '张三',
    orderDate: '2026-10-20T08:30:00',
    total: '150.00',
    items: [
      { productName: '商品A', qty: 1, price: 10 },
      { productName: '商品B', qty: 2, price: 20 },
      { productName: '商品C', qty: 3, price: 30 },
      { productName: '商品D', qty: 4, price: 40 },
      { productName: '商品E', qty: 5, price: 50 }
    ]
  }

  it('按 rowsPerPage 分页、页眉重复、单据头仅首页、合计仅末页', () => {
    const html = renderTemplateToHtml(makeTemplate(), data)

    expect(count(html, /class="print-page"/g)).toBe(3)
    // 3 页之间 2 个分页符
    expect(count(html, /page-break-after:always;/g)).toBe(2)
    // 页眉每页重印
    expect(count(html, /销售单/g)).toBe(3)
    expect(html).toContain('第1页 / 共3页')
    expect(html).toContain('第3页 / 共3页')
    // 单据头只在首页
    expect(count(html, /客户/g)).toBe(1)
    // 末页有两处合计：明细 tfoot 的默认「合计」+ summary 区的「合计」
    expect(count(html, /合计/g)).toBe(2)
    expect(html).toContain('<tfoot')
    // 日期格式化与后端一致（去掉 T 时间）
    expect(html).toContain('2026-10-20')
  })

  it('明细合计按全量数据算，且不受价格隐藏影响', () => {
    const html = renderTemplateToHtml(makeTemplate(), data)
    // 单价列被隐藏（HIDE），合计仍按原值 10+20+30+40+50 = 150.00
    expect(html).toContain('<td style="border:1px solid #333;padding:4px 5px;font-weight:bold;text-align:right;">150.00</td>')
    // 明细单元格不出现价格原值
    expect(html).not.toContain('>10.00<')
    expect(html).not.toContain('>20.00<')
    // 表头保留
    expect(html).toContain('单价')
  })

  it('priceVisibility=MASK 时明细价格替换为 ***', () => {
    const template = makeTemplate({ hidePrices: false, priceVisibility: 'MASK' })
    const html = renderTemplateToHtml(template, data)
    expect(count(html, /\*\*\*/g)).toBeGreaterThanOrEqual(5)
    expect(html).toContain('150.00')
  })

  it('fillBlankRows 时末页按 rowsPerPage 补齐空行', () => {
    const template = makeTemplate()
    template.sections!.items!.fillBlankRows = true
    const html = renderTemplateToHtml(template, {
      ...data,
      items: [{ productName: '商品A', qty: 1, price: 10 }]
    })
    // rowsPerPage=2，1 行数据 + 1 行空行
    const tbody = /<tbody>([\s\S]*?)<\/tbody>/.exec(html)?.[1] || ''
    expect(count(tbody, /<tr>/g)).toBe(2)
  })

  it('auto 分页时至少渲染一页（无明细也输出空表结构）', () => {
    const template = makeTemplate()
    template.sections!.items!.rowsPerPage = 0
    const html = renderTemplateToHtml(template, { ...data, items: [] })
    expect(count(html, /class="print-page"/g)).toBeGreaterThanOrEqual(1)
  })
})

describe('真条码 / 二维码', () => {
  it('barcode 与 qrcode 输出真实 SVG，而非占位符', () => {
    const template: TemplateJson = {
      components: [
        { type: 'barcode', x: 0, y: 0, w: 60, h: 20, field: 'code', barcodeFormat: 'CODE128' },
        { type: 'qrcode', x: 0, y: 20, w: 30, h: 30, field: 'url' }
      ]
    }
    const html = renderTemplateToHtml(template, { code: 'SO20261020001', url: 'https://example.com/t/1' })
    expect(count(html, /<svg/g)).toBeGreaterThanOrEqual(2)
    expect(html).not.toContain('[条码]')
    expect(html).not.toContain('[二维码]')
  })

  it('空值降级为占位符，保证整页仍可打印', () => {
    const template: TemplateJson = {
      components: [{ type: 'barcode', x: 0, y: 0, w: 60, h: 20, field: 'code' }]
    }
    const html = renderTemplateToHtml(template, {})
    expect(html).toContain('[条码]')
  })
})

describe('水印 / 公章', () => {
  it('按后端口径输出水印与公章层', () => {
    const template: TemplateJson = {
      components: [{ type: 'label', x: 0, y: 0, w: 10, h: 5, content: '正文' }],
      watermark: { text: '内部资料', repeat: true, opacity: 0.08, angle: -30 },
      stamp: { src: '/stamp.png', x: 120, y: 200, w: 40, h: 40 }
    }
    const html = renderTemplateToHtml(template, {})
    expect(html).toContain('print-watermark-layer')
    // repeat=true → 3 × 5 个文字节点
    expect(count(html, /print-watermark-text/g)).toBe(15)
    expect(html).toContain('内部资料')
    expect(html).toContain('print-stamp')
    expect(html).toContain('left:120mm;top:200mm;width:40mm;height:40mm;')
  })

  it('非法图片地址被忽略（javascript: 不进入 HTML）', () => {
    const template: TemplateJson = {
      components: [],
      watermark: { image: 'javascript:alert(1)', text: '' },
      stamp: { src: 'javascript:alert(1)' }
    }
    const html = renderTemplateToHtml(template, {})
    expect(html).not.toContain('print-stamp')
    expect(html).not.toContain('javascript:')
  })
})

describe('copies 多联', () => {
  it('每联注入 copyName/copyLabel，联间强制分页', () => {
    const template: TemplateJson = {
      copies: [
        { name: 'store', label: '门店联' },
        { name: 'customer', label: '客户联' }
      ],
      components: [
        { type: 'field', x: 0, y: 0, w: 40, h: 8, field: 'copyLabel' },
        { type: 'field', x: 0, y: 10, w: 40, h: 8, field: 'copyName' }
      ]
    }
    const html = renderTemplateToHtml(template, {})
    expect(count(html, /class="print-copy"/g)).toBe(2)
    expect(count(html, /page-break-after:always;/g)).toBe(1)
    expect(html).toContain('门店联')
    expect(html).toContain('store')
    expect(html).toContain('客户联')
    expect(html).toContain('customer')
  })

  it('缺 label 时回落 name，二者都缺时跳过该联', () => {
    const template: TemplateJson = {
      copies: [{ name: 'finance' }, {} as any],
      components: [{ type: 'field', x: 0, y: 0, w: 40, h: 8, field: 'copyLabel' }]
    }
    const html = renderTemplateToHtml(template, {})
    // 只剩一联时与后端 combineDocuments 一致：不额外包 print-copy
    expect(count(html, /class="print-copy"/g)).toBe(0)
    expect(html).toContain('finance')
  })
})

describe('字段格式化', () => {
  it('金额大写与后端一致', () => {
    expect(rmbUpper(1005)).toBe('壹仟零伍元整')
    expect(rmbUpper('1234.56')).toBe('壹仟贰佰叁拾肆元伍角陆分')
    expect(rmbUpper(0.05)).toBe('伍分')
    expect(rmbUpper('1234.50')).toBe('壹仟贰佰叁拾肆元伍角整')
    expect(rmbUpper(0)).toBe('零元整')
  })

  it('rmbUpper 通过 formatConfig 生效', () => {
    expect(formatFieldValue(1005, { type: 'rmbUpper' })).toBe('壹仟零伍元整')
    expect(formatFieldValue(1234.5, { type: 'number', decimals: 1, thousands: true })).toBe('1,234.5')
    expect(formatFieldValue('A', { type: 'enum', mapping: { A: '启用' } })).toBe('启用')
  })
})

describe('受限表达式求值', () => {
  const evalExpr = (expression: string, value: any) =>
    formatFieldValue(value, { type: 'expression', expression })

  it('支持模板需要的算术/拼接/三元', () => {
    expect(evalExpr('value + 1', 2)).toBe('3')
    expect(evalExpr("'¥' + value", 12.5)).toBe('¥12.5')
    expect(evalExpr('value > 0 ? value : 0', -3)).toBe('0')
    expect(evalExpr('value >= 10 && value <= 20', 15)).toBe('true')
    expect(evalExpr('(value + 1) * 2', 4)).toBe('10')
    expect(evalExpr("value === 'A' ? '甲' : '乙'", 'A')).toBe('甲')
  })

  it('拒绝代码执行与属性访问，回退为原值', () => {
    expect(evalExpr('process.exit(1)', 7)).toBe('7')
    expect(evalExpr('value.constructor.constructor("return process")()', 7)).toBe('7')
    expect(evalExpr('globalThis.process.env', 7)).toBe('7')
    expect(evalExpr('(() => 1)()', 7)).toBe('7')
  })
})
