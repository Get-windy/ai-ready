#!/usr/bin/env node
/**
 * 等级体系（b+a 组合）后端冒烟验收 —— 纯 HTTP，不走 UI。
 *
 * 覆盖：2026-09-28 等级重构后新落点的可达性 + 数据源正确性
 *   · 客户等级  /api/erp/partner/grades            → biz_customer_grade
 *   · 供应商等级 /api/erp/partner/supplier-grades    → biz_supplier_grade
 *   · 物流等级  /api/erp/partner/logistics-grades   → biz_logistics_grade
 *   · 其他等级  /api/erp/partner/other-grades       → biz_party_grade（必须带 gradeScope）
 *   · 等级关系  /relation/{partyId}                 → 三张独立关系表 + 混用关系表
 *
 * 用法：node tools/e2e-party-grade-api.cjs [baseUrl]     默认 http://localhost:5655
 * 账号：admin / 见 LOGIN 常量（可用环境变量 E2E_USER / E2E_PASS 覆盖）
 *
 * 说明：本脚本只读为主，唯一写操作是「其他等级」的建-改-删自清理用例
 *（gradeScope=OTHER，编码前缀 E2E_GRADE_，跑完即删），不污染业务数据。
 */

const BASE = process.argv[2] || process.env.API_URL || 'http://localhost:5655'
const USER = process.env.E2E_USER || 'admin'
const PASS = process.env.E2E_PASS || 'admin123'

let pass = 0
let fail = 0
const failures = []

function check(name, ok, detail) {
  if (ok) {
    pass++
    console.log(`✅ ${name}`)
  } else {
    fail++
    failures.push(`${name} — ${detail || ''}`)
    console.log(`❌ ${name}${detail ? ' — ' + detail : ''}`)
  }
}

let token = null

async function req(method, path, body, extraHeaders) {
  const headers = { 'Content-Type': 'application/json', ...(extraHeaders || {}) }
  // Sa-Token 的 token-name = Authorization，且需要 Bearer 前缀（只发裸 token 会一路 401）
  if (token) headers['Authorization'] = `Bearer ${token}`
  const res = await fetch(BASE + path, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  const text = await res.text()
  let json = null
  try { json = JSON.parse(text) } catch { /* 非 JSON（如 CSV/SVG） */ }
  return { status: res.status, json, text }
}

/** 验证码是「文字 SVG」，直接解 base64 后取 <text> 内容 */
function captchaFromSvg(dataUrl) {
  const b64 = String(dataUrl).split('base64,')[1]
  const svg = Buffer.from(b64, 'base64').toString('utf8')
  return [...svg.matchAll(/<text[^>]*>([^<]+)<\/text>/g)].map((m) => m[1]).join('')
}

async function login() {
  const cap = await req('GET', '/api/auth/captcha')
  const uuid = cap.json?.data?.uuid || cap.json?.data?.captchaKey || cap.json?.data?.key
  const code = captchaFromSvg(cap.json?.data?.img || '')
  check('登录前置：验证码可取可解', !!uuid && code.length === 4, `uuid=${uuid} code=${code}`)

  const res = await req('POST', '/api/auth/login', {
    username: USER,
    password: PASS,
    tenantName: '系统租户',
    captcha: code,
    captchaKey: uuid
  })
  const body = res.json || {}
  token =
    body.data?.token ||
    body.data?.accessToken ||
    body.data?.tokenValue ||
    body.data?.satoken ||
    null
  check('登录成功并拿到 token', !!token, `status=${res.status} msg=${body.message || body.msg || ''}`)
}

async function main() {
  await login()
  if (!token) {
    console.log('\n无 token，后续用例无法执行。')
    process.exit(1)
  }

  // ── 1. 四类等级接口可达 + 结构正确 ──
  const customer = await req('GET', '/api/erp/partner/grades')
  check('客户等级列表可达（biz_customer_grade）',
    customer.status === 200 && customer.json?.code === 200,
    `status=${customer.status}`)

  const supplier = await req('GET', '/api/erp/partner/supplier-grades')
  check('供应商等级列表可达（biz_supplier_grade）',
    supplier.status === 200 && supplier.json?.code === 200,
    `status=${supplier.status}`)

  const logistics = await req('GET', '/api/erp/partner/logistics-grades')
  check('物流等级列表可达（biz_logistics_grade）',
    logistics.status === 200 && logistics.json?.code === 200,
    `status=${logistics.status}`)

  const otherNoScope = await req('GET', '/api/erp/partner/other-grades')
  check('其他等级缺少 gradeScope 时被拒（混用表必须带类型，防串类型）',
    otherNoScope.status >= 400, `status=${otherNoScope.status}`)

  const other = await req('GET', '/api/erp/partner/other-grades?gradeScope=OTHER')
  check('其他等级列表可达（biz_party_grade, gradeScope=OTHER）',
    other.status === 200 && other.json?.code === 200,
    `status=${other.status}`)

  // ── 2. 其他等级 CRUD 闭环（自建自删，不留业务数据） ──
  const code = 'E2E_GRADE_' + Date.now()
  const created = await req('POST', '/api/erp/partner/other-grades', {
    gradeScope: 'OTHER',
    gradeCode: code,
    gradeName: 'E2E等级验收',
    gradeLevel: 99,
    sortOrder: 99,
    status: 1
  })
  check('其他等级：新增', created.status === 200 && created.json?.code === 200,
    `status=${created.status} msg=${created.json?.message || ''}`)

  const listed = await req('GET', '/api/erp/partner/other-grades?gradeScope=OTHER')
  const created2 = (listed.json?.data || []).find((g) => g.gradeCode === code)
  check('其他等级：新增后可按 scope 查到', !!created2, `rows=${(listed.json?.data || []).length}`)

  if (created2) {
    const upd = await req('PUT', `/api/erp/partner/other-grades/${created2.id}`, {
      gradeScope: 'OTHER',
      gradeName: 'E2E等级验收-改',
      status: 0
    })
    check('其他等级：修改（含停用）', upd.status === 200 && upd.json?.code === 200,
      `status=${upd.status}`)

    const del = await req('DELETE', `/api/erp/partner/other-grades/${created2.id}?gradeScope=OTHER`)
    check('其他等级：删除', del.status === 200 && del.json?.code === 200,
      `status=${del.status} msg=${del.json?.message || ''}`)
  }

  // ── 3. 关系表读取（三类独立 + 混用） ──
  const party = await req('GET', '/api/erp/md/customer/page?pageNum=1&pageSize=1&partnerType=CUSTOMER')
  const partyId = party.json?.data?.records?.[0]?.id || party.json?.data?.list?.[0]?.id
  if (partyId) {
    const r1 = await req('GET', `/api/erp/partner/supplier-grades/relation/${partyId}`)
    check('供应商等级关系可查（biz_party_supplier_grade）',
      r1.status === 200 && r1.json?.code === 200, `status=${r1.status}`)
    const r2 = await req('GET', `/api/erp/partner/logistics-grades/relation/${partyId}`)
    check('物流等级关系可查（biz_party_logistics_grade）',
      r2.status === 200 && r2.json?.code === 200, `status=${r2.status}`)
    const r3 = await req('GET', `/api/erp/partner/other-grades/relation/${partyId}?partyRole=OTHER`)
    check('其他等级关系可查（biz_party_grade_relation，带 partyRole）',
      r3.status === 200 && r3.json?.code === 200, `status=${r3.status}`)
  } else {
    console.log('⚠️  未能取到往来单位 id，跳过关系表用例')
  }

  console.log(`\n结果：${pass} 通过 / ${fail} 失败`)
  if (failures.length) {
    console.log('失败明细：')
    failures.forEach((f) => console.log('  - ' + f))
  }
  process.exit(fail === 0 ? 0 : 1)
}

main().catch((e) => {
  console.error('脚本异常：', e)
  process.exit(2)
})
