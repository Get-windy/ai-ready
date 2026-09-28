/**
 * ql361 菜单遍历 + XHR 抓取（只读）
 *
 * 登录方式：**注入 Python API 登录拿到的 cookie** —— 浏览器滑块验证过不去，
 * 但 API 通道一直是通的，把它的 session 注入浏览器即可免验证进应用
 * （实测可行，见 tools/out/ql361-cookies.json 的生成脚本）。
 *
 * 目的：找出「库存查询 / 现存量」「应收应付余额」「资金账户」页面真正调用的接口。
 * 只读：只点菜单、只观察页面自己发出的请求，不点任何保存/提交按钮。
 *
 * 运行：
 *   python tools/ql361-cookie-export.py                       # 先导出 cookie
 *   NODE_PATH=I:/AI-Ready/frontend/node_modules node tools/ql361-menu-capture.cjs
 */
const fs = require('fs')
const path = require('path')
const { chromium } = require('playwright')

const OUT = path.join(__dirname, 'out')
fs.mkdirSync(OUT, { recursive: true })
const sleep = ms => new Promise(r => setTimeout(r, ms))

const COOKIES = JSON.parse(fs.readFileSync(path.join(OUT, 'ql361-cookies.json'), 'utf-8'))

const TARGET_MENUS = ['仓储', '财务', '资料', '销售', '采购']
const INTEREST = ['库存', '现存量', '余额', '应收', '应付', '账户', '资金', '对账', '期初', '往来']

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
    api.push({ method: m, post: (r.postData() || '').slice(0, 300) })
  })
  const mark = () => api.length

  await page.goto('https://22stable.ql361.com/desktop.html', { waitUntil: 'domcontentloaded', timeout: 60000 })
  await sleep(12000)
  console.log('URL:', page.url())

  const tops = await page.evaluate(() =>
    [...document.querySelectorAll('a.menu-0-item')].map(e => (e.innerText || '').trim()).filter(Boolean))
  console.log('顶层菜单:', JSON.stringify(tops))

  const tree = {}
  for (const m of TARGET_MENUS) {
    if (!tops.includes(m)) continue
    const before = mark()
    try {
      await page.locator('a.menu-0-item', { hasText: m }).first().click({ force: true })
      await sleep(1600)
      for (let round = 0; round < 3; round++) {
        const labels = await page.evaluate(() =>
          [...new Set([...document.querySelectorAll('.popupmenu__nav-text')].map(e => (e.innerText || '').trim()).filter(Boolean))])
        for (const g of labels) {
          await page.locator('.popupmenu__nav-text', { hasText: g }).first().hover({ force: true }).catch(() => {})
          await sleep(180)
        }
        await sleep(500)
      }
      const items = await page.evaluate(() =>
        [...new Set([...document.querySelectorAll('.popupmenu__nav-text')]
          .map(e => (e.innerText || '').trim().replace(/\s+/g, ' ')).filter(Boolean))])
      tree[m] = items
      console.log(`\n--- ${m} (${items.length}) ---`)
      console.log(items.join(' | '))

      // 点开本菜单下所有「感兴趣」的叶子，看它们发什么请求
      for (const it of items) {
        if (!INTEREST.some(k => it.includes(k))) continue
        const b2 = mark()
        const ok = await page.evaluate(t => {
          const el = [...document.querySelectorAll('.popupmenu__nav-text')]
            .find(e => (e.innerText || '').trim().replace(/\s+/g, ' ') === t)
          if (el) { el.click(); return true }
          return false
        }, it).catch(() => false)
        await sleep(5000)
        const got = api.slice(b2)
        console.log(`  ▶ 点开「${it}」ok=${ok}  新请求 ${got.length}`)
        got.slice(-6).forEach(g => console.log(`      ${g.method}  ${g.post.slice(0, 150)}`))
        // 关掉标签页，避免越开越多
        await page.evaluate(() => {
          const tabs = [...document.querySelectorAll('.dijitTab')]
          tabs.slice(1).forEach(t => { const c = t.querySelector('.dijitTabCloseButton,[class*=Close]'); if (c) c.click() })
        }).catch(() => {})
        await sleep(800)
      }
    } catch (e) {
      tree[m] = ['<ERR ' + String(e).slice(0, 60) + '>']
    }
    console.log(`  (${m} 段共 ${mark() - before} 个 api 请求)`)
    await page.keyboard.press('Escape').catch(() => {})
    await sleep(700)
  }

  fs.writeFileSync(path.join(OUT, 'ql361-menu-tree.json'), JSON.stringify(tree, null, 1), 'utf-8')
  fs.writeFileSync(path.join(OUT, 'ql361-api-calls.json'), JSON.stringify(api, null, 1), 'utf-8')
  console.log(`\n已写出 menu-tree / api-calls（api 共 ${api.length} 条）`)
  await browser.close()
})()
