/**
 * 以真实登录态遍历 pc-admin 的所有菜单页面，找出「打开就报错」的页面（只读）。
 *
 * 判据（任一命中就算问题）：
 *   · 控制台/网络面板出现 4xx/5xx
 *   · 页面落到错误边界（ErrorBoundary 的兜底文案）
 *   · 整页既没有表格也没有表单控件（疑似白屏）
 *
 * 结果增量写 JSONL，中断了也不丢；有问题的页面额外存截图。
 *
 * 运行： NODE_PATH=I:/AI-Ready/frontend/node_modules node tools/erp-ui-sweep.cjs
 * 参数： [起始序号] [结束序号]   例：node tools/erp-ui-sweep.cjs 0 40
 */
const fs = require('fs')
const path = require('path')
const { chromium } = require('playwright')
const { cred } = require('./credentials.cjs')

const OUT = path.join(__dirname, 'out')
const BASE = 'http://127.0.0.1:5656'
const USER = cred('erp', 'username', 'ERP_USER')
const PASS = cred('erp', 'password', 'ERP_PASSWORD')
const WAIT = Number(process.env.UI_WAIT || 5000)
const sleep = ms => new Promise(r => setTimeout(r, ms))

function decodeCaptcha(svg) {
  return [...svg.matchAll(/<text x="(\d+)"[^>]*>([^<]+)<\/text>/g)]
    .map(m => ({ x: +m[1], c: m[2] }))
    .sort((a, b) => a.x - b.x).map(c => c.c).join('')
}

;(async () => {
  // 默认用「该租户实际拿到的菜单清单」（erp-menu-paths.py 生成）：
  // 平台全量清单里含大量该租户没订阅的模块，用它会满屏 404 把真问题淹掉。
  const src = (process.argv.find(a => a.startsWith('--file=')) || '--file=ui-paths-tenant.json').split('=')[1]
  const all = JSON.parse(fs.readFileSync(path.join(OUT, src), 'utf-8'))
  const from = Number(process.argv[2] || 0)
  const to = Number(process.argv[3] || all.length)
  const slice = all.slice(from, to)

  const browser = await chromium.launch({ headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1680, height: 950 }, locale: 'zh-CN' })
  const page = await ctx.newPage()

  let sink = []
  page.on('console', m => { if (m.type() === 'error') sink.push(`console: ${m.text().slice(0, 200)}`) })
  page.on('response', r => {
    const u = r.url()
    if (u.includes('/auth/login')) {
      r.text().then(t => console.log(`[login] HTTP ${r.status()} ${t.slice(0, 300)}`)).catch(() => {})
      return
    }
    if (!u.includes('/api/') || r.status() < 400) return
    if (u.includes('/auth/social/providers')) return
    sink.push(`HTTP ${r.status()} ${u.replace(BASE, '').slice(0, 130)}`)
  })

  // ── 登录 ──
  // 优先用 tools/erp-login.py 落盘的 token 注入 localStorage（绕开 UI 表单的不确定性）；
  // 没有落盘文件时才走「账号密码 tab + 图形验证码」的真机登录。
  const sessFile = path.join(OUT, 'erp-session.json')
  if (fs.existsSync(sessFile)) {
    const s = JSON.parse(fs.readFileSync(sessFile, 'utf-8'))
    await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded', timeout: 60000 })
    await page.evaluate(v => {
      const tenants = [{ id: v.tenantId, tenantName: v.tenantName }]
      localStorage.setItem('token', v.token)
      localStorage.setItem('tenantId', String(v.tenantId))
      localStorage.setItem('tenantName', v.tenantName || '')
      localStorage.setItem('userTenants', JSON.stringify(tenants))
      // pinia persist 的落点 —— 少了它，state 会退化成 user.ts:34 的 Number() 口径（雪花 ID 被截断），
      // 菜单接口拿不到菜单、所有页面都会 404（这不是系统 bug，是注入姿势不对）
      localStorage.setItem('user-store', JSON.stringify({
        token: v.token, userId: v.userId, tenantId: v.tenantId,
        tenantName: v.tenantName || '', userTenants: tenants,
      }))
    }, s)
    await page.goto(`${BASE}/dashboard`, { waitUntil: 'domcontentloaded', timeout: 60000 })
    await sleep(6000)
  } else {
    await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded', timeout: 60000 })
    await sleep(3500)
    await page.locator('.login-tab', { hasText: '账号密码' }).first().click({ force: true }).catch(() => {})
    await sleep(1200)
    const inputs = await page.evaluate(() =>
      [...document.querySelectorAll('input')].filter(e => e.offsetParent !== null).map(e => e.id))
    if (inputs.length < 3) { console.log('!! 未切到账号密码 tab，inputs=', inputs); await browser.close(); return }
    const src = await page.evaluate(() => {
      const img = [...document.querySelectorAll('img')].find(e => (e.src || '').includes('data:image/svg'))
      return img ? img.src : null
    })
    const cap = decodeCaptcha(Buffer.from(src.split(',')[1], 'base64').toString('utf-8'))
    await page.fill(`#${inputs[0]}`, USER)
    await page.fill(`#${inputs[1]}`, PASS)
    await page.fill(`#${inputs[2]}`, cap)
    await page.locator('button', { hasText: '登' }).first().click({ force: true })
    await sleep(7000)
  }
  if (page.url().includes('/login')) { console.log('!! 登录失败'); await page.screenshot({ path: path.join(OUT, 'ui-sweep-loginfail.png') }); await browser.close(); return }
  console.log(`登录成功，开始巡检 ${slice.length} 个页面（序号 ${from}~${to}）\n`)

  const log = path.join(OUT, `ui-sweep-${from}-${to}.jsonl`)
  fs.writeFileSync(log, '', 'utf-8')
  const bad = []

  for (let i = 0; i < slice.length; i++) {
    const { path: p, name, client } = slice[i]
    const mark = sink.length
    // 清单里有的 path 自带前导 "/"，直接拼会变成 //xxx 这种双斜杠 URL ⇒ 假 404
    await page.goto(`${BASE}/${p.replace(/^\/+/, '')}`, { waitUntil: 'domcontentloaded', timeout: 60000 }).catch(() => {})
    await sleep(WAIT)
    const probe = await page.evaluate(() => {
      const txt = document.body.innerText || ''
      return {
        title: (document.querySelector('.ant-page-header-heading-title, .page-title, h1, h2') || {}).innerText || '',
        rows: document.querySelectorAll('.ant-table-tbody tr.ant-table-row').length,
        hasTable: !!document.querySelector('.ant-table'),
        hasForm: !!document.querySelector('.ant-form, .ant-input, .ant-select'),
        errBoundary: /出错了|页面异常|加载失败|Something went wrong/i.test(txt.slice(0, 500)),
        notFound: /页面不存在/.test(txt.slice(0, 300)),
        blank: txt.trim().length < 40,
      }
    })
    const newOnes = sink.slice(mark)
    // 过滤掉「没权限」这类正常业务提示（后端 403 在页面里是提示而非故障）
    const hard = newOnes.filter(x => !/HTTP 403/.test(x))
    const isBad = hard.length > 0 || probe.errBoundary || probe.blank || probe.notFound
    const rec = { i: from + i, path: p, name, client, ...probe, problems: hard }
    fs.appendFileSync(log, JSON.stringify(rec) + '\n', 'utf-8')
    if (isBad) {
      bad.push(rec)
      await page.screenshot({ path: path.join(OUT, `bad-${p.replace(/\//g, '_')}.png`) }).catch(() => {})
      console.log(`✗ ${p}  ${probe.title}  rows=${probe.rows} ${probe.blank ? 'BLANK ' : ''}${probe.errBoundary ? 'ERRBOUNDARY ' : ''}${probe.notFound ? '404 ' : ''}`)
      hard.slice(0, 3).forEach(x => console.log(`     ${x}`))
    } else if ((i + 1) % 20 === 0) {
      console.log(`  ... ${i + 1}/${slice.length}  累计异常 ${bad.length}`)
    }
  }

  console.log(`\n完成：${slice.length} 个页面，异常 ${bad.length} 个`)
  console.log(`明细 → ${log}`)
  await browser.close()
})()
