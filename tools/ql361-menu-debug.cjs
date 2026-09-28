/**
 * 诊断 ql361 菜单为什么点不开（只读）
 *
 * 背景：dump 菜单曾成功过（拿到 80 项），但后来抓「商品价格管理」页时
 * 连续两次拿到 0 项。本脚本做最小验证：登录后逐个尝试打开「资料」菜单的不同方式，
 * 对比每种方式下可见的菜单项数量，找出稳定可用的那一种。
 *
 * 运行： python tools/ql361-cookie-export.py
 *        NODE_PATH=I:/AI-Ready/frontend/node_modules node tools/ql361-menu-debug.cjs
 */
const fs = require('fs')
const path = require('path')
const { chromium } = require('playwright')

const OUT = path.join(__dirname, 'out')
const sleep = ms => new Promise(r => setTimeout(r, ms))
const COOKIES = JSON.parse(fs.readFileSync(path.join(OUT, 'ql361-cookies.json'), 'utf-8'))

async function visibleItems(page) {
  return page.evaluate(() =>
    [...new Set([...document.querySelectorAll('.popupmenu__nav-text')]
      .map(e => (e.innerText || '').trim().replace(/\s+/g, ' ')).filter(Boolean))])
}

;(async () => {
  const browser = await chromium.launch({ headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1680, height: 950 }, locale: 'zh-CN' })
  await ctx.addCookies([
    ...COOKIES.map(c => ({ name: c.name, value: c.value, domain: c.domain, path: c.path || '/' })),
    ...COOKIES.map(c => ({ name: c.name, value: c.value, domain: '.ql361.com', path: '/' })),
  ])
  const page = await ctx.newPage()
  await page.goto('https://22stable.ql361.com/desktop.html', { waitUntil: 'domcontentloaded', timeout: 60000 })
  await sleep(14000)

  const tops = await page.evaluate(() =>
    [...document.querySelectorAll('a.menu-0-item')].map(e => (e.innerText || '').trim()))
  console.log('顶层菜单:' + JSON.stringify(tops))
  if (!tops.length) {
    console.log('!! 顶层菜单为空 —— 应用可能没加载完，截图看看')
    await page.screenshot({ path: path.join(OUT, 'menu-debug.png') })
    await browser.close(); return
  }

  // 方式 A：locator click
  await page.locator('a.menu-0-item', { hasText: '资料' }).first().click({ force: true }).catch(() => {})
  await sleep(2500)
  console.log('A) locator click →', (await visibleItems(page)).length, '项')

  // 方式 B：hover 顶层菜单（Dojo 常见：hover 才展开）
  await page.keyboard.press('Escape').catch(() => {})
  await sleep(800)
  await page.locator('a.menu-0-item', { hasText: '资料' }).first().hover({ force: true }).catch(() => {})
  await sleep(2500)
  console.log('B) hover →', (await visibleItems(page)).length, '项')

  // 方式 C：hover 后逐轮 hover 子项（把懒加载分组都展开）
  for (let i = 0; i < 4; i++) {
    const labels = await visibleItems(page)
    for (const g of labels) {
      await page.locator('.popupmenu__nav-text', { hasText: g }).first().hover({ force: true }).catch(() => {})
      await sleep(150)
    }
    await sleep(400)
  }
  const finalItems = await visibleItems(page)
  console.log('C) hover+hover →', finalItems.length, '项')
  console.log('   含"价格"的项:', JSON.stringify(finalItems.filter(t => t.includes('价'))))

  fs.writeFileSync(path.join(OUT, 'ql361-menu-debug.json'),
    JSON.stringify({ tops, finalItems }, null, 1), 'utf-8')
  await page.screenshot({ path: path.join(OUT, 'menu-debug.png') })
  await browser.close()
})()
