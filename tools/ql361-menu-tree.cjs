/**
 * ql361 菜单全量导出（只读）
 *
 * 目的：定位「库存查询 / 现存量」「应收应付余额」「资金账户」这几个页面的入口，
 *       再针对它们抓 XHR 拿真实接口方法名（猜方法名已被证明不可靠：
 *       bas.client/stock/employee.getlist 全都"不存在"）。
 *
 * 只做浏览：登录后逐级展开菜单、记录菜单项文本，不点任何保存/提交。
 *
 * 运行： NODE_PATH=I:/AI-Ready/frontend/node_modules node tools/ql361-menu-tree.cjs
 */
const { chromium } = require('playwright')
const fs = require('fs')
const path = require('path')
const { loginQl361 } = require('./ql361-lib.cjs')

const OUT = path.join(__dirname, 'out')
fs.mkdirSync(OUT, { recursive: true })

const sleep = ms => new Promise(r => setTimeout(r, ms))

(async () => {
  const browser = await chromium.launch({ headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1680, height: 950 }, locale: 'zh-CN' })
  const page = await ctx.newPage()

  await loginQl361(page, ctx, (...a) => console.log(...a))
  await sleep(6000)
  await page.keyboard.press('Escape').catch(() => {})
  await sleep(1000)

  const topMenus = await page.evaluate(() =>
    [...document.querySelectorAll('a.menu-0-item')].map(e => (e.innerText || '').trim()).filter(Boolean))
  console.log('TOP MENUS:', JSON.stringify(topMenus))

  const result = {}
  for (const m of topMenus) {
    try {
      await page.locator('a.menu-0-item', { hasText: m }).first().click({ force: true }).catch(() => {})
      await sleep(1600)

      // 逐轮 hover 所有可见的分组项，把懒加载的子菜单展开
      for (let round = 0; round < 3; round++) {
        const labels = await page.evaluate(() =>
          [...document.querySelectorAll('.popupmenu__nav-text')].map(e => (e.innerText || '').trim()).filter(Boolean))
        for (const g of [...new Set(labels)]) {
          await page.locator('.popupmenu__nav-text', { hasText: g }).first().hover({ force: true }).catch(() => {})
          await sleep(220)
        }
        await sleep(600)
      }

      const items = await page.evaluate(() =>
        [...document.querySelectorAll('.popupmenu__nav-text')]
          .map(e => (e.innerText || '').trim().replace(/\s+/g, ' ')).filter(Boolean))
      result[m] = [...new Set(items)]
      console.log(`--- ${m} (${result[m].length}) ---`)
      console.log(result[m].join(' | '))
    } catch (e) {
      result[m] = ['<ERROR: ' + String(e).slice(0, 80) + '>']
    }
    await page.keyboard.press('Escape').catch(() => {})
    await sleep(700)
  }

  fs.writeFileSync(path.join(OUT, 'ql361-menu-tree.json'),
    JSON.stringify(result, null, 1), 'utf-8')
  console.log('\n已写出 tools/out/ql361-menu-tree.json')
  await browser.close()
})()
