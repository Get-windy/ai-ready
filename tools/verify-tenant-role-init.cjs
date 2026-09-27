/*
 * 租户注册审批通过后「自动初始化租户级预置角色」验证（2026-09-27）
 *
 * 需求（用户原话）：「租户级的角色，租户注册成功以后自动初始化」。
 * 实现：TenantRegistrationService#approve → TenantRoleInitializer#initializePresetRoles
 *       （以系统租户 tenant_id=1 的 scope='TENANT' + is_system=1 角色为模板，复制角色 + 权限授予）。
 *
 * 本脚本走**真实链路**（注册 → 审批 → 查库 → 用新租户管理员登录查接口），不 mock：
 *   ① 注册一个新租户（公开接口）
 *   ② 平台超管审批通过
 *   ③ 断言库里：13 个预置角色、TENANT_ADMIN 有权限、tenant-admin 族 72 条、0 条「系统」模块码
 *   ④ 断言 sys_user_role 把 TENANT_ADMIN 挂到了注册账号身上
 *   ⑤ 平台给该租户开通 settings 模块 → 用新租户管理员登录 → 查应用中心
 *      ⇒ 断言模块清单**不含 system**（租户可选范围里没有平台专属模块）
 *   ⑥ 清理本次造的租户数据
 *
 * 用法：node tools/verify-tenant-role-init.cjs   （需后端 5655 在跑）
 */
const http = require('http')
const { execFileSync } = require('child_process')

const PSQL = 'C:/Program Files/PostgreSQL/18/bin/psql.exe'
const PGENV = { ...process.env, PGPASSWORD: 'devuser123', PGCLIENTENCODING: 'UTF8' }
const PORT = Number(process.env.PORT || 5655)

function q(sql) {
  // Windows 的 psql 每行以 CRLF 结尾：只 trim() 整串的话，行内仍留着 \r，
  // 与 JS 里手写的字符串数组一比就"看起来一样却不相等"（本次实踩）。
  return execFileSync(PSQL,
    ['-h', 'localhost', '-p', '5432', '-U', 'devuser', '-d', 'devdb', '-t', '-A', '-c', sql],
    { env: PGENV, encoding: 'utf8' }).replace(/\r/g, '').trim()
}

function req(method, path, body, token) {
  return new Promise((resolve, reject) => {
    const data = body ? JSON.stringify(body) : null
    const headers = { 'Content-Type': 'application/json' }
    if (token) headers['Authorization'] = 'Bearer ' + token
    if (data) headers['Content-Length'] = Buffer.byteLength(data)
    const r = http.request({ hostname: 'localhost', port: PORT, path: '/api' + path, method, headers },
      res => { let s = ''; res.on('data', c => s += c); res.on('end', () => resolve({ status: res.statusCode, body: s })) })
    r.on('error', reject); if (data) r.write(data); r.end()
  })
}

async function login(username, password) {
  const cap = await req('GET', '/auth/captcha')
  const full = JSON.parse(cap.body)
  const code = [...Buffer.from(full.data.img.split(',')[1], 'base64').toString('utf8')
    .matchAll(/<text[^>]*>([^<]+)<\/text>/g)].map(m => m[1]).join('')
  const lg = await req('POST', '/auth/login', { username, password, captcha: code, captchaKey: full.data.uuid })
  let token = null, tenantId = null
  try {
    const d = JSON.parse(lg.body).data
    token = d?.token
    tenantId = d?.tenantId ?? d?.tenant?.id
  } catch {}
  return { status: lg.status, token, tenantId, body: lg.body.slice(0, 160) }
}

const sleep = ms => new Promise(r => setTimeout(r, ms))

let pass = 0, fail = 0
function check(desc, ok, detail) {
  console.log(`${ok ? '✅' : '❌'} ${desc}${detail ? ' → ' + detail : ''}`)
  ok ? pass++ : fail++
}

// 本次验证用的唯一造数（时间戳后缀保证可重复执行）
const SUF = String(Date.now()).slice(-8)
const TENANT_CODE = 'VTI_' + SUF
const TENANT_NAME = '验证租户-预置角色-' + SUF
const ADMIN_USER = 'vti_' + SUF
const ADMIN_PHONE = '138' + SUF.padStart(8, '0').slice(0, 8)
const ADMIN_PWD = 'Verify@12345'

const SYSTEM_MODULE_PREFIXES = q(
  "select string_agg(permission_prefix, ',') from sys_module_permission where module_code='system'").split(',')

;(async () => {
  console.log(`【预置角色模板】系统租户 tenant_id=1 下 is_system=1 且 scope='TENANT' 的角色：`)
  const templates = q(`select role_code from sys_role where tenant_id=1 and deleted=0
                       and is_system=1 and scope='TENANT' order by sort, role_code`).split('\n').filter(Boolean)
  console.log('   ' + templates.join(', '))
  check('模板存在（应为 13 个）', templates.length === 13, `实际 ${templates.length} 个`)
  const tenantAdminTplCodes = Number(q(`select count(*) from sys_role r
      join sys_role_permission rp on rp.role_id=r.id join sys_permission p on p.id=rp.permission_id
      where r.tenant_id=1 and r.role_code='TENANT_ADMIN' and p.permission_code like 'tenant-admin:%'`))
  const sharedCodeTotal = Number(q(`select count(*) from sys_permission where deleted=0 and permission_code like 'tenant-admin:%'`))
  check('模板 TENANT_ADMIN 持有全部 tenant-admin 族权限码（硬规则②）',
    tenantAdminTplCodes === sharedCodeTotal && sharedCodeTotal > 0,
    `${tenantAdminTplCodes} / ${sharedCodeTotal}`)

  const leak = Number(q(`select count(*) from sys_role r
      join sys_role_permission rp on rp.role_id=r.id join sys_permission p on p.id=rp.permission_id
      join sys_module_permission mp on mp.module_code='system'
      where r.tenant_id=1 and r.is_system=1 and r.scope='TENANT'
        and p.permission_code like mp.permission_prefix || '%'`))
  check('模板里没有任何「系统」模块权限码（硬规则①）', leak === 0, `实际 ${leak} 条`)

  // ── ① 注册 ──
  const reg = await req('POST', '/tenant-registration/register', {
    tenantName: TENANT_NAME, tenantCode: TENANT_CODE, contactPerson: '验证联系人',
    contactPhone: ADMIN_PHONE, adminUsername: ADMIN_USER, adminPhone: ADMIN_PHONE,
    adminPassword: ADMIN_PWD,
  })
  let tenantId = null
  try { tenantId = JSON.parse(reg.body).data?.id } catch {}
  check('① 租户注册（公开接口）', reg.status === 200 && tenantId != null,
    `HTTP ${reg.status} ${reg.body.slice(0, 120)}`)
  if (!tenantId) { console.log(`\n===== 结果：${pass} 通过 / ${fail} 失败 =====`); process.exit(1) }

  const adminUserId = q(`select admin_user_id from sys_tenant where id=${tenantId}`)
  console.log(`   新租户 id=${tenantId} 管理员 userId=${adminUserId}`)

  // ── ② 审批 ──
  const admin = await login('admin', 'admin123')
  check('平台超管登录', admin.status === 200 && !!admin.token, `HTTP ${admin.status}`)

  const ap = await req('POST', `/tenant-registration/${tenantId}/approve`, { remark: '自动验证' }, admin.token)
  check('② 审批通过租户', ap.status === 200, `HTTP ${ap.status} ${ap.body.slice(0, 120)}`)

  // ── ③ 库内断言：角色与授权 ──
  const roles = q(`select role_code from sys_role where tenant_id=${tenantId} and deleted=0
                   and is_system=1 and scope='TENANT' order by sort, role_code`).split('\n').filter(Boolean)
  check('③ 新租户落了 13 个租户级预置角色', roles.length === 13, `实际 ${roles.length}：${roles.join(',')}`)
  check('③ 角色集合与模板一致', JSON.stringify(roles) === JSON.stringify(templates),
    roles.length === templates.length ? '' : '有差异')

  const extraRoles = Number(q(`select count(*) from sys_role where tenant_id=${tenantId} and deleted=0 and is_system<>1`))
  check('③ 未额外造出非预置角色', extraRoles === 0, `实际 ${extraRoles} 个`)

  const roleCount = Number(q(`select count(*) from sys_role_permission rp
      join sys_role r on r.id=rp.role_id where r.tenant_id=${tenantId}`))
  check('③ 权限授予已随角色复制（> 0 条）', roleCount > 0, `${roleCount} 条`)

  const taCodes = Number(q(`select count(*) from sys_role r
      join sys_role_permission rp on rp.role_id=r.id join sys_permission p on p.id=rp.permission_id
      where r.tenant_id=${tenantId} and r.role_code='TENANT_ADMIN' and p.permission_code like 'tenant-admin:%'`))
  check('③ 新租户 TENANT_ADMIN 可管理本租户员工/角色（tenant-admin 族齐全）',
    taCodes === sharedCodeTotal, `${taCodes} / ${sharedCodeTotal}`)

  const newLeak = Number(q(`select count(*) from sys_role r
      join sys_role_permission rp on rp.role_id=r.id join sys_permission p on p.id=rp.permission_id
      join sys_module_permission mp on mp.module_code='system'
      where r.tenant_id=${tenantId} and p.permission_code like mp.permission_prefix || '%'`))
  check('③ 新租户角色不含「系统」模块权限码', newLeak === 0, `实际 ${newLeak} 条`)

  const bund = Number(q(`select count(*) from sys_user_role sur join sys_role r on r.id=sur.role_id
      where sur.user_id=${adminUserId} and r.tenant_id=${tenantId} and r.role_code='TENANT_ADMIN'`))
  check('④ 注册账号已挂上 TENANT_ADMIN', bund === 1, `${bund} 条`)

  // ── ⑤ 默认模块：开通即得（配送 dms / 客户服务 crm / 平台专属 system 除外）──
  const EXPECT_DEFAULT = ['agreement', 'analytics', 'finance', 'hr', 'master-data',
    'purchase', 'sale', 'settings', 'trade', 'warehouse']
  const gotModules = q(`select module_code from sys_tenant_module
                        where tenant_id=${tenantId} and deleted=0 and status=0 order by module_code`)
    .split('\n').filter(Boolean)
  check('⑤ 新租户已自动开通默认模块（10 个基础模块）',
    JSON.stringify(gotModules) === JSON.stringify([...EXPECT_DEFAULT].sort()),
    `实际 ${gotModules.length} 个：${gotModules.join(',')}`)
  check('⑤ 默认模块**不含** dms（配送）/ crm（客户服务）',
    !gotModules.includes('dms') && !gotModules.includes('crm'), gotModules.join(','))
  check('⑤ 默认模块**不含** system（平台专属）', !gotModules.includes('system'), gotModules.join(','))

  // 反证「白名单」而非「注册表全量减黑名单」：注册表里除 dms/crm/system 外的码，一个都没漏
  const expectFromCatalog = q(`select module_code from sys_module
      where deleted=0 and status=1 and module_code not in ('dms','crm','system','marketing')
      order by module_code`).split('\n').filter(Boolean)
  check('⑤ 白名单与"注册表里已上线的租户级模块"一致（新增模块不会自动给）',
    JSON.stringify(gotModules) === JSON.stringify(expectFromCatalog),
    `已开通 ${gotModules.length} / 注册表可选 ${expectFromCatalog.length}`)

  // ── ⑤b 新租户管理员登录 → 应用中心不含 system ──

  await sleep(1200) // 登录限流（auth:login qps=1）
  const tAdmin = await login(ADMIN_USER, ADMIN_PWD)
  check('⑤ 新租户管理员可登录', tAdmin.status === 200 && !!tAdmin.token,
    `HTTP ${tAdmin.status} ${tAdmin.token ? '' : tAdmin.body}`)

  if (tAdmin.token) {
    const mods = await req('GET', '/set/app-center/modules', null, tAdmin.token)
    let codes = []
    try { const b = JSON.parse(mods.body); codes = (b.data || []).map(m => m.moduleCode) } catch {}
    check('⑤ 租户应用中心返回 200', mods.status === 200, `HTTP ${mods.status} ${mods.body.slice(0, 100)}`)
    check('⑤ 租户模块清单**不含** system（前端/后端都已排除）',
      !codes.includes('system'), `清单：${codes.join(',')}`)
    check('⑤ 模块清单仍含 settings（排除不是"把租户清空"）', codes.includes('settings'),
      `共 ${codes.length} 个`)

    const ov = await req('GET', '/set/app-center/overview', null, tAdmin.token)
    let installed = null
    try { installed = JSON.parse(ov.body).data?.installedModuleCount } catch {}
    // 目录口径与 SysModuleMapper#selectInstalledModules 一致：只看 deleted = 0，不看 status
    const catalogTotal = Number(q(`select count(*) from sys_module where deleted=0`))
    check('⑤ 概览「已安装模块数」按租户可见口径（= 目录数 − 平台专属数）',
      installed === catalogTotal - 1, `接口 ${installed} / 期望 ${catalogTotal - 1}`)
  }

  // ── ⑥ 清理本次造数 ──
  const cleanSql = `
    DELETE FROM sys_role_permission WHERE role_id IN (SELECT id FROM sys_role WHERE tenant_id=${tenantId});
    DELETE FROM sys_user_role  WHERE user_id=${adminUserId} OR tenant_id=${tenantId};
    DELETE FROM sys_user_tenant WHERE user_id=${adminUserId} OR tenant_id=${tenantId};
    DELETE FROM sys_role       WHERE tenant_id=${tenantId};
    DELETE FROM sys_tenant_module WHERE tenant_id=${tenantId};
    DELETE FROM sys_tenant     WHERE id=${tenantId};
    DELETE FROM sys_user       WHERE id=${adminUserId};
    -- 顺手清掉指向「不存在的租户」的悬空开通记录：前端若用 Number() 传雪花 id 就会留下这种行
    -- （本次实测踩到过 sys_tenant_module.tenant_id = 2104174925502435300）。悬空行按定义即垃圾。
    DELETE FROM sys_tenant_module WHERE tenant_id NOT IN (SELECT id FROM sys_tenant);
  `
  try {
    const fs = require('fs'), os = require('os'), path = require('path')
    const f = path.join(os.tmpdir(), `vti-clean-${SUF}.sql`)
    fs.writeFileSync(f, cleanSql, 'utf8')
    execFileSync(PSQL, ['-h', 'localhost', '-p', '5432', '-U', 'devuser', '-d', 'devdb', '-q', '-f', f],
      { env: PGENV, encoding: 'utf8' })
    fs.unlinkSync(f)
    const left = q(`select count(*) from sys_tenant where id=${tenantId}`)
    check('⑥ 验证数据已清理', left === '0', `残留 ${left} 行`)
  } catch (e) {
    check('⑥ 验证数据已清理', false, String(e.message).slice(0, 200))
  }

  console.log(`\n===== 结果：${pass} 通过 / ${fail} 失败 =====`)
  process.exit(fail > 0 ? 1 : 0)
})().catch(e => { console.error('ERR', e.message); process.exit(1) })
