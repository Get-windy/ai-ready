/**
 * 抓「资料 → 商品价格管理」页的接口（只读）
 *
 * 目的：客户类型里的 `salepricetype` / `defaultprice`（形如 "外围餐饮店*1.00"）
 * 指向的价格等级定义表还没找到，这一页应该有。
 *
 * 运行： python tools/ql361-cookie-export.py
 *        NODE_PATH=I:/AI-Ready/frontend/node_modules node tools/ql361-price-capture.cjs
 */
const fs = require('fs')
const path = require('path')
const { chromium } = require('playwright')

const OUT = path.join(__dirname, 'out')
const sleep = ms => new Promise(r => setTimeout(r, ms))
const COOKIES = JSON.parse(fs.readFileSync(path.join(OUT, 'ql361-cookies.json'), 'utf-8'))

const CLICKS = ['库存预警补货', '缺货补货', '智能补货', '预警查询']

;(async () => {
  const browser = await chromium.launch({ headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1680, height: 950 }, locale: 'zh-CN' })
  await ctx.addCookies([
    ...COOKIES.map(c => ({ name: c.name, value: c.value, domain: c.domain, path: c.path || '/' })),
    ...COOKIES.map(c => ({ name: c.name, value: c.value, domain: '.ql361.com', path: '/' })),
  ])
  const page = await ctx.newPage()
  const api = []
  page.on('request', r => {
    const u = r.url()
    if (!u.includes('api.cc')) return
    const m = decodeURIComponent((u.match(/___method=([^&]+)/) || [, ''])[1])
    if (m.startsWith('CC.ERP.BLL.API.MessageServer')) return
    let post = r.postData() || ''
    if (post.startsWith('__postdata=')) post = decodeURIComponent(post.slice(11))
    api.push({ method: m, post: post.slice(0, 1200) })
  })

  await page.goto('https://22stable.ql361.com/desktop.html', { waitUntil: 'domcontentloaded', timeout: 60000 })
  await sleep(12000)

  // 打开「资料」
  await page.locator('a.menu-0-item', { hasText: '采购' }).first().click({ force: true }).catch(() => {})
  await sleep(1800)
  for (let i = 0; i < 3; i++) {
    const labels = await page.evaluate(() =>
      [...new Set([...document.querySelectorAll('.popupmenu__nav-text')].map(e => (e.innerText || '').trim()).filter(Boolean))])
    for (const g of labels) {
      await page.locator('.popupmenu__nav-text', { hasText: g }).first().hover({ force: true }).catch(() => {})
      await sleep(140)
    }
    await sleep(400)
  }

  for (const label of CLICKS) {
    const before = api.length
    await page.evaluate(t => {
      const el = [...document.querySelectorAll('.popupmenu__nav-text')]
        .find(e => (e.innerText || '').trim().replace(/\s+/g, ' ') === t)
      if (el) el.click()
    }, label).catch(() => {})
    await sleep(5500)
    const got = api.slice(before)
    console.log(`\n▶「${label}」→ ${got.length} 个请求`)
    got.forEach(g => {
      console.log(`   ${g.method}`)
      if (g.post && g.post !== '{}') console.log(`      ${g.post.slice(0, 420)}`)
    })
    await page.evaluate(() => {
      const tabs = [...document.querySelectorAll('.dijitTab')]
      tabs.slice(1).forEach(t => { const c = t.querySelector('.dijitTabCloseButton,[class*=Close]'); if (c) c.click() })
    }).catch(() => {})
    await sleep(900)
  }

  fs.writeFileSync(path.join(OUT, 'ql361-stock-calls.json'), JSON.stringify(api, null, 1), 'utf-8')
  console.log(`\n已写出 tools/out/ql361-price-calls.json（共 ${api.length} 条）`)
  await browser.close()
})()
