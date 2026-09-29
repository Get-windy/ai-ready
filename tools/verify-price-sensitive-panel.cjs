/**
 * 「价格与敏感信息」面板的 UI 复验（2026-09-29）。
 *
 * 验证什么：
 *   ① 角色权限页左侧导航出现了第 3 组「价格与敏感信息」；
 *   ② 该组渲染出 4 个分组、12 个业务开关；
 *   ③ 其中 11 个带「未生效」徽标（`sale:price:edit` 是唯一被消费的）；
 *   ④ 全程无 console error、无 4xx/5xx（专治"文案渲染了但接口 403/500"）。
 *
 * 运行：
 *   NODE_PATH=I:/AI-Ready/frontend/node_modules node tools/verify-price-sensitive-panel.cjs
 * 产物： tools/out/ui-price-panel.png、tools/out/ui-price-panel-report.json
 *
 * 注意：共享账号会被并行会话的 sa-token 互踢，表现为登录后立刻跳回 /login ——
 * 脚本对登录做了 2 次重试，仍失败就明确报错，不静默当"通过"。
 */
const fs = require('fs')
const path = require('path')
const { chromium } = require('playwright')
const { cred } = require('./credentials.cjs')

const OUT = path.join(__dirname, 'out')
const BASE = process.env.ERP_BASE || 'http://127.0.0.1:5656'
const USER = cred('erp', 'username', 'ERP_USER')
const PASS = cred('erp', 'password', 'ERP_PASSWORD')
const sleep = ms => new Promise(r => setTimeout(r, ms))

const EXPECT_NAV = '价格与敏感信息'
const EXPECT_GROUPS = 4
const EXPECT_ROWS = 12
const EXPECT_STALE = 11

/** 从 SVG 文本里按 x 顺序还原验证码 */
function decodeCaptcha(svg) {
  const chars = [...svg.matchAll(/<text x="(\d+)"[^>]*>([^<]+)<\/text>/g)]
    .map(m => ({ x: +m[1], c: m[2] }))
    .sort((a, b) => a.x - b.x)
  return chars.map(c => c.c).join('')
}

async function readCaptcha(page, timeout = 20000) {
  // 两个 tab 各有一张验证码图，且未激活的那个只是 v-show 隐藏 —— 必须挑**可见**的那张，
  // 否则解出来的是另一个表单的验证码，提交必 401，而且完全不报错。
  // 图是异步取的（/auth/captcha），所以要等它真的出现，不能读完就算。
  // 注意：waitForFunction 的签名是 (fn, arg, options) —— 超时必须放**第三**个参数，
  // 放第二个会被当成 arg，超时静默退回默认 30s。
  await page.waitForFunction(
    () => [...document.querySelectorAll('img')]
      .some(e => (e.src || '').includes('data:image/svg') && e.offsetParent !== null),
    null,
    { timeout },
  )
  const src = await page.evaluate(() => {
    const img = [...document.querySelectorAll('img')]
      .filter(e => (e.src || '').includes('data:image/svg') && e.offsetParent !== null)[0]
    return img ? img.src : null
  })
  if (!src) throw new Error('找不到可见的验证码图片')
  return decodeCaptcha(Buffer.from(src.split(',')[1], 'base64').toString('utf-8'))
}

async function login(page) {
  // 登录页偶发：/auth/captcha 慢到 7s 才回，或验证码图根本没渲染。
  // 重试 3 轮，每轮重新加载页面（比死等更可靠）。
  for (let attempt = 1; attempt <= 3; attempt++) {
    await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded', timeout: 60000 })
    // 必须等 tab 真的渲染出来再点 —— 早期版本用 .catch(() => {}) 把点击异常吞了，
    // 结果停在「手机号登录」tab 却拿手机号表单去提交，症状是两次 console 401 而没有任何异常。
    await page.waitForSelector('button.login-tab', { timeout: 30000 })
    await page.locator('button.login-tab', { hasText: '账号密码' }).first().click({ force: true })
    await page.waitForFunction(
      () => [...document.querySelectorAll('button.login-tab')]
        .some(e => e.innerText.trim() === '账号密码' && e.className.includes('is-active')),
      null,
      { timeout: 15000 },
    )
    await page.waitForSelector('#form_item_username', { state: 'visible', timeout: 15000 })

    let cap
    try {
      cap = await readCaptcha(page, 12000)
    } catch {
      console.log(`  (第 ${attempt} 轮没取到验证码图，重载页面)`)
      continue
    }
    await page.fill('#form_item_username', USER)
    await page.fill('#form_item_password', PASS)
    await page.fill('#form_item_captcha', cap)
    // 注意：不能用 hasText:'登' —— 那个会命中「手机号登录」这个 tab 按钮（含「登」字），
    // 点了等于没提交表单，表现是「没有任何登录请求、URL 停在 /login」，很容易被误判成被互踢。
    await page.locator('form:visible button[type="submit"]').first().click()
    await sleep(6000)
    if (!page.url().includes('/login')) return true
    console.log(`  (第 ${attempt} 轮登录未通过，重试)`)
  }
  return false
}

;(async () => {
  const browser = await chromium.launch({ headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1680, height: 950 }, locale: 'zh-CN' })
  const page = await ctx.newPage()

  const problems = []
  const failedStatus = []
  page.on('console', m => {
    // /auth/social/providers 未登录时必 401，属既有预期噪音，不算问题
    if (m.type() === 'error' && !m.text().includes('401')) {
      problems.push(`console: ${m.text().slice(0, 200)}`)
    }
  })
  page.on('response', r => {
    const u = r.url()
    if (!u.includes('/api/')) return
    if (u.includes('/auth/social/providers')) return
    if (r.status() >= 400) failedStatus.push(`HTTP ${r.status()} ${u.replace(BASE, '').slice(0, 140)}`)
  })

  const result = { base: BASE, ok: false, steps: [], nav: [], counts: {}, stale: 0, problems, failedStatus }

  let logged = false
  for (let i = 0; i < 2 && !logged; i++) logged = await login(page)
  result.steps.push({ login: logged })
  if (!logged) {
    await page.screenshot({ path: path.join(OUT, 'ui-price-panel-login-fail.png') }).catch(() => {})
    result.problems.push('登录失败（可能是并行会话互踢）')
    fs.writeFileSync(path.join(OUT, 'ui-price-panel-report.json'), JSON.stringify(result, null, 1), 'utf-8')
    console.log(JSON.stringify(result, null, 1))
    await browser.close()
    process.exit(1)
  }

  // ── ① 进入权限页 ──
  // 默认走「角色列表 → 设置权限」的真实链路；设 ROLE_ID 时直接深链，
  // 用于对比"不同租户的角色看到的权限池不一样"（见报告里的 tenant_id 错位问题）。
  const ROLE_ID = process.env.ROLE_ID
  if (ROLE_ID) {
    await page.goto(`${BASE}/system/role/permission/${ROLE_ID}`, { waitUntil: 'domcontentloaded', timeout: 60000 })
    await sleep(8000)
  } else {
    await page.goto(`${BASE}/md/staff-role`, { waitUntil: 'domcontentloaded', timeout: 60000 })
    await sleep(5000)
    result.counts.roleRows = await page.evaluate(() =>
      document.querySelectorAll('.ant-table-tbody tr.ant-table-row').length)
    const btn = page.locator('button, a', { hasText: '设置权限' }).first()
    if (!(await btn.count())) throw new Error('角色列表里找不到「设置权限」按钮')
    await btn.click({ force: true })
    await sleep(6000)
  }
  result.steps.push({ url: page.url(), roleId: ROLE_ID || '(from list)' })
  if (!page.url().includes('/system/role/permission/')) {
    throw new Error(`没进权限页，实际 URL=${page.url()}`)
  }

  // ── ② 左侧导航应有 5 项，且含「价格与敏感信息」 ──
  result.nav = await page.evaluate(() =>
    [...document.querySelectorAll('.settings-layout__tab')].map(e => (e.innerText || '').trim()))
  result.steps.push({ navHasPrice: result.nav.some(t => t.includes(EXPECT_NAV)) })

  // ── ③ 点进该组，数分组/开关/未生效徽标 ──
  await page.locator('.settings-layout__tab', { hasText: EXPECT_NAV }).first().click()
  await sleep(3000)
  result.counts.groups = await page.evaluate(() =>
    document.querySelectorAll('.price-panel__group').length)
  result.counts.rows = await page.evaluate(() =>
    document.querySelectorAll('.price-panel__row').length)
  result.stale = await page.evaluate(() =>
    document.querySelectorAll('.price-panel__stale').length)
  result.missingAlert = await page.evaluate(() => {
    const e = document.querySelector('.price-panel__missing')
    return e ? e.innerText.trim().slice(0, 400) : null
  })
  result.rowLabels = await page.evaluate(() =>
    [...document.querySelectorAll('.price-panel__row-label')].map(e => e.innerText.trim()))
  result.checkedCount = await page.evaluate(() => {
    const t = document.body.innerText.match(/已选\s*(\d+)\s*项权限/)
    return t ? Number(t[1]) : null
  })

  await page.screenshot({ path: path.join(OUT, 'ui-price-panel.png'), fullPage: true }).catch(() => {})

  // ── ④ 判定 ──
  const checks = {
    navHasPrice: result.steps.find(s => 'navHasPrice' in s)?.navHasPrice === true,
    groups: result.counts.groups === EXPECT_GROUPS,
    rows: result.counts.rows === EXPECT_ROWS,
    stale: result.stale === EXPECT_STALE,
    noConsoleError: problems.length === 0,
    noFailedRequest: failedStatus.length === 0,
  }
  result.checks = checks
  result.ok = Object.values(checks).every(Boolean)
  fs.writeFileSync(path.join(OUT, 'ui-price-panel-report.json'), JSON.stringify(result, null, 1), 'utf-8')
  console.log(JSON.stringify(result, null, 1))
  console.log(result.ok ? '\n通过：价格与敏感信息面板 6/6' : '\n未通过，见上方 checks')
  await browser.close()
  process.exit(result.ok ? 0 : 1)
})().catch(async err => {
  console.log('!! 脚本异常：' + err.message)
  process.exit(1)
})
