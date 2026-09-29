/**
 * 真机验证「外链同步 → 字段映射」页能否列出映射（只读）。
 *
 * 判据：点开左侧「可同步平台 → 来肯云商」后，右侧表格出现字段行
 *      （sourceField / targetField），且没有再显示"暂无数据"。
 *
 * 运行： NODE_PATH=I:/AI-Ready/frontend/node_modules node tools/verify-sync-mapping-page.cjs
 */
const fs = require('fs')
const path = require('path')
const { chromium } = require('playwright')

const OUT = path.join(__dirname, 'out')
const BASE = 'http://127.0.0.1:5656'
const sleep = ms => new Promise(r => setTimeout(r, ms))

;(async () => {
  const s = JSON.parse(fs.readFileSync(path.join(OUT, 'erp-session.json'), 'utf-8'))
  const browser = await chromium.launch({ headless: true })
  const page = await browser.newPage({ viewport: { width: 1680, height: 950 }, locale: 'zh-CN' })

  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded', timeout: 60000 })
  await page.evaluate(v => {
    const t = [{ id: v.tenantId, tenantName: v.tenantName }]
    localStorage.setItem('token', v.token)
    localStorage.setItem('tenantId', String(v.tenantId))
    localStorage.setItem('tenantName', v.tenantName || '')
    localStorage.setItem('userTenants', JSON.stringify(t))
    localStorage.setItem('user-store', JSON.stringify({
      token: v.token, userId: v.userId, tenantId: v.tenantId,
      tenantName: v.tenantName || '', userTenants: t,
    }))
  }, s)

  await page.goto(`${BASE}/system/data-import`, { waitUntil: 'domcontentloaded', timeout: 60000 })
  await sleep(6000)

  // 先看看页面有哪些 tab（拿不准就打印出来，别默默失败）
  const tabs = await page.evaluate(() =>
    [...document.querySelectorAll('.ant-tabs-tab')].map(e => (e.innerText || '').trim()).filter(Boolean))
  console.log('页面 tab:', JSON.stringify(tabs))

  // 切到「字段映射」tab
  const tab = page.locator('.ant-tabs-tab', { hasText: '字段映射' }).first()
  console.log('字段映射 tab 命中:', await tab.count())
  if (await tab.count()) { await tab.click({ force: true }); await sleep(3000) }
  console.log('切 tab 后 URL:', page.url())

  // 页面左侧当前有哪些菜单项（用于判断停在哪个 tab）
  const menus = await page.evaluate(() =>
    [...document.querySelectorAll('.ant-menu-item')].map(e => (e.innerText || '').trim()).filter(Boolean))
  console.log('左侧菜单项:', JSON.stringify(menus.slice(0, 5)))
  await page.screenshot({ path: path.join(OUT, 'verify-sync-mapping-before.png') })

  // 点左侧平台：三个 tab 的菜单都渲染在 DOM 里（其余隐藏），所以要**限可见**且**精确匹配**
  // （"来肯云商" 是 "来肯云商（皇朝酒店用品商行）" 的子串，不加锚点会选到旧那一项）
  const item = page.locator('.ant-menu-item:visible').filter({ hasText: /^来肯云商$/ }).first()
  const n = await item.count()
  console.log('可见的平台菜单项:', n)
  if (n) {
    await item.click({ timeout: 15000 }).catch(e => console.log('点击失败:', String(e).slice(0, 120)))
    await sleep(5000)
  }

  const info = await page.evaluate(() => {
    const rows = [...document.querySelectorAll('.ant-table-tbody tr.ant-table-row')]
    const txt = (document.body.innerText || '')
    return {
      tableRows: rows.length,
      firstRows: rows.slice(0, 3).map(r => (r.innerText || '').replace(/\s+/g, ' ').slice(0, 90)),
      empty: /暂无数据|No data/i.test(txt),
      hasBillTypeTabs: document.querySelectorAll('.ant-radio-button-wrapper, .ant-tabs-tab').length,
    }
  })
  console.log(JSON.stringify(info, null, 1))
  await page.screenshot({ path: path.join(OUT, 'verify-sync-mapping.png') })
  console.log('截图 → tools/out/verify-sync-mapping.png')
  await browser.close()
})()
