/**
 * 给指定页面截图（注入登录态，只读）。
 *
 * 用途：验证「某个列表页现在有没有数据」时，直接产出一张图给用户/同事看。
 *
 * 运行：
 *   NODE_PATH=I:/AI-Ready/frontend/node_modules node tools/erp-ui-shot.cjs finance/expense-doc/index
 *   可选第二个参数：等待毫秒数（默认 6000）
 * 输出：tools/out/shot-<路径下划线>.png
 */
const fs = require('fs')
const path = require('path')
const { chromium } = require('playwright')

const OUT = path.join(__dirname, 'out')
const BASE = 'http://127.0.0.1:5656'
const sleep = ms => new Promise(r => setTimeout(r, ms))

;(async () => {
  const target = (process.argv[2] || 'dashboard').replace(/^\/+/, '')
  const wait = Number(process.argv[3] || 6000)
  const s = JSON.parse(fs.readFileSync(path.join(OUT, 'erp-session.json'), 'utf-8'))

  const browser = await chromium.launch({ headless: true })
  const page = await browser.newPage({ viewport: { width: 1680, height: 950 }, locale: 'zh-CN' })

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
  }, s)

  await page.goto(`${BASE}/${target}`, { waitUntil: 'domcontentloaded', timeout: 60000 })
  await sleep(wait)

  const probe = await page.evaluate(() => ({
    title: (document.querySelector('.ant-page-header-heading-title, .page-title, h1, h2') || {}).innerText || '',
    antdRows: document.querySelectorAll('.ant-table-tbody tr.ant-table-row').length,
    ssGridRows: document.querySelectorAll('[class*="ss-grid"] tbody tr, [class*="ssGrid"] tbody tr').length,
    bodyStart: (document.body.innerText || '').slice(0, 220).replace(/\s+/g, ' '),
  }))

  const dst = path.join(OUT, `shot-${target.replace(/[/\\]/g, '_')}.png`)
  await page.screenshot({ path: dst, fullPage: false })
  console.log(JSON.stringify({ url: `${BASE}/${target}`, ...probe, shot: dst }, null, 1))
  await browser.close()
})()
