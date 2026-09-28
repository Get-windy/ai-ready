/**
 * 抓「商品价格管理」页里各 tab 的请求（只读）
 *
 * 目的：官方文档说该页有四个功能块，其中「级别指定价设置」（商品×客户级别）
 * 与「客户指定价设置」（商品×客户）是两块**例外覆盖**价。
 * 默认打开只发 `GetGoodsPriceModifyDataSource`，必须**在页内切 tab** 才能看到它们各自的接口。
 *
 * 菜单展开方式（诊断实证）：先 click 激活 → Escape → hover，才能拿到菜单项；
 * 单独 click 拿 0 项、单独 hover 也可能不稳。
 *
 * 运行： python tools/ql361-cookie-export.py
 *        NODE_PATH=I:/AI-Ready/frontend/node_modules node tools/ql361-pricetab-capture.cjs
 */
const fs = require('fs')
const path = require('path')
const { chromium } = require('playwright')

const OUT = path.join(__dirname, 'out')
const sleep = ms => new Promise(r => setTimeout(r, ms))
const COOKIES = JSON.parse(fs.readFileSync(path.join(OUT, 'ql361-cookies.json'), 'utf-8'))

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
    api.push({ method: m, post: post.slice(0, 1500) })
  })

  await page.goto('https://22stable.ql361.com/desktop.html', { waitUntil: 'domcontentloaded', timeout: 60000 })
  await sleep(14000)

  // 打开「资料」菜单（click 激活 → Escape → hover）
  const MENU = process.env.QL_MENU || '设置'
  const mi = page.locator('a.menu-0-item', { hasText: MENU }).first()
  await mi.click({ force: true }).catch(() => {})
  await sleep(1200)
  await page.keyboard.press('Escape').catch(() => {})
  await sleep(600)
  await mi.hover({ force: true }).catch(() => {})
  await sleep(2500)
  for (let i = 0; i < 4; i++) {
    const labels = await page.evaluate(() =>
      [...new Set([...document.querySelectorAll('.popupmenu__nav-text')].map(e => (e.innerText || '').trim()).filter(Boolean))])
    for (const g of labels) {
      await page.locator('.popupmenu__nav-text', { hasText: g }).first().hover({ force: true }).catch(() => {})
      await sleep(150)
    }
    await sleep(400)
  }

  // 打开「商品价格管理」
  const menuItems = await page.evaluate(() =>
    [...new Set([...document.querySelectorAll('.popupmenu__nav-text')]
      .map(e => (e.innerText || '').trim().replace(/\s+/g, ' ')).filter(Boolean))])
  console.log(`【${MENU}】菜单项(${menuItems.length}):`, JSON.stringify(menuItems))

  const TARGET = process.env.QL_TARGET || '会计期间'
  const before = api.length
  const opened = await page.evaluate(t => {
    const el = [...document.querySelectorAll('.popupmenu__nav-text')]
      .find(e => (e.innerText || '').trim().replace(/\s+/g, ' ') === t)
    if (el) { el.click(); return true }
    return false
  }, TARGET)
  console.log(`点击「${TARGET}」:`, opened)
  await sleep(10000)
  console.log('打开页面后新增请求:', api.length - before)
  api.slice(before).forEach(c => console.log('   ', c.method))

  // dump 页面里的 tab / 按钮文案，找到「级别指定价 / 客户指定价」
  const texts = await page.evaluate(() => {
    const pick = sel => [...document.querySelectorAll(sel)]
      .filter(e => e.offsetParent !== null)
      .map(e => (e.innerText || '').trim().replace(/\s+/g, ' '))
      .filter(t => t && t.length < 20)
    return {
      tabs: [...new Set(pick('.dijitTab, .dijitTabLabel, [class*=tab]'))],
      buttons: [...new Set(pick('button, .dijitButtonText, [class*=btn]'))].slice(0, 40),
      radios: [...new Set(pick('label, [class*=radio]'))].slice(0, 40),
    }
  })
  console.log('\ntab:', JSON.stringify(texts.tabs))
  console.log('按钮:', JSON.stringify(texts.buttons))
  console.log('单选项:', JSON.stringify(texts.radios))
  fs.writeFileSync(path.join(OUT, 'ql361-period-dom.json'), JSON.stringify(texts, null, 1), 'utf-8')

  // 逐个点击含「指定价」的元素，看各自发什么请求
  for (const kw of ['会计期间', '期间', '结账', '月结']) {
    const b4 = api.length
    const ok = await page.evaluate(t => {
      const cands = [...document.querySelectorAll('.dijitTabLabel, label, button, .dijitButtonText, span, a')]
        .filter(e => e.offsetParent !== null && (e.innerText || '').trim().includes(t))
      if (!cands.length) return false
      cands[0].click()
      return true
    }, kw).catch(() => false)
    await sleep(6000)
    const got = api.slice(b4)
    console.log(`\n▶ 点「${kw}」ok=${ok} → ${got.length} 个请求`)
    got.forEach(c => {
      console.log(`    ${c.method}`)
      if (c.post && c.post !== '{}') console.log(`        ${c.post.slice(0, 260)}`)
    })
  }

  fs.writeFileSync(path.join(OUT, 'ql361-period-calls.json'), JSON.stringify(api, null, 1), 'utf-8')
  console.log(`\n已写出 ql361-period-calls.json（共 ${api.length} 条）`)
  await browser.close()
})()
