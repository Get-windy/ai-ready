/* 有效权限总览（2026-09-28 期二）端到端验证
 *
 * 覆盖：
 *   A. 「按角色」视图：真实角色（SYSTEM_ADMIN，783 项权限）的五维清单能渲染、计数与接口一致
 *   B. 入口链路：角色管理列表 →「有效权限」/「有效权限总览」→ 隐藏路由页面
 *   C. 「按用户」视图：逐角色聚合能出角色构成表，且每条权限标注「来自哪个角色」
 *   D. 非超管账号可用（e2e_hr_ta = SYSTEM_ADMIN）；用户视图缺 role:view 时降级不白屏
 *
 * 运行：node tools/e2e-effective-permission.cjs
 *   FE=http://localhost:5656  vite 开发服务器
 *   BE_PORT=5691              后端（`tools/run-second-instance.sh` 起的第二实例）
 *
 * vite 的 /api 固定代理到 5655，因此这里用 Playwright 精确前缀把前端的 /api 请求
 * 转发到 BE_PORT（必须带 FE 前缀精确匹配；写成裸的通配会把 /src/api 下的模块请求也劫持）。
 */
const http = require('http')
const fs = require('fs')

const FE = process.env.FE || 'http://localhost:5656'
const PORT = Number(process.env.BE_PORT || 5691)
const SHOTS = 'I:/AI-Ready/tool-results/effective-permission'
if (!fs.existsSync(SHOTS)) fs.mkdirSync(SHOTS, { recursive: true })

function apiReq(method, p, body, token) {
  return new Promise((resolve, reject) => {
    const data = body == null ? null : JSON.stringify(body)
    const r = http.request({
      hostname: 'localhost', port: PORT, path: '/api' + p, method,
      headers: {
        'Content-Type': 'application/json',
        ...(data ? { 'Content-Length': Buffer.byteLength(data) } : {}),
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
      },
    }, res => {
      const chunks = []
      res.on('data', c => chunks.push(c))
      res.on('end', () => {
        const buf = Buffer.concat(chunks).toString('utf8')
        try { resolve(JSON.parse(buf)) } catch { resolve({ raw: buf, status: res.statusCode }) }
      })
    })
    r.on('error', reject)
    if (data) r.write(data)
    r.end()
  })
}

async function doLogin(username, password) {
  const cap = await apiReq('GET', '/auth/captcha')
  const code = [...Buffer.from(cap.data.img.split(',')[1], 'base64').toString('utf8')
    .matchAll(/<text[^>]*>([^<]+)<\/text>/g)].map(m => m[1]).join('')
  const res = await apiReq('POST', '/auth/login', {
    username, password, tenantName: '系统租户', captcha: code, captchaKey: cap.data.uuid,
  })
  const token = res?.data?.token || res?.data?.accessToken
  if (!token) throw new Error(`登录失败(${username}): ` + JSON.stringify(res).slice(0, 200))
  return token
}

const results = []
function check(name, ok, detail = '') {
  results.push({ name, ok })
  console.log(`${ok ? '✅' : '❌'} ${name}${detail ? ' — ' + detail : ''}`)
}

async function main() {
  const { chromium } = require('I:/AI-Ready/frontend/node_modules/playwright')

  // 后端先自检：接口通不通决定了后面 UI 的判读
  const token = await doLogin('e2e_hr_ta', 'admin123')
  const roleList = await apiReq('GET', '/role/list', null, token)
  const roles = roleList?.data || []
  const sysAdmin = roles.find(r => r.roleCode === 'SYSTEM_ADMIN')
  if (!sysAdmin) throw new Error('找不到 SYSTEM_ADMIN 角色')
  const api = await apiReq('GET', `/role/${sysAdmin.id}/effective-permission`, null, token)
  check('接口：SYSTEM_ADMIN 有效功能权限 = 783', api?.data?.permissions?.length === 783,
    `实得 ${api?.data?.permissions?.length}`)

  const browser = await chromium.launch({ headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1680, height: 950 }, locale: 'zh-CN' })
  const page = await ctx.newPage()

  const consoleErrors = []
  page.on('pageerror', e => consoleErrors.push('[pageerror] ' + (e.message || '').slice(0, 200)))
  page.on('console', m => { if (m.type() === 'error') consoleErrors.push('[console] ' + m.text().slice(0, 200)) })
  // 写请求留痕：弹窗「只看不点确认」必须一条 copy-from 都不发
  const writeRequests = []
  page.on('request', r => {
    if (r.method() !== 'GET' && /copy-from/.test(r.url())) writeRequests.push(`${r.method()} ${r.url()}`)
  })

  await page.route(`${FE}/api/**`, async (route) => {
    const target = route.request().url().replace(`${FE}/api/`, `http://localhost:${PORT}/api/`)
    try { await route.continue({ url: target }) } catch { await route.abort() }
  })

  const setToken = async (t) => {
    await page.evaluate(([tk]) => {
      localStorage.setItem('token', tk)
      localStorage.setItem('access_token', tk)
      localStorage.setItem('tenantId', '1')
      localStorage.setItem('tenantName', '系统租户')
      localStorage.setItem('userTenants', JSON.stringify([{ id: 1, tenantName: '系统租户' }]))
    }, [t])
  }

  await page.goto(`${FE}/login`, { waitUntil: 'domcontentloaded' })
  await setToken(token)

  // ── A. 入口链路：角色管理列表 →「有效权限总览」 ──
  console.log('\n=== A. 入口链路（角色管理 → 有效权限总览） ===')
  await page.goto(`${FE}/md/staff-role`, { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(3500)
  const headerBtn = page.locator('button:has-text("有效权限总览")')
  check('角色管理页头有「有效权限总览」按钮', (await headerBtn.count()) > 0)
  const rowBtnCount = await page.locator('button:has-text("有效权限")').count()
  check('表格行操作有「有效权限」按钮', rowBtnCount > 0, `count=${rowBtnCount}`)
  await headerBtn.first().click()
  await page.waitForTimeout(3000)
  check('点击后进入隐藏路由 /system/role/effective', page.url().includes('/system/role/effective'), page.url())
  const titleOk = (await page.locator('text=回答「配完之后到底生效什么」').count()) > 0
  check('页面标题区渲染', titleOk)
  await page.screenshot({ path: `${SHOTS}/ui-01-entry.png`, fullPage: false })

  // ── B. 「按角色」视图（带 roleId 直进） ──
  console.log('\n=== B. 按角色视图 ===')
  await page.goto(`${FE}/system/role/effective?roleId=${sysAdmin.id}`, { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(3500)
  const body = await page.locator('body').innerText()
  check('显示角色名（系统管理员）', body.includes('系统管理员'))
  check('六张概览卡渲染（有效功能权限/可见菜单/单据类型/数据可见范围/敏感字段规则/继承的角色）',
    ['有效功能权限', '可见菜单', '单据类型', '数据可见范围', '敏感字段规则', '继承的角色']
      .every(t => body.includes(t)))
  const permCardOk = /783/.test(body)
  check('「有效功能权限」卡片值 = 783', permCardOk)
  check('五个维度区块标题齐全', ['有效功能权限（783 项）', '可见菜单（0 个）', '单据类型权限（5 类）',
    '逐对象数据范围规则（0 条）', '字段级（敏感信息保护）规则（0 条）'].every(t => body.includes(t)),
    body.match(/有效功能权限（\d+ 项）/)?.[0] || '')
  check('无继承时提示「不继承任何角色」', body.includes('不继承任何角色'))
  check('权限清单有来源筛选（本角色 / 继承）', body.includes('只看继承来的') || body.includes('继承 0'))
  const tableCount = await page.locator('.ant-table').count()
  check('五张明细表渲染', tableCount >= 5, `tables=${tableCount}`)
  await page.screenshot({ path: `${SHOTS}/ui-02-role-view.png`, fullPage: true })

  // 过滤交互：全选 → 继承（应为 0 行）
  const inheritRadio = page.locator('.ant-radio-button-wrapper:has-text("继承 0")').first()
  if (await inheritRadio.count()) {
    await inheritRadio.click()
    await page.waitForTimeout(600)
    const emptyCount = await page.locator('.ant-table-placeholder').count()
    check('切到「继承 0」后明细表为空态', emptyCount > 0, `placeholders=${emptyCount}`)
  }

  // ── C. 「按用户」视图（超管账号，验逐角色聚合的正常路径） ──
  console.log('\n=== C. 按用户视图（admin） ===')
  const adminToken = await doLogin('admin', 'admin123')
  await setToken(adminToken)
  const users = await apiReq('GET', '/user/page?pageNum=1&pageSize=50&username=e2e_hr_ta', null, adminToken)
  const target = (users?.data?.records || [])[0]
  if (!target) throw new Error('找不到 e2e_hr_ta 用户')
  await page.goto(`${FE}/system/role/effective?userId=${target.id}`, { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(4000)
  const body2 = await page.locator('body').innerText()
  check('用户视图渲染（账号/直接角色）', body2.includes('e2e_hr_ta') && body2.includes('直接角色'))
  check('角色构成表列出 SYSTEM_ADMIN', body2.includes('SYSTEM_ADMIN'))
  check('卡片显示有效功能权限 783', /783/.test(body2))
  check('权限条目标注来源「来自：」', body2.includes('来自：'))
  await page.screenshot({ path: `${SHOTS}/ui-03-user-view.png`, fullPage: true })

  check('A–C 全程无 console error / pageerror', consoleErrors.length === 0,
    consoleErrors.slice(0, 3).join(' | '))

  // ── D. 非超管账号下的用户视图降级（缺 tenant-admin:role:view → 403） ──
  // 本段**故意**触发一次 403（该账号的 SYSTEM_ADMIN 未被授予 role:view），
  // 因此下面的 console 断言只要求「除这条预期报错外没有别的错」。
  console.log('\n=== D. 非超管账号的用户视图降级 ===')
  const errorsBeforeD = consoleErrors.length
  await setToken(token)
  await page.goto(`${FE}/system/role/effective?userId=${target.id}`, { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(3500)
  const body3 = await page.locator('body').innerText()
  check('缺 role:view 时给出明确提示而非白屏',
    body3.includes('用户角色加载失败') || body3.includes('无法逐角色聚合') || body3.includes('角色构成'),
    body3.slice(0, 80).replace(/\n/g, ' '))
  const hasContent = (await page.locator('.eff-cards, .ant-descriptions').count()) > 0
  check('降级后页面主体仍在（未白屏）', hasContent)
  await page.screenshot({ path: `${SHOTS}/ui-04-user-degraded.png`, fullPage: true })

  const dErrors = consoleErrors.slice(errorsBeforeD).filter(e => !/role-ids|403/.test(e))
  check('D 段除预期的 role-ids 403 外无其它报错', dErrors.length === 0, dErrors.slice(0, 2).join(' | '))

  // ── E. 「复制权限」入口（期三）：只验弹窗内容与预览，**不真的复制** ──
  console.log('\n=== E. 复制权限弹窗（只看不点确认） ===')
  await page.goto(`${FE}/md/staff-role`, { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(3000)
  const copyBtns = page.locator('button:has-text("复制权限")')
  check('行操作出现「复制权限」按钮（SYSTEM_ADMIN 有 assign-permission 码）',
    (await copyBtns.count()) > 0, `count=${await copyBtns.count()}`)
  if (await copyBtns.count()) {
    await copyBtns.first().click()
    await page.waitForTimeout(1200)
    const modalText = await page.locator('.ant-modal-body').first().innerText().catch(() => '')
    check('弹窗说明了覆盖语义与复制范围',
      modalText.includes('整体覆盖') && modalText.includes('不复制')
      && modalText.includes('单据类型权限'),
      modalText.replace(/\n/g, ' ').slice(0, 90))
    // 选一个源角色 → 应出现量化预览
    await page.locator('.ant-modal-body .ant-select').first().click()
    await page.waitForTimeout(900)
    const opts = page.locator('.ant-select-item-option')
    check('源角色下拉有候选', (await opts.count()) > 0, `options=${await opts.count()}`)
    if (await opts.count()) {
      await opts.first().click()
      await page.waitForTimeout(1800)
      const summary = await page.locator('.copy-modal__summary').count()
      const summaryText = summary ? await page.locator('.copy-modal__summary').first().innerText() : ''
      check('选中源角色后给出「本次实际复制 N 项」预览',
        summary > 0 && /本次实际复制/.test(summaryText),
        summaryText.replace(/\n/g, ' ').slice(0, 90))
    }
    // 关闭：优先点右上角 X（页脚按钮可能被下拉浮层挡住），不行再按 Esc
    const closeX = page.locator('.ant-modal-close').first()
    if (await closeX.count()) await closeX.click({ force: true })
    else await page.keyboard.press('Escape')
    await page.waitForTimeout(800)
    // antd 关闭后 DOM 仍在（只是隐藏），故按可见性判定
    check('关闭后弹窗不可见', (await page.locator('.ant-modal-body:visible').count()) === 0)
    check('全程未发起 copy-from 写请求（只看了弹窗）', writeRequests.length === 0,
      writeRequests.join(' | '))
  }
  await page.screenshot({ path: `${SHOTS}/ui-05-copy-modal.png`, fullPage: false })

  // ── F. 菜单挂载（迁移 V11.539.0）：设置 → 系统设置 → 有效权限总览 ──
  console.log('\n=== F. 菜单挂载与菜单生成的路由 ===')
  const mega = await apiReq('GET', '/menu/user/mega/tenant-admin?tenantId=1', null, token)
  const tree = mega?.data || mega
  const findMenu = (nodes, id) => {
    for (const n of nodes || []) {
      if (String(n.id) === String(id)) return n
      const hit = findMenu(n.children, id)
      if (hit) return hit
    }
    return null
  }
  const node = findMenu(Array.isArray(tree) ? tree : [], 80628)
  check('菜单树（tenant-admin 客户端）里出现「有效权限总览」80628', !!node,
    node ? '' : `顶层节点 ${Array.isArray(tree) ? tree.length : 'n/a'}`)
  if (node) {
    check('挂在「系统设置」(61201) 下且 path = set/role-effective',
      String(node.parentId) === '61201' && node.path === 'set/role-effective',
      `parentId=${node.parentId} path=${node.path}`)
    check('client_type / menu_level / module_code 口径正确（tenant-admin / 0 / settings）',
      node.clientType === 'tenant-admin' && Number(node.menuLevel) === 0 && node.moduleCode === 'settings',
      `${node.clientType} / ${node.menuLevel} / ${node.moduleCode}`)
  }
  // 菜单生成的路由能不能真的打开（这一步同时验证「菜单 → 动态路由」整条链）
  // ⚠️ 必须先「热启动」一次：动态路由由菜单接口异步注入，直接以冷启动打开某个菜单路径时
  //    路由还没注册，只能落到 catch-all（这是全站既有行为，非本页特有问题，见下面的对照项）。
  await page.goto(`${FE}/`, { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(4000)
  // 诊断用：把客户端路由表里与本页/对照页相关的条目打出来（判断是「路径没生成」还是「组件没解析到」）
  const routeDump = await page.evaluate(() => {
    const app = document.querySelector('#app').__vue_app__
    const router = app?.config?.globalProperties?.$router
    if (!router) return ['<拿不到 router 实例>']
    return router.getRoutes()
      .filter(r => /role-effective|organization|role\/effective/.test(String(r.path)))
      .map(r => `${r.path} :: ${String(r.name)}`)
  }).catch(e => ['<evaluate 失败: ' + e.message + '>'])
  console.log('     路由表:', JSON.stringify(routeDump))
  await page.goto(`${FE}/set/role-effective`, { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(3500)
  const bodyF = await page.locator('body').innerText()
  check('热启动后进 /set/role-effective 能渲染该页（菜单已生成路由）',
    bodyF.includes('有效权限总览') && bodyF.includes('查看方式'),
    bodyF.replace(/\n/g, ' ').slice(0, 100))
  check('未带参数时给出「先选一个角色」空态', bodyF.includes('先在上方选择一个角色'))
  // 说明（不写成断言）：同父节点的 80627「组织架构」对本用户**故意不可见** ——
  // 它的 menu_code 是权限码前缀 `tenant-admin:department`，而 SYSTEM_ADMIN 一条
  // `tenant-admin:department:*` 都没有 ⇒ 被「过滤① 权限码派生菜单可见性」挡掉。
  // 本页的 menu_code（`set:role-effective`）不撞任何权限码，故走 fail-open 恒可见。
  const ctrlTree = await apiReq('GET', '/menu/user/mega/tenant-admin?tenantId=1', null, token)
  const has80627 = JSON.stringify(ctrlTree?.data || ctrlTree).includes('"80627"')
  console.log(`     （对照：80627「组织架构」对本用户可见 = ${has80627}，`
    + '预期 false —— 该菜单的 menu_code 撞了权限码前缀，被权限码派生过滤挡掉）')
  await page.screenshot({ path: `${SHOTS}/ui-06-menu-route.png`, fullPage: false })

  await browser.close()

  const failed = results.filter(r => !r.ok)
  console.log(`\n通过 ${results.length - failed.length} / ${results.length}`)
  if (failed.length) {
    console.log('失败项: ' + failed.map(f => f.name).join('; '))
    process.exitCode = 1
  }
}

main().catch((e) => { console.error('脚本异常:', e); process.exit(1) })
