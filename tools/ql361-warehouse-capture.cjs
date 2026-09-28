/**
 * 抓 ql361「仓储」菜单的页面与请求（只读）
 *
 * 目的：找「库存现存量」；之前 dump 菜单时「仓储」返回 0 项（展开失败），
 * 这次用「点顶层菜单 → 逐轮 hover 所有可见项 → 再点叶子」的稳妥流程。
 *
 * 运行： python tools/ql361-cookie-export.py
 *        NODE_PATH=I:/AI-Ready/frontend/node_modules node tools/ql361-warehouse-capture.cjs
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
  await sleep(12000)

  const tops = await page.evaluate(() =>
    [...document.querySelectorAll('a.menu-0-item')].map(e => (e.innerText || '').trim()).filter(Boolean))
  console.log('顶层菜单:', JSON.stringify(tops))

  // 对每个顶层菜单都 dump 一遍（重点是「仓储」）
  for (const menu of tops) {
    await page.locator('a.menu-0-item', { hasText: menu }).first().click({ force: true }).catch(() => {})
    await sleep(2000)
    // 逐轮 hover，把懒加载子菜单展开
    for (let round = 0; round < 5; round++) {
      const labels = await page.evaluate(() =>
        [...new Set([...document.querySelectorAll('.popupmenu__nav-text')].map(e => (e.innerText || '').trim()).filter(Boolean))])
      for (const g of labels) {
        await page.locator('.popupmenu__nav-text', { hasText: g }).first().hover({ force: true }).catch(() => {})
        await sleep(120)
      }
      await sleep(350)
    }
    const items = await page.evaluate(() =>
      [...new Set([...document.querySelectorAll('.popupmenu__nav-text')]
        .map(e => (e.innerText || '').trim().replace(/\s+/g, ' ')).filter(Boolean))])
    console.log(`\n--- ${menu} (${items.length}) ---`)
    console.log(items.join(' | '))
    await page.keyboard.press('Escape').catch(() => {})
    await sleep(600)
  }

  fs.writeFileSync(path.join(OUT, 'ql361-allmenus.json'), JSON.stringify(api, null, 1), 'utf-8')
  console.log(`\n已写出 ql361-allmenus.json（api ${api.length} 条）`)
  await browser.close()
})()
