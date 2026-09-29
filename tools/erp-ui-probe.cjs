/**
 * 单页探针：注入登录态打开指定页面，dump 正文与关键 DOM（诊断巡检结果用）。
 * 运行： NODE_PATH=I:/AI-Ready/frontend/node_modules node tools/erp-ui-probe.cjs md/product/index
 */
const fs = require('fs')
const path = require('path')
const { chromium } = require('playwright')

const OUT = path.join(__dirname, 'out')
const BASE = 'http://127.0.0.1:5656'
const sleep = ms => new Promise(r => setTimeout(r, ms))

;(async () => {
  const target = process.argv[2] || 'md/product/index'
  const s = JSON.parse(fs.readFileSync(path.join(OUT, 'erp-session.json'), 'utf-8'))
  const browser = await chromium.launch({ headless: true })
  const page = await browser.newPage({ viewport: { width: 1680, height: 950 }, locale: 'zh-CN' })
  page.on('response', r => {
    const u = r.url()
    if (!u.includes('/api/')) return
    if (u.includes('social/providers')) return
    console.log(`  [net] ${r.status()} ${u.replace(BASE, '').slice(0, 110)}`)
  })
  page.on('requestfailed', r => {
    if (r.url().includes('/api/')) console.log(`  [net-fail] ${r.url().replace(BASE, '').slice(0, 110)} ${r.failure()?.errorText}`)
  })

  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded', timeout: 60000 })
  await page.evaluate(v => {
    const tenants = [{ id: v.tenantId, tenantName: v.tenantName }]
    // 裸 key（applyLoginResult 写的）
    localStorage.setItem('token', v.token)
    localStorage.setItem('tenantId', String(v.tenantId))
    localStorage.setItem('tenantName', v.tenantName || '')
    localStorage.setItem('userTenants', JSON.stringify(tenants))
    // pinia persist 的落点：刷新后 state 其实是从这里恢复的（漏了它就不是真实刷新）
    localStorage.setItem('user-store', JSON.stringify({
      token: v.token, userId: v.userId, tenantId: v.tenantId,
      tenantName: v.tenantName || '', userTenants: tenants,
    }))
  }, s)
  await page.goto(`${BASE}/${target}`, { waitUntil: 'domcontentloaded', timeout: 60000 })
  await sleep(7000)
  const info = await page.evaluate(() => {
    // 列表页有两套表格：antd a-table 与自绘 BillDetailTable（.ss-grid）—— 两边的行都要数
    const ssRows = [...document.querySelectorAll('.ss-grid tbody tr')]
      .filter(tr => (tr.innerText || '').trim().length > 0)
    return {
      url: location.href,
      bodyStart: (document.body.innerText || '').replace(/\s+/g, ' ').slice(0, 300),
      bodyLen: (document.body.innerText || '').length,
      antdRows: document.querySelectorAll('.ant-table-tbody tr.ant-table-row').length,
      ssGridRows: ssRows.length,
      paginationTotal: (() => {
        const el = [...document.querySelectorAll('.ant-pagination-total-text, .ss-grid-pager')][0]
        return el ? (el.innerText || '').replace(/\s+/g, ' ').slice(0, 40) : ''
      })(),
      buttons: [...document.querySelectorAll('button')].map(b => (b.innerText || '').trim()).filter(Boolean).slice(0, 20),
    }
  })
  console.log(JSON.stringify(info, null, 1))
  await page.screenshot({ path: path.join(OUT, `probe-${target.replace(/\//g, '_')}.png`) })
  await browser.close()
})()
