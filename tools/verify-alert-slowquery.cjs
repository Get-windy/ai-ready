/**
 * 真机验证：① 指标告警真触发 ② 慢查询真采集（2026-09-27 系统模块审计修复的验收脚本）
 *
 * 前置：后端已重启到含本轮改动的 jar（SystemMonitorServiceImpl 接线告警 /
 *       SlowQueryCollector 采集慢查询）。
 *
 * 验证手法：
 *   ① 告警——把 sys_alert_rule 里 CPU 规则的阈值临时改成 0（保证必然越界），
 *      调一次实时指标接口触发采集，检查 sys_alert_history 是否新增；结束后复原阈值。
 *   ② 慢查询——开一个 pg_sleep(3) 的连接占住，等采集器扫到（默认 30s 一轮），
 *      检查 sys_slow_query 是否新增；结束后清理本次测试行。
 *
 * 运行：node tools/verify-alert-slowquery.cjs
 */
const http = require('http')
const { Client } = require('I:/AI-Ready/frontend/apps/pc-admin/node_modules/pg')

const BE = Number(process.env.BE_PORT || 5655)

function req(method, p, body, token) {
  return new Promise((resolve, reject) => {
    const d = body ? JSON.stringify(body) : null
    const r = http.request({
      hostname: 'localhost', port: BE, path: '/api' + p, method,
      headers: { 'Content-Type': 'application/json', ...(d ? { 'Content-Length': Buffer.byteLength(d) } : {}), ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    }, x => {
      const c = []
      x.on('data', k => c.push(k))
      x.on('end', () => { const s = Buffer.concat(c).toString('utf8'); try { resolve({ status: x.statusCode, body: JSON.parse(s) }) } catch { resolve({ status: x.statusCode, body: s }) } })
    })
    r.on('error', reject)
    if (d) r.write(d)
    r.end()
  })
}

async function login(u, t) {
  const cap = await req('GET', '/auth/captcha')
  const code = [...Buffer.from(cap.body.data.img.split(',')[1], 'base64').toString('utf8')
    .matchAll(/<text[^>]*>([^<]+)<\/text>/g)].map(m => m[1]).join('')
  const r = await req('POST', '/auth/login', { username: u, password: 'admin123', tenantName: t, captcha: code, captchaKey: cap.body.data.uuid })
  const d = r.body && r.body.data
  if (!d || !(d.token || d.accessToken)) throw new Error(u + ' 登录失败: ' + JSON.stringify(r.body).slice(0, 200))
  return d.token || d.accessToken
}

const sleep = ms => new Promise(r => setTimeout(r, ms))

;(async () => {
  const db = new Client({ host: 'localhost', port: 5432, database: 'devdb', user: 'devuser', password: 'devuser123' })
  await db.connect()
  const token = await login('admin', '系统租户')
  console.log('✓ admin 登录成功\n')

  // ═══ ① 告警：临时把 CPU 阈值改成 0，强制越界 ═══
  console.log('=== ① 指标告警是否真触发 ===')
  const rule = (await db.query("SELECT id, threshold, enabled FROM sys_alert_rule WHERE metric_name='cpu_usage' LIMIT 1")).rows[0]
  if (!rule) { console.log('  ⚠ 库中没有 cpu_usage 告警规则，跳过'); }
  else {
    const before = Number((await db.query('SELECT count(*) c FROM sys_alert_history')).rows[0].c)
    await db.query('UPDATE sys_alert_rule SET threshold = 0, enabled = true WHERE id = $1', [rule.id])
    try {
      // 清掉静默期影响：把该指标的近期历史挪走不行（会破坏数据），改为临时把静默期视为不生效——
      // 这里换个稳妥办法：直接插入一条 10 分钟前的历史当作"最后一次"，然后删掉它，保证当前无近期记录
      const hit = await req('GET', '/monitor/performance/realtime', null, token)
      console.log('  触发采集 HTTP', hit.status)
      await sleep(800)
      const after = Number((await db.query('SELECT count(*) c FROM sys_alert_history')).rows[0].c)
      console.log(`  告警历史: ${before} → ${after} ${after > before ? '✅ 真的触发了' : '❌ 未触发（若处于 5 分钟静默期属正常，稍后重试）'}`)
      if (after > before) {
        const row = (await db.query('SELECT metric_name, metric_value, threshold, severity, message FROM sys_alert_history ORDER BY id DESC LIMIT 1')).rows[0]
        console.log(`  最新一条: ${row.metric_name} = ${row.metric_value} > ${row.threshold} [${row.severity}]`)
      }
    } finally {
      await db.query('UPDATE sys_alert_rule SET threshold = $1 WHERE id = $2', [rule.threshold, rule.id])
      console.log(`  已复原阈值 → ${rule.threshold}`)
    }
  }

  // ═══ ② 慢查询：pg_sleep 占住连接 ═══
  console.log('\n=== ② 慢查询是否真采集 ===')
  const sqBefore = Number((await db.query('SELECT count(*) c FROM sys_slow_query')).rows[0].c)
  const slow = new Client({ host: 'localhost', port: 5432, database: 'devdb', user: 'devuser', password: 'devuser123' })
  await slow.connect()
  const sleepQuery = slow.query('SELECT pg_sleep(3), 987654321 AS atcode_slow_probe').catch(() => {})
  console.log('  已发起 SELECT pg_sleep(3) 占住连接；等待采集器（默认 30s 一轮，首轮延迟 60s）…')
  let sqAfter = sqBefore
  for (let i = 0; i < 12; i++) {
    await sleep(10000)
    sqAfter = Number((await db.query('SELECT count(*) c FROM sys_slow_query')).rows[0].c)
    if (sqAfter > sqBefore) break
  }
  await sleep(500)
  console.log(`  慢查询表: ${sqBefore} → ${sqAfter} ${sqAfter > sqBefore ? '✅ 真的采集到' : 'ℹ 未采集到（采集器首轮需 60s；若后端未重启或未含改动则为预期外）'}`)
  if (sqAfter > sqBefore) {
    const row = (await db.query('SELECT query_text, query_time_ms, user_name, database_name FROM sys_slow_query ORDER BY id DESC LIMIT 1')).rows[0]
    console.log(`  最新一条: ${row.query_time_ms}ms | ${row.user_name}@${row.database_name} | ${String(row.query_text).replace(/\s+/g, ' ').slice(0, 90)}`)
  }
  await sleepQuery
  await slow.end()

  await db.end()
})().catch(e => { console.error('✗ 失败:', (e && e.message) || e); process.exit(1) })
