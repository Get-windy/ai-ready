#!/usr/bin/env node
/**
 * 菜单层模块门 · 实机验证（2026-09-27）
 *
 * 要钉死的是一条新的过滤④：菜单 `menu_code` →（`sys_module_permission` 最长前缀、
 * 同长取 sort 小）→ 模块 → 该租户是否已开通 → 未开通则该菜单不下发。
 * 口径必须与接口层的 `ModuleEntitlementInterceptor` 完全一致（同一份实现：
 * `cn.aiedge.base.security.ModuleEntitlementResolver`）。
 *
 * 覆盖五条（**纯只读**，不写任何业务数据）：
 *   ① 基线：平台超管 + 系统租户（admin / tenantId=1）走早退分支 → 菜单树里**有** system:* 节点。
 *      没有这一条，下面「少了 system」就不构成证据（可能本来就一个都没有）。
 *   ② 门生效：同一个超管，只把 tenantId 换成 2（非系统租户）→ 走主流程，
 *      租户 2 未开通 system ⇒ 树里**不得有任何**归属 system 模块的节点，且节点数确实缩水。
 *      这条同时验证了 resolver 的「显式按 tenantId 读，不叠加会话租户过滤」——
 *      若叠加了，会话租户=1 会读到租户 1 的 14 个模块（含 system），门就静默失效。
 *   ③ 不变量（最重要，独立于具体数据）：整棵树里凡是能派生出模块的节点，
 *      该模块必须在「该租户已开通集合」内。用租户 2 的非超管账号（e2e_hr_t2）验，
 *      因为它同时受过滤①（权限码）与过滤④约束。
 *   ④ 剪枝：任何 `menuType=0`（目录）节点都不允许 children 为空 ——
 *      空目录是「分组标题在、点开什么都没有」的来源，必须被剪掉。
 *   ⑤ 不误伤：租户 2 的非超管 + tenant-admin 树非空（导航没被过滤④整块打没）。
 *
 * 用法：node tools/verify-menu-module-gate.cjs
 */
const { execFileSync } = require('child_process')
const path = require('path')

const REPO = path.resolve(__dirname, '..')
const PORT = process.env.PORT || '5655'
const BASE = process.env.BASE || `http://localhost:${PORT}/api`

const ADMIN = { u: 'admin', p: 'admin123', t: '系统租户' }
const TENANT2 = { u: 'e2e_hr_t2', p: 'admin123', t: 'E2E验收租户2' }
const T2 = 2

let pass = 0, fail = 0
const ok = (n, c, e = '') => {
  if (c) { pass++; console.log(`  [PASS] ${n}${e ? ' — ' + e : ''}`) }
  else { fail++; console.log(`  [FAIL] ${n}${e ? ' — ' + e : ''}`) }
}
const section = (t) => console.log(`\n${t}`)

// ── 取数（复用 tools/sql.cjs，避免引入新的依赖）──
function sqlRows(stmt) {
  const out = execFileSync('node', [path.join(REPO, 'tools', 'sql.cjs'), stmt],
    { cwd: REPO, encoding: 'utf8', maxBuffer: 8 * 1024 * 1024 })
  const lines = out.replace(/\r/g, '').split('\n').map(l => l.trim()).filter(Boolean)
  if (lines.length < 2) return []
  return lines.slice(1)
    .filter(l => !/^-+$/.test(l) && !/^\(\d+ rows?\)$/.test(l))
    .map(l => l.split(' | ').map(c => (c === 'null' ? null : c)))
}

const rules = sqlRows(`SELECT module_code, permission_prefix FROM sys_module_permission
  WHERE deleted = 0 ORDER BY length(permission_prefix) DESC, sort ASC NULLS LAST, permission_prefix`)
  .map(([moduleCode, prefix]) => ({ moduleCode, prefix: prefix.trim() }))

const moduleCodes = (tenantId) => new Set(
  sqlRows(`SELECT module_code FROM sys_tenant_module
    WHERE tenant_id = ${tenantId} AND deleted = 0 AND status = 0
      AND (expire_time IS NULL OR expire_time > now())`).map(r => r[0]))

/** 与 Java 侧 ModuleEntitlementResolver#resolveModule 同口径（忽略大小写、最长前缀优先）。 */
function resolveModule(menuCode) {
  if (!menuCode) return null
  const code = menuCode.trim().toUpperCase()
  for (const r of rules) {
    if (code.startsWith(r.prefix.toUpperCase())) return r.moduleCode
  }
  return null
}

/** 与 Java 侧 isModuleOpen 同口径：精确命中，或开通记录里写的是更细的码（sale:order → sale）。 */
function isModuleOpen(validCodes, moduleCode) {
  if (validCodes.has(moduleCode)) return true
  const p = moduleCode + ':'
  for (const v of validCodes) if (v && v.startsWith(p)) return true
  return false
}

function flatten(tree, acc = []) {
  for (const n of tree || []) { acc.push(n); flatten(n.children, acc) }
  return acc
}

async function req(method, p, { token, headers = {}, body } = {}) {
  const res = await fetch(BASE + p, {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...headers,
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  const text = await res.text()
  let json = null
  try { json = JSON.parse(text) } catch { /* 非 JSON */ }
  return { status: res.status, json, text }
}

async function login(user) {
  const cap = await req('GET', '/auth/captcha')
  if (!cap.json?.data?.img) throw new Error(`验证码接口异常: ${cap.text.slice(0, 200)}`)
  const code = [...Buffer.from(cap.json.data.img.split(',')[1], 'base64').toString('utf8')
    .matchAll(/<text[^>]*>([^<]+)<\/text>/g)].map(m => m[1]).join('')
  const res = await req('POST', '/auth/login', {
    body: {
      username: user.u, password: user.p, tenantName: user.t,
      captcha: code, captchaKey: cap.json.data.uuid,
    },
  })
  const token = res.json?.data?.token || res.json?.data?.accessToken
  if (!token) throw new Error(`${user.u} 登录失败: ${res.text.slice(0, 300)}`)
  return token
}

const mega = (clientType, tenantId, token) =>
  req('GET', `/menu/user/mega/${clientType}?tenantId=${tenantId}`, { token })

/** 遍历树：返回归属了模块、但该模块不在租户开通集合里的节点（= 模块门漏拦）。 */
function violatedNodes(tree, validCodes) {
  return flatten(tree).filter(n => {
    const m = resolveModule(n.menuCode)
    return m !== null && !isModuleOpen(validCodes, m)
  })
}

function emptyDirs(tree) {
  return flatten(tree).filter(n => Number(n.menuType) === 0 && !(n.children && n.children.length))
}

;(async () => {
  console.log(`验证目标: ${BASE}`)
  console.log(`前缀规则 ${rules.length} 条；租户 1 开通 ${moduleCodes(1).size} 个模块；租户 ${T2} 开通 ${moduleCodes(T2).size} 个`)

  const adminToken = await login(ADMIN)
  const t2Token = await login(TENANT2)
  console.log(`登录成功: admin（超管） / ${TENANT2.u}（租户 ${T2} 非超管）`)

  // ══ ① 基线：系统租户 + 超管 → 早退分支，不受模块门影响 ══
  section('① 基线：admin + tenantId=1 + system-admin（早退分支）')
  const base = await mega('system-admin', 1, adminToken)
  const baseTree = base.json?.data || []
  const baseNodes = flatten(baseTree)
  const baseSystem = baseNodes.filter(n => resolveModule(n.menuCode) === 'system')
  ok('接口 200 且树非空', base.status === 200 && baseNodes.length > 0,
    `status=${base.status}, 节点=${baseNodes.length}`)
  ok('基线树里存在归属 system 模块的节点（否则「少了它」不构成证据）',
    baseSystem.length > 0, `system 节点=${baseSystem.length}`)

  // ══ ② 门生效：同一超管，只换 tenantId=2（非系统租户，未开通 system）══
  // 对比基线取「库里 system-admin 客户端的候选菜单数」而不是上面那棵树：
  // 早退分支返回的是 tenant-admin + system-admin 的合集（口径不同，不能直接比大小）。
  const systemAdminCandidates = Number(sqlRows(`SELECT count(*) FROM sys_menu
    WHERE client_type = 'system-admin' AND deleted = 0 AND status = 1 AND visible = 1`)[0][0])
  section(`② 门生效：admin + tenantId=${T2} + system-admin（走主流程）`)
  const t2TreeRes = await mega('system-admin', T2, adminToken)
  const t2Tree = t2TreeRes.json?.data || []
  const t2Nodes = flatten(t2Tree)
  const leaked = violatedNodes(t2Tree, moduleCodes(T2))
  ok('接口 200', t2TreeRes.status === 200, `status=${t2TreeRes.status}`)
  ok(`树里没有任何归属 system 模块的节点（租户 ${T2} 未开通 system）`,
    leaked.length === 0,
    leaked.length ? `漏拦 ${leaked.length} 条: ${leaked.slice(0, 5).map(n => n.menuCode).join(', ')}` : '')
  ok('节点数确实比「system-admin 候选菜单数」缩水（证明门上真的在动，而不只是恰好没数据）',
    t2Nodes.length < systemAdminCandidates, `候选=${systemAdminCandidates} → 租户${T2}=${t2Nodes.length}`)
  ok('剪枝：树里没有「目录节点但 children 为空」的空壳',
    emptyDirs(t2Tree).length === 0,
    emptyDirs(t2Tree).length ? `空目录: ${emptyDirs(t2Tree).map(n => n.menuCode).join(', ')}` : '')

  // ══ ③ 不变量：租户 2 非超管导航里，凡能派生模块的节点，模块都必须已开通 ══
  section(`③ 不变量：${TENANT2.u} + tenantId=${T2} + tenant-admin`)
  const t2NavRes = await mega('tenant-admin', T2, t2Token)
  const t2Nav = t2NavRes.json?.data || []
  const t2NavNodes = flatten(t2Nav)
  const navLeaked = violatedNodes(t2Nav, moduleCodes(T2))
  ok('接口 200 且导航非空（过滤④不能把整块导航打没）',
    t2NavRes.status === 200 && t2NavNodes.length > 0,
    `status=${t2NavRes.status}, 节点=${t2NavNodes.length}`)
  ok('【不变量】所有可派生模块的菜单，其模块都已在租户开通集合内',
    navLeaked.length === 0,
    navLeaked.length ? `违反 ${navLeaked.length} 条: ${navLeaked.slice(0, 5).map(n => `${n.menuCode}→${resolveModule(n.menuCode)}`).join(', ')}` : '')
  ok('剪枝：导航里没有空目录',
    emptyDirs(t2Nav).length === 0,
    emptyDirs(t2Nav).length ? `空目录: ${emptyDirs(t2Nav).map(n => n.menuCode).join(', ')}` : '')

  // ══ ④ 不变量：同一租户的超管视角（无权限码过滤）也要满足同一不变量 ══
  section(`④ 不变量（超管视角）：admin + tenantId=${T2} + tenant-admin`)
  const adminNavRes = await mega('tenant-admin', T2, adminToken)
  const adminNav = adminNavRes.json?.data || []
  const adminLeaked = violatedNodes(adminNav, moduleCodes(T2))
  ok('接口 200', adminNavRes.status === 200, `status=${adminNavRes.status}`)
  ok('【不变量】超管视角同样没有「模块未开通」的菜单',
    adminLeaked.length === 0,
    adminLeaked.length ? `违反 ${adminLeaked.length} 条: ${adminLeaked.slice(0, 5).map(n => n.menuCode).join(', ')}` : '')

  // ══ ⑤ 不误伤：已开通模块的菜单不得被模块门整块挡掉 ══
  // 期望值只按**父链完整、能进树**的菜单算（孤儿菜单本来就到不了导航，
  // 拿它当期望会产生假失败 —— tenant-admin 里就有一条 system:menu 挂在
  // system-admin 客户端的分组下，属孤儿）。
  section(`⑤ 不误伤：租户 ${T2} 已开通模块的菜单仍在导航里（超管视角）`)
  const tenantAdminRows = sqlRows(`SELECT id, parent_id, menu_code FROM sys_menu
    WHERE client_type = 'tenant-admin' AND deleted = 0 AND status = 1 AND visible = 1`)
  const menuById = new Map(tenantAdminRows.map(([id, parentId, code]) => [id, { parentId, code }]))
  const reachable = (id) => {
    let cur = menuById.get(id), hop = 0
    while (cur && hop++ < 64) {
      if (cur.parentId === '0') return true
      cur = menuById.get(cur.parentId)
    }
    return false
  }
  const expected = {}   // 模块 → 库里父链完整的 tenant-admin 菜单数
  for (const [id, , code] of tenantAdminRows) {
    const m = resolveModule(code)
    if (m && reachable(id)) expected[m] = (expected[m] || 0) + 1
  }
  const present = {}
  for (const n of flatten(adminNav)) {
    const m = resolveModule(n.menuCode)
    if (m) present[m] = (present[m] || 0) + 1
  }
  for (const mod of [...moduleCodes(T2)].sort()) {
    if (!expected[mod]) continue
    ok(`已开通模块「${mod}」的菜单未被误伤`, (present[mod] || 0) > 0,
      `库里可进树 ${expected[mod]} 条 → 导航 ${present[mod] || 0} 条`)
  }

  console.log(`\n===== 结果：PASS ${pass} / FAIL ${fail} =====`)
  process.exit(fail ? 1 : 0)
})().catch(e => { console.error('脚本异常:', e.message); process.exit(2) })
