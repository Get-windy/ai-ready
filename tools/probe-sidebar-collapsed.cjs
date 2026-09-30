/**
 * 探针：侧边栏**折叠**状态下，一级菜单还能不能点开、双入口的「历史」还能不能到达。
 *
 * 背景：BasicLayout.vue 行 61 的 MegaMenuPanel 带 `v-if="!sidebarCollapsed && ..."`，
 * 而一级菜单（有 children 的）点击只走 `hoverState.handleTargetEnter()` —— 面板不渲染，
 * 就等于点了没反应。本脚本用真机验证这个推断。
 *
 * 运行： NODE_PATH=I:/AI-Ready/frontend/node_modules node tools/probe-sidebar-collapsed.cjs
 */
const fs = require('fs')
const path = require('path')
const { chromium } = require('playwright')

const OUT = path.join(__dirname, 'out')
const BASE = 'http://127.0.0.1:5656'
const sleep = ms => new Promise(r => setTimeout(r, ms))

async function injectSession(page) {
  const s = JSON.parse(fs.readFileSync(path.join(OUT, 'erp-session.json'), 'utf-8'))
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
}

;(async () => {
  const browser = await chromium.launch({ headless: true })
  const page = await browser.newPage({ viewport: { width: 1680, height: 950 }, locale: 'zh-CN' })

  await injectSession(page)
  await page.goto(`${BASE}/dashboard`, { waitUntil: 'domcontentloaded', timeout: 60000 })
  await sleep(6000)

  // ── 展开态：hover 一级菜单「财务」，应弹出面板并出现「历史」按钮 ──
  const fin = page.locator('.mega-sidebar-item', { hasText: '财务' }).first()
  await fin.hover()
  await sleep(1800)
  const expanded = await page.evaluate(() => ({
    panel: !!document.querySelector('.mega-menu-panel'),
    tagBtns: [...document.querySelectorAll('.mega-menu-tag-btn')].map(e => e.innerText.trim()),
  }))
  console.log('【展开态】mega-menu-panel =', expanded.panel)
  console.log('【展开态】历史按钮 =', JSON.stringify(expanded.tagBtns))

  // ── 折叠侧边栏 ──
  // 折叠触发器是 antd 图标组件（span，非 button），类名 .sidebar-trigger
  await page.locator('.sidebar-trigger').first().click({ force: true })
  await sleep(1500)
  const collapsedCls = await page.evaluate(() => !!document.querySelector('.mega-sidebar-collapsed'))
  console.log('\n【折叠态】mega-sidebar-collapsed =', collapsedCls)

  // 折叠后点（不是 hover）一级菜单「财务」
  const urlBefore = page.url()
  const fin2 = page.locator('.mega-sidebar-item', { hasText: '财务' }).first()
  await fin2.hover()
  await sleep(1500)
  await fin2.click({ force: true }).catch(() => {})
  await sleep(1800)

  const after = await page.evaluate(() => ({
    panel: !!document.querySelector('.mega-menu-panel'),
    tagBtns: [...document.querySelectorAll('.mega-menu-tag-btn')].map(e => e.innerText.trim()),
    visiblePanels: document.querySelectorAll('.mega-menu-panel').length,
  }))
  console.log('【折叠态】hover 后 mega-menu-panel =', after.panel, ' 面板数 =', after.visiblePanels)
  console.log('【折叠态】历史按钮 =', JSON.stringify(after.tagBtns))
  console.log(`【折叠态】URL: ${urlBefore} → ${page.url()}（未变=点了没反应）`)

  await page.screenshot({ path: path.join(OUT, 'sidebar-collapsed.png') })

  // ── 折叠态下点「销售」（另一个一级菜单）确认同样无反应 ──
  const sal = page.locator('.mega-sidebar-item', { hasText: '销售' }).first()
  await sal.click({ force: true }).catch(() => {})
  await sleep(1500)
  console.log(`【折叠态】点「销售」后 URL = ${page.url()}`)

  await browser.close()
})()
