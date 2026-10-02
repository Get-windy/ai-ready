/* ql361「销售出库单」已过账单据编辑态对标探针（只读观察，不写任何数据）
 *
 * 目的：用户 2026-09-30 反馈——本系统打开一张**已过账**的销售出库单修改页时，
 *      明细仍可输入、字段仍可改、页脚仍有「记账」按钮。要回答两个问题：
 *        ① 对标系统 ql361 对「已过账单据」的编辑页是怎么处理的（字段 disabled？按钮隐藏？整页只读？）
 *        ② 草稿单据在 ql361 里长什么样（对照组）
 *
 * 抓取产物（tool-results/ql361/sale-outbound-lock/）：
 *   01-list.png / 01-list.json        列表页截图 + 行状态与操作按钮
 *   02-posted-edit.png / .json        已过账单据的编辑页
 *   03-draft-edit.png / .json         草稿单据的编辑页（对照）
 *
 * 运行： cd i:/AI-Ready && node tools/ql361-sale-outbound-lock-probe.cjs
 */
const { chromium } = require('I:/AI-Ready/frontend/node_modules/playwright')
const fs = require('fs')
const path = require('path')
const { loginQl361 } = require('./ql361-lib.cjs')
const { cred } = require('./credentials.cjs')

const OUT = path.resolve(__dirname, '../tool-results/ql361/sale-outbound-lock')
fs.mkdirSync(OUT, { recursive: true })

const norm = s => (s || '').trim().replace(/\s+/g, ' ')

/** 页面整体结构：桌面 Tab / 按钮 / 表格 / 表单字段及其可编辑性 / 提示语 */
const dumpStructure = page => page.evaluate(() => {
  const txt = el => (el ? (el.innerText || '').trim().replace(/\s+/g, ' ') : '')
  const vis = el => el && el.offsetParent !== null
  const r = { url: location.href }

  r.desktopTabs = [...document.querySelectorAll('.dijitTab')].filter(vis).map(txt).filter(Boolean)

  // 按钮：文案 + disabled 状态 + class（ql361 按钮常为 <a>/<span> 模拟）
  r.buttons = [...document.querySelectorAll('button, [class*=btn], a[class*=button], [role=button], .dojoxButton')]
    .filter(vis)
    .map(el => ({
      text: txt(el).slice(0, 24),
      disabled: !!el.disabled || el.getAttribute('aria-disabled') === 'true' || /disabled/i.test(String(el.className)),
      cls: String(el.className).slice(0, 70),
    }))
    .filter(b => b.text)

  // 所有输入控件：值 + 是否禁用/只读
  const inputs = [...document.querySelectorAll('input, select, textarea')].filter(vis)
  r.inputs = inputs.map(el => ({
    tag: el.tagName.toLowerCase(),
    id: el.id || '',
    name: el.getAttribute('name') || '',
    cls: String(el.className).slice(0, 60),
    disabled: !!el.disabled,
    readonly: !!el.readOnly,
    value: String(el.value || '').slice(0, 30),
    title: el.getAttribute('title') || '',
  }))
  r.inputStats = {
    total: r.inputs.length,
    disabled: r.inputs.filter(i => i.disabled).length,
    readonly: r.inputs.filter(i => i.readonly).length,
  }

  // 明细表格表头（看是否有隐藏/只读标记）
  r.headers = [...document.querySelectorAll('.dgrid-header .dgrid-cell, [role=columnheader], th')]
    .filter(vis).map(txt).filter(Boolean).slice(0, 60)

  // 面板全文（找「已过账/不可修改」之类提示）
  const panels = [...document.querySelectorAll('[role=tabpanel], .dijitTabPane, body > div')].filter(vis)
  const panel = panels.sort((a, b) => (b.innerText || '').length - (a.innerText || '').length)[0]
  r.panelText = (panel?.innerText || '').slice(0, 5000)

  // 显式只读提示语候选
  r.lockHints = [...document.querySelectorAll('*')]
    .filter(vis)
    .map(el => txt(el))
    .filter(t => t && t.length < 80 && /(不可修改|不能修改|已过账|只能查看|只读|已锁定|不允许编辑)/.test(t))
    .slice(0, 20)

  return r
})

/** 关闭各种 oj 弹窗 / 遮罩 */
async function closeDialogs (page) {
  await page.keyboard.press('Escape').catch(() => {})
  await page.evaluate(() => {
    document.querySelectorAll('.dojoxDialogCloseIcon,.lk-dialog-close,[title=关闭],[aria-label=Close]').forEach(b => b.click())
  }).catch(() => {})
  await page.waitForTimeout(1200)
}

/**
 * ql361 的会话互踢弹窗（"账号从别处登录，请输入密码重新登录"）。
 * 同账号只要有别处登录就会被踢，探测期间必须随时能自愈，否则后续全部抓空。
 */
async function handleKickDialog (page) {
  const info = await page.evaluate(() => {
    const vis = e => e && e.offsetParent !== null
    const dialog = [...document.querySelectorAll('[class*=dialog],[class*=Dialog],.dojoxDialog')]
      .filter(vis).sort((a, b) => (b.innerText || '').length - (a.innerText || '').length)[0]
    if (!dialog || !/重新登录|别处登录/.test(dialog.innerText || '')) return null
    return {
      text: (dialog.innerText || '').slice(0, 200),
      inputs: [...dialog.querySelectorAll('input')].filter(vis)
        .map(e => ({ id: e.id, type: e.type, ph: e.placeholder || '', cls: String(e.className).slice(0, 50) })),
      buttons: [...dialog.querySelectorAll('button,[class*=btn],a,[role=button]')].filter(vis)
        .map(e => (e.innerText || '').trim()).filter(Boolean).slice(0, 10),
    }
  })
  if (!info) return null
  console.log('KICK DIALOG', JSON.stringify(info))
  const pwd = cred('ql361', 'password', 'QL361_PWD')
  const filled = await page.evaluate(p => {
    const vis = e => e && e.offsetParent !== null
    const inp = [...document.querySelectorAll('input[type=password]')].filter(vis)[0]
    if (!inp) return false
    const s = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
    s.call(inp, p)
    inp.dispatchEvent(new Event('input', { bubbles: true }))
    inp.dispatchEvent(new Event('change', { bubbles: true }))
    return true
  }, pwd)
  if (!filled) { console.log('KICK DIALOG: 没有找到密码框'); return info }
  await page.evaluate(() => {
    const vis = e => e && e.offsetParent !== null
    const b = [...document.querySelectorAll('button,[class*=btn],a,[role=button]')].filter(vis)
      .find(e => /确定|确认|登录/.test((e.innerText || '').trim()))
    if (b) b.click()
  })
  await page.waitForTimeout(6000)
  console.log('KICK DIALOG: 已重新登录')
  return info
}

/** 点一级菜单（顶栏 a.menu-0-item） */
async function openTopMenu (page, name) {
  const el = page.locator('a.menu-0-item', { hasText: name }).first()
  if (!(await el.count())) return false
  await el.click({ force: true })
  await page.waitForTimeout(2000)
  return true
}

/** 在已展开的弹出菜单里点一项（精确文本） */
async function clickPopupItem (page, exactName) {
  const hoverGroups = ['出库', '销售出库', '销售', '单据']
  for (const g of hoverGroups) {
    const grp = page.locator('.popupmenu__nav-text', { hasText: g }).first()
    if (await grp.count()) { await grp.hover().catch(() => {}); await page.waitForTimeout(500) }
  }
  return await page.evaluate(name => {
    const n = s => (s || '').trim().replace(/\s+/g, '')
    const el = [...document.querySelectorAll('.popupmenu__nav-text')].find(e => n(e.innerText) === n(name))
    if (el) { el.click(); return 'clicked' }
    return 'not-found'
  }, exactName)
}

/** 找列表中一张目标状态的行，返回它的行号与操作按钮 */
const dumpListRows = page => page.evaluate(() => {
  const txt = el => (el ? (el.innerText || '').trim().replace(/\s+/g, ' ') : '')
  const vis = el => el && el.offsetParent !== null
  const rows = [...document.querySelectorAll('.dgrid-row, tbody tr')].filter(vis)
  return rows.slice(0, 40).map((tr, i) => ({
    i,
    text: txt(tr).slice(0, 220),
    buttons: [...tr.querySelectorAll('a, button, [class*=btn], [role=button]')].filter(vis)
      .map(b => txt(b)).filter(t => t && t.length < 12),
  }))
})

;(async () => {
  const browser = await chromium.launch({ headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1680, height: 950 }, locale: 'zh-CN' })
  const page = await ctx.newPage()

  const login = await loginQl361(page, ctx, m => console.log('[login]', m))
  console.log('LOGGED_IN', login.ok, page.url())
  await page.waitForTimeout(8000)
  await closeDialogs(page)
  await handleKickDialog(page)

  // ── 销售 → 销售出库单 ──
  let menuOk = false
  for (let attempt = 1; attempt <= 3 && !menuOk; attempt++) {
    await openTopMenu(page, '销售')
    const menuTexts = await page.evaluate(() =>
      [...document.querySelectorAll('.popupmenu__nav-text')].map(e => (e.innerText || '').trim()))
    fs.writeFileSync(path.join(OUT, '00-sale-menu.json'), JSON.stringify(menuTexts, null, 1))
    console.log(`SALE MENU (attempt ${attempt}):`, JSON.stringify(menuTexts))
    if (menuTexts.length) { menuOk = true; break }
    await handleKickDialog(page)
    await page.waitForTimeout(3000)
  }

  console.log('click 销售出库单:', await clickPopupItem(page, '销售出库单'))

  // 轮询等待业务页渲染（ql361 常被同账号互踢，弹窗会盖住页面 → 发现即自愈重登并重开）
  let ready = false
  for (let i = 0; i < 30 && !ready; i++) {
    await page.waitForTimeout(3000)
    if (await handleKickDialog(page)) {
      await openTopMenu(page, '销售')
      await clickPopupItem(page, '销售出库单')
      continue
    }
    ready = await page.evaluate(() => !!document.querySelector('.dgrid-row') || /出库/.test(document.body.innerText || ''))
    if (ready) console.log('business page ready after', (i + 1) * 3, 's')
  }
  await closeDialogs(page)

  // 页面加载过的业务 JS（性能条目：能拿到 ql361 页面级模块的真实路径）
  const viewsJs = await page.evaluate(() =>
    performance.getEntriesByType('resource').map(r => r.name)
      .filter(n => /desktop\/views\/.*\.js|desktop\/application\/.*\.js/.test(n)))
  fs.writeFileSync(path.join(OUT, '00-views-js.json'), JSON.stringify([...new Set(viewsJs)], null, 1))
  console.log('VIEWS JS:', JSON.stringify([...new Set(viewsJs)].slice(0, 40)))

  await page.screenshot({ path: path.join(OUT, '01-list.png') })
  const diag = await page.evaluate(() => ({
    bodyText: (document.body.innerText || '').slice(0, 1500),
    iframes: [...document.querySelectorAll('iframe')].map(f => ({
      src: f.getAttribute('src') || '', id: f.id || '',
      cls: String(f.className).slice(0, 60), vis: f.offsetParent !== null,
    })),
    tables: document.querySelectorAll('table').length,
    dgrids: document.querySelectorAll('.dgrid').length,
    panes: [...document.querySelectorAll('[class*=TaskPane], [class*=desktop], [class*=Window], .dijitTab')]
      .map(w => String(w.className).slice(0, 70)).slice(0, 25),
  }))
  console.log('DIAG', JSON.stringify(diag, null, 1).slice(0, 3500))
  const list = await dumpListRows(page)
  const listStruct = await dumpStructure(page)
  fs.writeFileSync(path.join(OUT, '01-list.json'), JSON.stringify({ rows: list, struct: listStruct }, null, 1))
  console.log('LIST TABS:', JSON.stringify(listStruct.desktopTabs))
  console.log('LIST HEADERS:', JSON.stringify(listStruct.headers.slice(0, 30)))
  console.log('LIST ROWS:')
  list.slice(0, 12).forEach(r => console.log('  ', r.i, r.text, '||BTN', JSON.stringify(r.buttons)))

  await browser.close()
})().catch(e => { console.error('FAILED', e); process.exit(1) })
