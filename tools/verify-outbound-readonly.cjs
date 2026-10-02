/**
 * 验证「销售出库单编辑页：非草稿 = 整页只读」是否生效（真实登录态，只读观察）。
 *
 * 覆盖两条路径（对照组）：
 *   ① 已完成单据（status=11）→ 必须有提示条、明细不可编辑、页脚无「记账/保存草稿」
 *   ② 草稿单据（status=0）  → 必须没有提示条、明细可编辑、页脚有「记账/保存草稿」
 *
 * 运行： NODE_PATH=I:/AI-Ready/frontend/node_modules node tools/verify-outbound-readonly.cjs
 */
const fs = require('fs')
const path = require('path')
const { chromium } = require('playwright')
const { cred } = require('./credentials.cjs')

const OUT = path.join(__dirname, 'out', 'outbound-readonly')
fs.mkdirSync(OUT, { recursive: true })
const BASE = 'http://127.0.0.1:5656'
const USER = process.env.ERP_USER || cred('erp', 'username', 'ERP_USER')
const PASS = process.env.ERP_PASSWORD || cred('erp', 'password', 'ERP_PASSWORD')
const sleep = ms => new Promise(r => setTimeout(r, ms))

// 各状态测试单（由 tools/make-outbound-test-bills.py 造，验完用 --clean 删除）
const testBills = JSON.parse(fs.readFileSync(path.join(__dirname, 'out', 'outbound-test-bills.json'), 'utf-8'))

/** [标签, 单据 id（空 = 新建页）, 期望是否只读] —— 覆盖新增/草稿/待审批/已审批/拣货/已拣货/已完成/已取消 */
const CASES = [
  ['create', '', false],
  ['draft-0', '2105229129963008000', false],
  ['pending-1', '2105231869342642176', true],
  ['approved-2', testBills['approved-2'], true],
  ['picking-4', testBills['picking-4'], true],
  ['picked-5', testBills['picked-5'], true],
  ['done-11', '2105231869556551680', true],
  ['cancelled-12', testBills['cancelled-12'], true],
]

function decodeCaptcha (svg) {
  return [...svg.matchAll(/<text x="(\d+)"[^>]*>([^<]+)<\/text>/g)]
    .map(m => ({ x: +m[1], c: m[2] })).sort((a, b) => a.x - b.x).map(c => c.c).join('')
}

async function login (page) {
  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded', timeout: 60000 })
  await sleep(3500)
  await page.locator('.login-tab', { hasText: '账号密码' }).first().click({ force: true }).catch(() => {})
  await sleep(1500)
  const inputs = await page.evaluate(() =>
    [...document.querySelectorAll('input')].filter(e => e.offsetParent !== null)
      .map(e => ({ id: e.id, ph: e.placeholder, type: e.type })))
  const src = await page.evaluate(() => {
    const img = [...document.querySelectorAll('img')].find(e => (e.src || '').includes('data:image/svg'))
    return img ? img.src : null
  })
  const cap = src ? decodeCaptcha(Buffer.from(src.split(',')[1], 'base64').toString('utf-8')) : ''
  console.log('login inputs:', JSON.stringify(inputs), 'captcha:', cap)
  if (inputs.length < 3) {
    await page.screenshot({ path: path.join(OUT, 'login-form.png') })
    return false
  }
  await page.fill(`#${inputs[0].id}`, USER)
  await page.fill(`#${inputs[1].id}`, PASS)
  await page.fill(`#${inputs[2].id}`, cap)
  await page.locator('button', { hasText: '登' }).first().click({ force: true })
  await sleep(7000)
  if (page.url().includes('/login')) {
    await page.screenshot({ path: path.join(OUT, 'login-fail.png') })
    console.log('login fail text:', await page.evaluate(() => (document.body.innerText || '').slice(0, 300).replace(/\s+/g, ' ')))
  }
  return !page.url().includes('/login')
}

/** 走登录页两次机会（验证码可能识别错） */
async function loginWithRetry (page) {
  for (let i = 1; i <= 3; i++) {
    if (await login(page)) return true
    console.log('retry login', i)
    await sleep(2000)
  }
  return false
}

/** 采集编辑页的可读证据 */
const probe = page => page.evaluate(() => {
  const txt = el => (el ? (el.innerText || '').trim().replace(/\s+/g, ' ') : '')
  const vis = el => el && el.offsetParent !== null
  const byText = t => [...document.querySelectorAll('button, .ant-btn')]
    .filter(b => vis(b) && txt(b).includes(t)).map(b => ({ text: txt(b), disabled: !!b.disabled || b.classList.contains('ant-btn-disabled') }))
  const table = document.querySelector('.bill-table-section')
  const ssRows = [...(table?.querySelectorAll('.ss-grid tbody tr') || [])]
    .filter(tr => (tr.innerText || '').trim().length > 0)
  return {
    url: location.href,
    alertText: [...document.querySelectorAll('.ant-alert')].filter(vis).map(txt),
    footerButtons: [...document.querySelectorAll('.bill-footer .ant-btn')].filter(vis).map(txt),
    lockBtn: byText('记账'),
    draftBtn: byText('保存草稿'),
    headerButtons: [...document.querySelectorAll('.bill-header .ant-btn')].filter(vis).map(txt),
    viewModeFields: document.querySelectorAll('.field-view-text').length,
    // BillDetailTable 是自绘表格（.ss-grid），不是 antd a-table
    detailRows: ssRows.length,
    // 可点击进入编辑的单元格（只读态不渲染）；以及已在编辑态的输入控件
    detailEditableCells: table ? table.querySelectorAll('.ss-cell-editable').length : -1,
    detailInputs: table ? table.querySelectorAll('.ss-grid input, .ss-grid .ant-input-number, .ss-grid .ant-select, .ss-grid textarea').length : -1,
    statusTag: [...document.querySelectorAll('.doc-info-item')].filter(vis).map(txt).slice(0, 2),
  }
})

;(async () => {
  const browser = await chromium.launch({ headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1680, height: 950 }, locale: 'zh-CN' })
  const page = await ctx.newPage()
  const errors = []
  page.on('console', m => { if (m.type() === 'error') errors.push(m.text().slice(0, 200)) })
  page.on('response', r => {
    if (r.url().includes('/api/') && r.status() >= 400) errors.push(`HTTP ${r.status()} ${r.url().replace(BASE, '')}`)
  })

  // 登录态：复用 tools/erp-login.py 落盘的会话（必须同时写 pinia persist 的 user-store，
  // 否则雪花 tenantId 被 Number() 截断 ⇒ 菜单为空 ⇒ 全站假 404）
  const session = JSON.parse(fs.readFileSync(path.join(__dirname, 'out', 'erp-session.json'), 'utf-8'))
  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded', timeout: 60000 })
  await page.evaluate(v => {
    const tenants = [{ id: v.tenantId, tenantName: v.tenantName }]
    localStorage.setItem('token', v.token)
    localStorage.setItem('tenantId', String(v.tenantId))
    localStorage.setItem('tenantName', v.tenantName || '')
    localStorage.setItem('userTenants', JSON.stringify(tenants))
    localStorage.setItem('user-store', JSON.stringify({
      token: v.token, userId: v.userId, tenantId: v.tenantId,
      tenantName: v.tenantName || '', userTenants: tenants,
    }))
  }, session)
  console.log('注入登录态完成:', session.username, session.tenantId)

  const report = {}

  for (const [label, id, expectLocked] of CASES) {
    errors.length = 0
    const url = id ? `${BASE}/sales/outbound/form/${id}` : `${BASE}/sales/outbound/form`
    await page.goto(url, { waitUntil: 'domcontentloaded', timeout: 60000 })
    await sleep(9000)
    await page.screenshot({ path: path.join(OUT, `${label}.png`) })
    const info = await probe(page)
    info.expectLocked = expectLocked
    // 详情加载失败（如跨租户/不存在返回 500）会让页面退化成「空白可编辑表单」，
    // 必须把这种假象识别出来，不能算「可编辑通过」。
    info.detailErrors = [...new Set(errors)].filter(e => e.includes('/erp/sale/outbound/'))
    report[label] = info
    console.log(`\n=== ${label} (${id}) ===`)
    console.log(JSON.stringify(info, null, 1))
    console.log('console/http errors:', JSON.stringify([...new Set(errors)].slice(0, 8)))
    errors.length = 0
  }

  // 结论：每个状态按「期望是否只读」双向断言
  const pass = []
  const fail = []
  const chk = (ok, msg) => (ok ? pass : fail).push(msg)
  for (const [label, , expectLocked] of CASES) {
    const r = report[label]
    if (!r) { fail.push(`${label}: 未采集到数据`); continue }
    if (r.detailErrors.length) {
      fail.push(`${label}: 详情加载失败（${r.detailErrors[0]}）—— 页面会退化成空白可编辑表单`)
      continue
    }
    const locked = r.alertText.some(t => /不可修改/.test(t))
      && r.footerButtons.length === 0
      && r.detailEditableCells === 0
    const editable = r.alertText.length === 0
      && r.footerButtons.length > 0
      && r.detailEditableCells > 0
    if (expectLocked) {
      chk(locked, `${label}(状态 ${r.statusTag[0] || '?'})：只读 —— 提示条+无页脚按钮+明细不可编辑`)
    } else {
      chk(editable, `${label}(状态 ${r.statusTag[0] || '?'})：可编辑 —— 无提示条+有页脚按钮+明细可编辑`)
    }
  }

  console.log('\n======= 结论 =======')
  pass.forEach(p => console.log('  PASS ', p))
  fail.forEach(p => console.log('  FAIL ', p))
  console.log(`\n${pass.length} passed / ${fail.length} failed`)
  fs.writeFileSync(path.join(OUT, 'report.json'), JSON.stringify(report, null, 1), 'utf-8')
  await browser.close()
  process.exit(fail.length ? 1 : 0)
})().catch(e => { console.error('FAILED', e); process.exit(2) })
