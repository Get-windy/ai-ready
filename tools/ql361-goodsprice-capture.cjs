/**
 * ql361 余额类报表参数抓取（只读）
 *
 * 抓包已确认：所有余额报表都走 `cc.erp.bll.report.reportmanager.getdatalist`，
 * 靠 `conditionparam.pageid` 区分是哪张报表（例：batchwarndays_alarm）。
 * 本脚本点开财务报表页，把每张报表的**完整参数**记下来，
 * 供同步引擎直接复现（拿资金余额 / 库存余额 / 应收应付余额）。
 *
 * 只读：只点菜单、只看页面自己发出的查询请求，不点任何保存/提交/生成凭证按钮。
 *
 * 运行：
 *   python tools/ql361-cookie-export.py
 *   NODE_PATH=I:/AI-Ready/frontend/node_modules node tools/ql361-report-capture.cjs
 */
const fs = require('fs')
const path = require('path')
const { chromium } = require('playwright')

const OUT = path.join(__dirname, 'out')
fs.mkdirSync(OUT, { recursive: true })
const sleep = ms => new Promise(r => setTimeout(r, ms))
const COOKIES = JSON.parse(fs.readFileSync(path.join(OUT, 'ql361-cookies.json'), 'utf-8'))

// 先点「财务」，再点「采购」「资料」里的报表/资料页
const MENUS = ['资料']
// 报表与余额相关（保守：只点明确的只读页）
const WANT = ['商品价格管理']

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
    if (m.startsWith('CC.ERP.BLL.API.MessageServer')) return   // 心跳噪音
    let post = r.postData() || ''
    if (post.startsWith('__postdata=')) post = decodeURIComponent(post.slice(11))
    api.push({ method: m, post: post.slice(0, 2500) })
  })

  await page.goto('https://22stable.ql361.com/desktop.html', { waitUntil: 'domcontentloaded', timeout: 60000 })
  await sleep(12000)
  console.log('已进入应用')

  const reports = []
  for (const menu of MENUS) {
    // ⚠️ 必须用 locator 的真实点击：Dojo 菜单靠 mousedown/mouseover 触发，
    //    在 page.evaluate 里直接 el.click() **不会展开菜单**（实测拿到 0 项）。
    // ⚠️ 必须用 hover —— 诊断实测：click 展开 0 项，hover 才能展开（Dojo 菜单）
    // ⚠️ 展开序列实测（见 tools/ql361-menu-debug.cjs 的诊断输出）：
    //    单独 click → 0 项；单独 hover → 19 项；**先 click 激活再 hover 最稳**。
    const mi = page.locator('a.menu-0-item', { hasText: menu }).first()
    const ok0 = await mi.click({ force: true }).then(() => true).catch(() => false)
    if (!ok0) { console.log(`菜单 ${menu} 未找到`); continue }
    await sleep(1200)
    await page.keyboard.press('Escape').catch(() => {})
    await sleep(600)
    await mi.hover({ force: true }).catch(() => {})
    await sleep(2500)

    // 展开分组
    for (let i = 0; i < 4; i++) {
      const labels = await page.evaluate(() =>
        [...new Set([...document.querySelectorAll('.popupmenu__nav-text')].map(e => (e.innerText || '').trim()).filter(Boolean))])
      for (const g of labels) {
        await page.locator('.popupmenu__nav-text', { hasText: g }).first().hover({ force: true }).catch(() => {})
        await sleep(150)
      }
      await sleep(400)
    }

    const items = await page.evaluate(() =>
      [...new Set([...document.querySelectorAll('.popupmenu__nav-text')]
        .map(e => (e.innerText || '').trim().replace(/\s+/g, ' ')).filter(Boolean))])
    const todo = items.filter(t => WANT.some(w => t.includes(w)))
    console.log(`\n【${menu}】目标页 ${todo.length} 个: ${todo.join(' | ')}`)

    for (const label of todo) {
      const before = api.length
      await page.evaluate(t => {
        const el = [...document.querySelectorAll('.popupmenu__nav-text')]
          .find(e => (e.innerText || '').trim().replace(/\s+/g, ' ') === t)
        if (el) el.click()
      }, label).catch(() => {})
      await sleep(7000)

      const got = api.slice(before).filter(c => c.method.includes('getdatalist') ||
        c.method.includes('getlist') || c.method.includes('Report'))
      console.log(`  ▶ ${label}  → ${got.length} 个查询`)
      got.forEach(g => {
        const pid = (g.post.match(/"pageid":"([^"]+)"/) || [, ''])[1]
        console.log(`      ${g.method.split('.').pop()}  pageid=${pid || '-'}`)
        if (pid || g.method.includes('getdatalist')) reports.push({ label, ...g })
      })

      // 关掉刚开的标签，别越开越多
      await page.evaluate(() => {
        const tabs = [...document.querySelectorAll('.dijitTab')]
        tabs.slice(1).forEach(t => { const c = t.querySelector('.dijitTabCloseButton,[class*=Close]'); if (c) c.click() })
      }).catch(() => {})
      await sleep(900)
    }
    await page.keyboard.press('Escape').catch(() => {})
    await sleep(600)
  }

  const p = path.join(OUT, 'ql361-goodsprice-calls.json')
  fs.writeFileSync(p, JSON.stringify({ reports, all: api }, null, 1), 'utf-8')
  console.log(`\n已写出 ${p}（报表 ${reports.length} 条 / 全部请求 ${api.length} 条）`)
  await browser.close()
})()
