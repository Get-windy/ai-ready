/**
 * 以真实登录态打开 pc-admin 各页面，截图并收集控制台错误/失败请求（只读验证）。
 *
 * 登录页默认是「手机号登录」，要走「账号密码」tab；验证码是 base64 的 SVG，
 * 每个字符就是一个 <text> 节点，所以脚本能自己解出来（与 tools/erp-login.py 同思路）。
 *
 * 运行： NODE_PATH=I:/AI-Ready/frontend/node_modules node tools/erp-ui-verify.cjs
 * 可选： node tools/erp-ui-verify.cjs md/logistics/index
 */
const fs = require('fs')
const path = require('path')
const { chromium } = require('playwright')
const { cred } = require('./credentials.cjs')

const OUT = path.join(__dirname, 'out')
const BASE = 'http://127.0.0.1:5656'
const USER = cred('erp', 'username', 'ERP_USER')
const PASS = cred('erp', 'password', 'ERP_PASSWORD')
const sleep = ms => new Promise(r => setTimeout(r, ms))

/** 从 SVG 文本里按 x 顺序还原验证码 */
function decodeCaptcha(svg) {
  const chars = [...svg.matchAll(/<text x="(\d+)"[^>]*>([^<]+)<\/text>/g)]
    .map(m => ({ x: +m[1], c: m[2] }))
    .sort((a, b) => a.x - b.x)
  return chars.map(c => c.c).join('')
}

async function readCaptcha(page) {
  const src = await page.evaluate(() => {
    const img = [...document.querySelectorAll('img')].find(e => (e.src || '').includes('data:image/svg'))
    return img ? img.src : null
  })
  if (!src) throw new Error('找不到验证码图片')
  const svg = Buffer.from(src.split(',')[1], 'base64').toString('utf-8')
  return decodeCaptcha(svg)
}

;(async () => {
  const browser = await chromium.launch({ headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1680, height: 950 }, locale: 'zh-CN' })
  const page = await ctx.newPage()

  const problems = []
  page.on('console', m => {
    if (m.type() === 'error' && !m.text().includes('/auth/social/providers')) {
      problems.push(`console: ${m.text().slice(0, 160)}`)
    }
  })
  page.on('response', async r => {
    const u = r.url()
    if (!u.includes('/api/')) return
    if (u.includes('/auth/social/providers')) return
    if (r.status() >= 400) problems.push(`HTTP ${r.status()} ${u.replace(BASE, '').slice(0, 120)}`)
  })

  // ── 登录 ──
  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded', timeout: 60000 })
  await sleep(3500)
  await page.locator('.login-tab', { hasText: '账号密码' }).first().click({ force: true }).catch(() => {})
  await sleep(1500)

  const inputs = await page.evaluate(() =>
    [...document.querySelectorAll('input')].filter(e => e.offsetParent !== null)
      .map(e => ({ id: e.id, ph: e.placeholder, type: e.type })))
  console.log('账号密码 tab 的输入框:', JSON.stringify(inputs))
  if (inputs.length < 3) { console.log('!! 没切到账号密码 tab'); await page.screenshot({ path: path.join(OUT, 'ui-login-fail.png') }); await browser.close(); return }

  const cap = await readCaptcha(page)
  console.log('识别出的验证码:', cap)
  await page.fill(`#${inputs[0].id}`, USER)
  await page.fill(`#${inputs[1].id}`, PASS)
  await page.fill(`#${inputs[2].id}`, cap)
  await page.screenshot({ path: path.join(OUT, 'ui-login-form.png') })
  await page.locator('button', { hasText: '登' }).first().click({ force: true })
  await sleep(7000)
  console.log('登录后 URL:', page.url())
  await page.screenshot({ path: path.join(OUT, 'ui-home.png') })

  if (page.url().includes('/login')) {
    console.log('!! 未登录成功，看 tools/out/ui-home.png'); await browser.close(); return
  }

  // ── 逐页巡检 ──
  const PAGES = process.argv.slice(2).length ? process.argv.slice(2) : [
    'md/product/index', 'md/barcode', 'md/product-aux', 'md/product-price',
    'md/customer/index', 'md/supplier/index', 'md/logistics/index', 'md/partner/index',
    'md/warehouse-plan', 'md/bank-account', 'md/accounting-subject',
    'analytics/check-stock',
  ]
  const report = []
  for (const p of PAGES) {
    const before = problems.length
    await page.goto(`${BASE}/${p}`, { waitUntil: 'domcontentloaded', timeout: 60000 }).catch(() => {})
    await sleep(5000)
    const shot = path.join(OUT, `ui-${p.replace(/\//g, '_')}.png`)
    await page.screenshot({ path: shot }).catch(() => {})
    const title = await page.evaluate(() => {
      const t = document.querySelector('.ant-page-header-heading-title, .page-title, h1, h2')
      return t ? (t.innerText || '').trim().slice(0, 40) : ''
    })
    const rows = await page.evaluate(() => document.querySelectorAll('.ant-table-tbody tr.ant-table-row').length)
    const empty = await page.evaluate(() => !!document.querySelector('.ant-empty'))
    const newOnes = problems.slice(before)
    report.push({ page: p, title, rows, empty, problems: newOnes })
    console.log(`${empty ? '空表' : `行数≈${rows}`}  ${title || '(无标题)'}  ${p}${newOnes.length ? `  ⚠ ${newOnes.length}` : ''}`)
    newOnes.forEach(x => console.log(`      ${x}`))
  }
  fs.writeFileSync(path.join(OUT, 'ui-verify-report.json'), JSON.stringify(report, null, 1), 'utf-8')
  console.log(`\n报告 → tools/out/ui-verify-report.json，截图 → tools/out/ui-*.png`)
  await browser.close()
})()
