/*
 * 预置角色保护验证（2026-09-27）
 *
 * 需求：预置角色（is_system=1）**除系统级超级管理员外，任何人不得修改/删除**。
 * 实现：RoleServiceImpl.assertPresetRoleEditable —— 在 update / delete 入口拦截。
 *
 * 本脚本用三组对照验证（缺任一组都无法证明结论）：
 *   A 超管改预置角色        → 应**成功**（超管不受限）
 *   B 非超管改预置角色      → 应 **403 且提示「预置角色…仅系统级超级管理员可修改」**
 *   C 非超管改**非预置**角色 → 应**成功**（证明 B 的拦截来自「预置」判定，而非权限不足）
 *   D 非超管删预置角色      → 应 403
 *
 * 用法：node tools/verify-preset-role-protection.cjs   （需后端 5655 在跑）
 */
const http = require('http')
const { execFileSync } = require('child_process')
const PSQL = 'C:/Program Files/PostgreSQL/18/bin/psql.exe'
const PGENV = { ...process.env, PGPASSWORD: 'devuser123' }
const FE = 'http://localhost:5655'

function q(sql) {
  return execFileSync(PSQL, ['-h', 'localhost', '-p', '5432', '-U', 'devuser', '-d', 'devdb', '-t', '-A', '-c', sql],
    { env: PGENV, encoding: 'utf8' }).trim()
}
function req(method, path, body, token) {
  return new Promise((resolve, reject) => {
    const data = body ? JSON.stringify(body) : null
    const headers = { 'Content-Type': 'application/json' }
    if (token) headers['Authorization'] = 'Bearer ' + token
    if (data) headers['Content-Length'] = Buffer.byteLength(data)
    const r = http.request({ hostname: 'localhost', port: 5655, path: '/api' + path, method, headers },
      res => { let s = ''; res.on('data', c => s += c); res.on('end', () => resolve({ status: res.statusCode, body: s })) })
    r.on('error', reject); if (data) r.write(data); r.end()
  })
}
async function login(username, password) {
  const cap = await req('GET', '/auth/captcha')
  const full = JSON.parse(cap.body)
  const code = [...Buffer.from(full.data.img.split(',')[1], 'base64').toString('utf8')
    .matchAll(/<text[^>]*>([^<]+)<\/text>/g)].map(m => m[1]).join('')
  const lg = await req('POST', '/auth/login', {
    username, password, tenantName: '系统租户', captcha: code, captchaKey: full.data.uuid,
  })
  let token = null
  try { token = JSON.parse(lg.body).data?.token } catch {}
  return { status: lg.status, token, body: lg.body.slice(0, 120) }
}
let pass = 0, fail = 0
function check(desc, ok, detail) {
  console.log(`${ok ? '✅' : '❌'} ${desc}${detail ? ' → ' + detail : ''}`)
  ok ? pass++ : fail++
}

// 注意：雪花 id 必须用**字符串**。JS 的 Number 只有 53 位精度，
//   `2300000000000000003` 会被截断成 `2300000000000000000`，操作到不存在的 id，
//   表现为「保护好像没生效」（本仓有专门记忆 js-bigint-precision-fix）。
const PRESET_ID = '2300000000000000003'   // 销售员（is_system=1）
const NORMAL_ID = '2099000000000009031'   // E2E_T2_ADMIN（is_system=0）

;(async () => {
  const presetName = q(`select role_name from sys_role where id=${PRESET_ID}`)
  const normalName = q(`select role_name from sys_role where id=${NORMAL_ID}`)
  console.log(`预置角色样本: id=${PRESET_ID} 「${presetName}」（is_system=${q(`select is_system from sys_role where id=${PRESET_ID}`)}）`)
  console.log(`普通角色样本: id=${NORMAL_ID} 「${normalName}」（is_system=${q(`select is_system from sys_role where id=${NORMAL_ID}`)}）\n`)

  const admin = await login('admin', 'admin123')
  check('超管登录', admin.status === 200 && admin.token, `HTTP ${admin.status}`)
  const nonAdmin = await login('e2e_hr_ta', 'admin123')
  check('非超管登录(e2e_hr_ta / SYSTEM_ADMIN)', nonAdmin.status === 200 && !!nonAdmin.token, `HTTP ${nonAdmin.status} ${nonAdmin.token ? '' : nonAdmin.body}`)

  if (admin.token) {
    // ── A 超管改预置角色 → 应成功 ──
    const r = await req('PUT', `/role/${PRESET_ID}`, { id: PRESET_ID, roleName: presetName, scope: 'TENANT' }, admin.token)
    check('【A】超管修改预置角色 → 允许', r.status === 200, `HTTP ${r.status} ${r.body.slice(0, 80)}`)
  }
  if (nonAdmin.token) {
    // ── B 非超管改预置角色 → 应 403 ──
    const r = await req('PUT', `/role/${PRESET_ID}`, { id: PRESET_ID, roleName: presetName, scope: 'TENANT' }, nonAdmin.token)
    check('【B】非超管修改预置角色 → 拒绝', r.status === 403 || (r.status >= 400 && /预置角色/.test(r.body)),
      `HTTP ${r.status} ${r.body.slice(0, 110)}`)

    // ── C 非超管改非预置角色 → 应成功（对照组）──
    const r2 = await req('PUT', `/role/${NORMAL_ID}`, { id: NORMAL_ID, roleName: normalName, scope: 'TENANT' }, nonAdmin.token)
    check('【C】非超管修改普通角色 → 允许（对照组成立）', r2.status === 200, `HTTP ${r2.status} ${r2.body.slice(0, 80)}`)

    // ── D 非超管删预置角色 → 应 403 ──
    const r3 = await req('DELETE', `/role/${PRESET_ID}`, null, nonAdmin.token)
    check('【D】非超管删除预置角色 → 拒绝', r3.status === 403 || (r3.status >= 400 && /预置角色/.test(r3.body)),
      `HTTP ${r3.status} ${r3.body.slice(0, 110)}`)
  }

  // 数据未被改动
  const after = q(`select role_name from sys_role where id=${PRESET_ID}`)
  check('预置角色数据未被改动', after === presetName, `${presetName} → ${after}`)

  console.log(`\n===== 结果：${pass} 通过 / ${fail} 失败 =====`)
  process.exit(fail > 0 ? 1 : 0)
})().catch(e => { console.error('ERR', e.message); process.exit(1) })
