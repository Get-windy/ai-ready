/**
 * 金额工具：前端只做展示与聚合，不承担记账计算。
 *
 * <p>为什么不能直接用 JS Number 求和：IEEE 754 双精度是二进制浮点，
 * 0.1 + 0.2 = 0.30000000000000004；多个两位小数累加会出现
 * 159270.59999999998 这类尾差。金额计算应使用十进制定点/整数分，
 * 而不是二进制浮点。</p>
 *
 * <p>本工具把金额解析为**整数分**再运算，最后按需要转回元；
 * 解析时按十进制字符串做四舍五入（HALF_UP，远离零），
 * 避免 1.005 这类二进制边界。后端仍以 DECIMAL/BigDecimal 为准，
 * 前端只在展示层使用本工具。</p>
 */

/**
 * 字段级权限的遮蔽码：后端「无查看权限」时下发，前端必须原样展示。
 * 它表示「你看不到」，不是 0、不是空、也不是脏数据，任何格式化都要先放行。
 */
export const MASKED_VALUE = '**'

/** 判断值是否为字段权限遮蔽码（"**"） */
export function isMaskedValue(value: unknown): boolean {
  return typeof value === 'string' && value.trim() === MASKED_VALUE
}

/**
 * 把元金额解析为整数分；空值/非法值按 0 处理。
 *
 * <p>注意：字段级权限遮蔽码 "**" 也会落到「非法值 → 0」。
 * 汇总/合计前必须先用 {@link isMaskedValue} 判断并跳过（或把合计显示为 "**"），
 * 否则会把「看不到的金额」算成 0。</p>
 */
export function toCents(value: unknown): number {
  if (value === null || value === undefined || value === '') return 0
  const s = String(value).trim()
  // 允许千分位与货币符号，避免后端/导出文件格式差异导致解析失败
  const normalized = s.replace(/[,，\s]/g, '').replace(/^[¥￥]/, '')
  const m = /^(-?)(\d+)(?:\.(\d+))?$/.exec(normalized)
  if (!m) {
    const n = Number(normalized)
    return Number.isFinite(n) ? Math.round(n * 100) : 0
  }
  const sign = m[1] === '-' ? -1 : 1
  const yuan = Number(m[2] || '0')
  const frac = (m[3] || '').padEnd(3, '0')
  // HALF_UP：第三位小数 >= 5 进 1 分（负数同样远离零）
  const cents = yuan * 100 + Number(frac.slice(0, 2)) + (Number(frac[2]) >= 5 ? 1 : 0)
  return sign * cents
}

/** 整数分 → 元（Number，仅用于展示/接口回传）。 */
export function fromCents(cents: number): number {
  return (Number(cents) || 0) / 100
}

/** 元金额四舍五入到 2 位（HALF_UP，远离零）。 */
export function roundMoney(value: unknown): number {
  return fromCents(toCents(value))
}

/** 多个元金额的安全求和：先转整数分再累加，避免浮点尾差。 */
export function sumMoney(values: unknown[]): number {
  let cents = 0
  for (const v of values) {
    cents += toCents(v)
  }
  return fromCents(cents)
}
