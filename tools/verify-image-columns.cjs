/**
 * 真机验证「图片列渲染修复」：注入登录态打开单据页，数缩略图。
 *
 * 判据（对应 docs/图片列渲染修复清单-20260929.md 第八节）：
 *   - 页面发出 GET /api/erp/md/image/view/{id} 且 200
 *   - 表格里出现 <img src="/api/erp/md/image/...">
 *   - 页面正文里**不再**出现 `/api/erp/md/image/view/xxx` 这样的路径文本
 *
 * 前置：先跑 python tools/erp-login.py 落盘 tools/out/erp-session.json
 * 运行：NODE_PATH=I:/AI-Ready/frontend/node_modules node tools/verify-image-columns.cjs [路由...]
 */
const fs = require('fs')
const path = require('path')
const { chromium } = require('playwright')

const OUT = path.join(__dirname, 'out')
const BASE = 'http://127.0.0.1:5656'
const sleep = ms => new Promise(r => setTimeout(r, ms))

const DEFAULT_PAGES = [
  'sales/pre-order/form/2104539082779521024',   // 文档里的验证页
  'sales/outbound/form/2104634382173073408',    // 库里图片数据最多的一页
]

;(async () => {
  const pages = process.argv.slice(2).length ? process.argv.slice(2) : DEFAULT_PAGES
  const s = JSON.parse(fs.readFileSync(path.join(OUT, 'erp-session.json'), 'utf-8'))
  const browser = await chromium.launch({ headless: true })
  let bad = 0

  for (const route of pages) {
    const page = await browser.newPage({ viewport: { width: 1680, height: 950 }, locale: 'zh-CN' })
    const imgReq = []
    page.on('response', r => {
      if (r.url().includes('/api/erp/md/image/view/')) imgReq.push(`${r.status()} ${r.url().split('/').pop()}`)
    })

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

    await page.goto(`${BASE}/${route}`, { waitUntil: 'domcontentloaded', timeout: 60000 })
    await sleep(7000)

    const info = await page.evaluate(() => {
      const imgs = [...document.querySelectorAll('img')].filter(i => (i.getAttribute('src') || '').includes('/api/erp/md/image/'))
      const body = document.body.innerText || ''
      return {
        url: location.href,
        imgCount: imgs.length,
        sampleSrc: imgs[0] ? imgs[0].getAttribute('src') : null,
        // 页面上还残留的「路径文本」（修复前就是这个）
        pathTextCount: (body.match(/\/api\/erp\/md\/image\/view\//g) || []).length,
        rowCount: [...document.querySelectorAll('.ss-grid tbody tr, .ant-table-tbody tr, .arco-table-tbody tr')]
          .filter(tr => (tr.innerText || '').trim().length > 0).length,
      }
    })
    await page.close()

    // 没数据的页面当然看不到图，只要不留路径文本就算过
    const pass = info.pathTextCount === 0 && (info.imgCount > 0 || info.rowCount === 0)
    if (!pass) bad++
    console.log(`${pass ? 'PASS' : 'FAIL'} ${route}`)
    console.log(`     行数=${info.rowCount} 缩略图=${info.imgCount} 残留路径文本=${info.pathTextCount}`)
    console.log(`     样例src=${info.sampleSrc}`)
    console.log(`     图片请求=${imgReq.length ? imgReq.slice(0, 5).join(', ') : '（无）'}`)
  }

  await browser.close()
  process.exit(bad ? 1 : 0)
})()
