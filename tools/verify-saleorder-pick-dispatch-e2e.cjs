#!/usr/bin/env node
/**
 * 待办 #30 端到端验收：ERP 销售订单下达 → WMS 建波次/拣货任务/明细（真库 + 真 HTTP）。
 *
 * 覆盖：
 *   A. 用 POST /erp/sale/order 建单 → submit → approve（status=2）
 *   A3. 事件主通道（待办 #33）：approve 后**不调 HTTP 端点**，WMS 侧自动出现 1 条拣货任务（含波次/明细）
 *   B. 兜底通道：删除 A3 由事件建出的单以模拟“事件漏建”，再 POST /wms/erp/sale-order 补推
 *      → 真实任务号 + 1 任务 + 明细 + 波次累计非 0（#30 端点建单能力不回退）
 *   C. 同一订单重复下达 → 幂等，不建第二张，文案如实说明
 *   D. 对 status=0 草稿订单下达 → 不建任何任务/波次/明细
 *   E. 拣货任务 start → confirm(逐行) → complete → 自动生成 1 张 wms_ship_task（接通 #22）
 *
 * 用法：VERIFY_USER=... VERIFY_PASS=... VERIFY_TENANT=... [WMS_ERP_SHARED_TOKEN=...] node tools/verify-saleorder-pick-dispatch-e2e.cjs
 * 凭据只走环境变量；WMS_ERP_SHARED_TOKEN 是 /wms/erp/** 的服务间令牌（待办 #32），
 * dev 未设置时脚本回落到与后端一致的本地默认值，生产必须与服务端一致。
 * 副作用：临时改动 (商品×仓库) 的 erp_stock / wms_inventory 及流水，并落测试单据；
 *         finally 中按运行前快照整体还原并硬删除全部夹具，结束时全局不变式必须仍为 0。
 * 不变式：Σ erp_stock.quantity == Σ wms_inventory.quantity（tenant×product×warehouse，deleted=0）。
 */
const { execFileSync } = require('child_process')
const path = require('path')

const PORT = process.env.PORT || '5655'
const BASE = `http://localhost:${PORT}/api`
const REPO = path.resolve(__dirname, '..')
const SQL = path.join(REPO, 'tools', 'sql.cjs')

// 服务间鉴权（待办 #32）：/wms/erp/** 需携带内部共享令牌。
// 生产从环境变量 WMS_ERP_SHARED_TOKEN 读取；未设置时用与后端 dev 默认一致的本地值
// （仅本地联调；生产缺失该变量后端会拒绝启动）。脚本内**不硬编码生产密钥**。
const ERP_TOKEN_HEADER = 'X-WMS-ERP-Token'
const ERP_SHARED_TOKEN = process.env.WMS_ERP_SHARED_TOKEN || 'dev-wms-erp-shared-token'

const TENANT = '2104228493089542145'
const PRODUCT = '2106386377166811136'
const PRODUCT_CODE = 'tphqc39'
const PRODUCT_NAME = '甜品汇萌兔轻语圆形慕斯蛋糕'
const UNIT = '盒'
const PRODUCT2 = '2106386386897596416'
const PRODUCT2_CODE = 'SC11141108201754'
const PRODUCT2_NAME = '小胖子涮煮油条'
const UNIT2 = '袋'
const WAREHOUSE = '2106386376894181376'
const WAREHOUSE_NAME = '酒洲种业冷库'
const CUSTOMER = '2106386376839655424'
const CUSTOMER_NAME = '玉门市玉泽湖公园帐篷火锅'

const STAMP = String(Date.now()).slice(-9)
const TAG = 'E2E30' + STAMP
const START_TS = new Date().toISOString().replace('T', ' ').slice(0, 19)
const FX = `tenant_id=${TENANT} AND product_id=${PRODUCT} AND warehouse_id=${WAREHOUSE}`
const ORDER_SUBQ = `SELECT id FROM erp_sale_order WHERE order_no LIKE '${TAG}%'`

let pass = 0, fail = 0
const results = []
const ok = (n, c, e = '') => {
  results.push({ n, c: !!c, e: String(e) })
  if (c) { pass++; console.log(`  [PASS] ${n}${e ? ' — ' + e : ''}`) }
  else { fail++; console.log(`  [FAIL] ${n}${e ? ' — ' + e : ''}`) }
}
const section = (t) => console.log(`\n${t}`)

function sql(stmt) {
  return execFileSync('node', [SQL, stmt], { cwd: REPO, encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 })
}
function rowsOf(stmt) {
  const out = sql(stmt).replace(/\r/g, '').trim()
  if (!out) return []
  const lines = out.split('\n').filter(l => l.trim() && !/^\(\d+ rows\)$/.test(l.trim()) && !/^-+$/.test(l.trim()))
  return lines.slice(1).map(l => l.split('|').map(s => s.trim()))
}
function one(stmt) { const r = rowsOf(stmt); return r.length ? r[0] : null }
function num(v) { return v === null || v === undefined || v === 'null' || v === '' ? null : Number(v) }

/**
 * 轮询等待某销售订单出现拣货任务（事件主通道：approve 后同线程建单，通常立即出现；
 * 留 5s 窗口兼容部署差异/时钟）。超时返回 null。
 */
async function waitPickTask(orderId, timeoutMs) {
  const q = `SELECT id, task_no, wave_id, source_type, source_order_id, source_order_no, total_items,
    total_quantity, status FROM wms_pick_task WHERE source_order_id=${orderId} AND deleted=0 ORDER BY id DESC LIMIT 1`
  const deadline = Date.now() + timeoutMs
  for (;;) {
    const t = one(q)
    if (t) return t
    if (Date.now() >= deadline) return null
    await new Promise(r => setTimeout(r, 200))
  }
}

async function req(method, p, { token, body } = {}) {
  const headers = { 'Content-Type': 'application/json' }
  if (token) headers.Authorization = `Bearer ${token}`
  // 仅 /wms/erp/** 需要内部令牌，避免把该密钥带给无关端点
  if (p.startsWith('/wms/erp')) headers[ERP_TOKEN_HEADER] = ERP_SHARED_TOKEN
  const payload = body === undefined ? undefined : JSON.stringify(body)
  // 传输层重试一次：Node fetch(undici) 复用了被服务端回收的 keep-alive 连接时会抛 `fetch failed`，
  // 且 POST 不会被自动重试。实测该错发生时**服务端日志里连"请求开始"都没有**（请求根本没到达），
  // 属连接复用竞态而非业务失败 —— 若不重试，验收会间歇性假失败（曾连续两轮误报 C 组）。
  // 仅在「未收到任何 HTTP 响应」时重试；本脚本调用的端点均按设计幂等（同 sourceOrderId 已建单则跳过）。
  let res
  try {
    res = await fetch(BASE + p, { method, headers, body: payload })
  } catch (transportErr) {
    await new Promise(r => setTimeout(r, 300))
    res = await fetch(BASE + p, { method, headers, body: payload })
  }
  const text = await res.text()
  let json = null
  try { json = JSON.parse(text) } catch {}
  return { status: res.status, json, text }
}
async function login() {
  const cap = await req('GET', '/auth/captcha')
  const code = [...Buffer.from(cap.json.data.img.split(',')[1], 'base64').toString('utf8')
    .matchAll(/<text[^>]*>([^<]+)<\/text>/g)].map(m => m[1]).join('')
  const res = await req('POST', '/auth/login', {
    body: {
      username: process.env.VERIFY_USER, password: process.env.VERIFY_PASS,
      tenantName: process.env.VERIFY_TENANT, captcha: code, captchaKey: cap.json.data.uuid,
    },
  })
  const token = res.json?.data?.token || res.json?.data?.accessToken
  if (!token) throw new Error('登录失败: ' + res.text.slice(0, 300))
  return { token, data: res.json.data }
}
const INVARIANT = `SELECT count(*) FROM (
  SELECT 1 FROM (SELECT tenant_id,product_id,warehouse_id,SUM(quantity) q FROM erp_stock WHERE deleted=0 GROUP BY 1,2,3) e
  FULL JOIN (SELECT tenant_id,product_id,warehouse_id,SUM(quantity) q FROM wms_inventory WHERE deleted=0 GROUP BY 1,2,3) w
    ON e.tenant_id=w.tenant_id AND e.product_id=w.product_id AND e.warehouse_id=w.warehouse_id
  WHERE COALESCE(e.q,0) <> COALESCE(w.q,0)) x`
const invariant = () => num(one(INVARIANT)[0])

const BASE_ERP = []   // {id, q, avail, frozen}
const BASE_WMS = []   // {id, q, avail, frozen}
const WAVES = []
const ORDER_IDS = []

// ══════════════ 夹具：API 建单 ══════════════
function orderDto(no, lines) {
  return {
    tenantId: TENANT, orderNo: no, orderDate: new Date().toISOString().slice(0, 10), saleType: 1,
    customerId: CUSTOMER, warehouseId: WAREHOUSE,
    items: lines.map(l => ({
      productId: l.productId, productCode: l.code, productName: l.name, unit: l.unit,
      quantity: l.qty, unitPrice: l.price, calculatedPrice: l.price,
    })),
  }
}
async function createOrder(token, no, lines) {
  const res = await req('POST', '/erp/sale/order', { token, body: orderDto(no, lines) })
  const id = res.json?.data
  if (Number(res.json?.code) !== 200 || !id) {
    throw new Error(`API 建单失败 ${no}: code=${res.json?.code} ${res.text.slice(0, 300)}`)
  }
  ORDER_IDS.push({ id: String(id), no })
  return { id: String(id), no }
}

// ══════════════ 清理 ══════════════
function cleanup() {
  section('清理（按快照还原库存 + 删除全部夹具）')
  const warns = []
  const run = (label, stmt) => { try { sql(stmt) } catch (e) { warns.push(`${label}: ${e.message.split('\n')[0]}`) } }

  // 1) 单据与作业（先子后父）
  run('outbound_item 删', `DELETE FROM erp_sale_outbound_item WHERE outbound_id IN
    (SELECT id FROM erp_sale_outbound WHERE order_id IN (${ORDER_SUBQ}) OR outbound_no LIKE '${TAG}%')`)
  run('outbound 删', `DELETE FROM erp_sale_outbound WHERE order_id IN (${ORDER_SUBQ}) OR outbound_no LIKE '${TAG}%'`)
  run('ship_detail 删', `DELETE FROM wms_ship_detail WHERE ship_id IN
    (SELECT id FROM wms_ship_task WHERE source_order_id IN (${ORDER_SUBQ}) OR source_order_no LIKE '${TAG}%' OR pick_task_id IN
      (SELECT id FROM wms_pick_task WHERE source_order_id IN (${ORDER_SUBQ}) OR task_no LIKE '${TAG}%'))`)
  run('ship_task 删', `DELETE FROM wms_ship_task WHERE source_order_id IN (${ORDER_SUBQ}) OR source_order_no LIKE '${TAG}%'
    OR pick_task_id IN (SELECT id FROM wms_pick_task WHERE source_order_id IN (${ORDER_SUBQ}) OR task_no LIKE '${TAG}%')`)
  run('pick_detail 删', `DELETE FROM wms_pick_detail WHERE task_id IN
    (SELECT id FROM wms_pick_task WHERE source_order_id IN (${ORDER_SUBQ}) OR task_no LIKE '${TAG}%')`)
  run('pick_task 删', `DELETE FROM wms_pick_task WHERE source_order_id IN (${ORDER_SUBQ}) OR task_no LIKE '${TAG}%'`)
  // 孤儿波次兜底清扫（必须在任务删除之后）：审批事件通道会自动建波次，而它未必被登记进 WAVES，
  // 于是只按登记 id 清会漏（实测两轮共漏 7 个「无任务的波次」落在共享库）。按「无任务引用」判定即可。
  run('孤儿波次清', `DELETE FROM wms_pick_wave WHERE remark LIKE 'ERP销售订单下达自动%'
    AND id NOT IN (SELECT wave_id FROM wms_pick_task WHERE wave_id IS NOT NULL)`)
  // 波次：已知 id + 本次新建且未被前面的任务删掉的（#30 自动建波次）
  const waveCond = WAVES.length
    ? `id IN (${WAVES.join(',')}) OR (create_time >= '${START_TS}' AND remark='ERP销售订单下达自动创建')`
    : `create_time >= '${START_TS}' AND remark='ERP销售订单下达自动创建'`
  run('pick_wave 删', `DELETE FROM wms_pick_wave WHERE ${waveCond}`)
  // 销售订单子表
  run('shipment_notify 删', `DELETE FROM erp_shipment_notify WHERE order_id IN (${ORDER_SUBQ})`)
  run('audit_trail 删', `DELETE FROM erp_sale_order_audit_trail WHERE order_id IN (${ORDER_SUBQ})`)
  run('promo_detail 删', `DELETE FROM erp_sale_order_promo_detail WHERE order_id IN (${ORDER_SUBQ})`)
  run('ext_info 删', `DELETE FROM erp_sale_order_ext_info WHERE order_id IN (${ORDER_SUBQ})`)
  run('settlement 删', `DELETE FROM erp_sale_order_settlement WHERE order_id IN (${ORDER_SUBQ})`)
  run('deposit 删', `DELETE FROM erp_sale_order_deposit WHERE order_id IN (${ORDER_SUBQ})`)
  run('partner_snapshot 删', `DELETE FROM erp_sale_order_partner_snapshot WHERE order_id IN (${ORDER_SUBQ})`)
  run('points_journal 删', `DELETE FROM erp_sale_order_points_journal WHERE order_id IN (${ORDER_SUBQ})`)
  run('delivery_addr 删', `DELETE FROM erp_sale_order_delivery_address WHERE order_id IN (${ORDER_SUBQ})`)
  run('logistics 删', `DELETE FROM erp_sale_order_logistics WHERE order_id IN (${ORDER_SUBQ})`)
  run('order_item 删', `DELETE FROM erp_sale_order_item WHERE order_id IN (${ORDER_SUBQ})`)
  run('order 删', `DELETE FROM erp_sale_order WHERE order_no LIKE '${TAG}%'`)

  // 2) 流水（测试期内 FX）
  run('erp_stock_log 清', `DELETE FROM erp_stock_log WHERE ${FX} AND create_time >= '${START_TS}'`)
  run('wms_inventory_log 清', `DELETE FROM wms_inventory_log WHERE ${FX} AND create_time >= '${START_TS}'`)

  // 3) erp_stock 按快照还原（quantity/available/frozen），删多余行
  for (const r of BASE_ERP) {
    run(`erp_stock#${r.id} 还原`, `UPDATE erp_stock SET quantity=${r.q}, available_quantity=${r.avail},
      frozen_quantity=${r.frozen} WHERE id=${r.id}`)
  }
  const keepErp = BASE_ERP.length ? BASE_ERP.map(r => r.id).join(',') : '-1'
  run('erp_stock 删新增行', `DELETE FROM erp_stock WHERE ${FX} AND id NOT IN (${keepErp})`)

  // 4) wms_inventory 按快照还原（quantity/available/frozen），删新增行
  for (const r of BASE_WMS) {
    run(`wms_inventory#${r.id} 还原`, `UPDATE wms_inventory SET quantity=${r.q}, available_quantity=${r.avail},
      frozen_quantity=${r.frozen} WHERE id=${r.id}`)
  }
  const keepWms = BASE_WMS.length ? BASE_WMS.map(r => r.id).join(',') : '-1'
  run('wms_inventory 删新增行', `DELETE FROM wms_inventory WHERE ${FX} AND id NOT IN (${keepWms})`)

  // 5) 审计留痕（sys_oper_log 无 order_id 列，按 targetId 精确匹配，尽力而为）
  if (ORDER_IDS.length) {
    const conds = ORDER_IDS.map(o => `request_params LIKE '%"targetId":"${o.id}"%'`).join(' OR ')
    run('sys_oper_log 清', `DELETE FROM sys_oper_log WHERE ${conds}`)
  }
  if (warns.length) console.log('  清理告警: ' + warns.join(' | '))
  return warns
}

// ══════════════ 主流程 ══════════════
;(async () => {
  let token = null
  console.log(`验收目标 ${BASE} / 标签 ${TAG}`)
  try {
    token = (await login()).token
    console.log(`登录成功: ${process.env.VERIFY_USER}`)

    for (const r of rowsOf(`SELECT id, quantity, available_quantity, frozen_quantity FROM erp_stock WHERE ${FX} AND deleted=0`)) {
      BASE_ERP.push({ id: r[0], q: r[1], avail: r[2], frozen: r[3] })
    }
    for (const r of rowsOf(`SELECT id, quantity, available_quantity, frozen_quantity FROM wms_inventory WHERE ${FX} AND deleted=0`)) {
      BASE_WMS.push({ id: r[0], q: r[1], avail: r[2], frozen: r[3] })
    }
    console.log(`基线: erp=${BASE_ERP.map(r => `${r.id}:${r.q}/${r.avail}/${r.frozen}`).join(',')} ` +
      `wms=${BASE_WMS.map(r => `${r.id}:${r.q}/${r.avail}/${r.frozen}`).join(',')}`)
    ok('前置：全局不变式 = 0', invariant() === 0, `drift=${invariant()}`)
    ok('前置：夹具库存充足', BASE_ERP.length > 0 && BASE_WMS.length > 0 && Number(BASE_ERP[0].q) >= 10,
      `erp_qty=${BASE_ERP[0] && BASE_ERP[0].q}`)

    // ═══════════ A. API 建单 → 审批 ═══════════
    section('A. POST /erp/sale/order 建单 → submit → approve')
    const A = await createOrder(token, `${TAG}-A`, [
      { productId: PRODUCT, code: PRODUCT_CODE, name: PRODUCT_NAME, unit: UNIT, qty: 2, price: 25 },
      { productId: PRODUCT2, code: PRODUCT2_CODE, name: PRODUCT2_NAME, unit: UNIT2, qty: 3, price: 90 },
    ])
    const aCreate = one(`SELECT order_no, status, total_quantity, warehouse_id FROM erp_sale_order WHERE id=${A.id}`)
    ok('A1 建单返回新订单 id', !!A.id, `id=${A.id}`)
    ok('A1 订单 status=0 草稿', aCreate && num(aCreate[1]) === 0 && aCreate[0] === `${TAG}-A`, `status=${aCreate && aCreate[1]}`)
    ok('A1 订单头 total_quantity=5', aCreate && num(aCreate[2]) === 5, `total=${aCreate && aCreate[2]}`)
    const aItems = num(one(`SELECT count(*) FROM erp_sale_order_item WHERE order_id=${A.id}`)[0])
    ok('A1 订单明细 2 行', aItems === 2, `items=${aItems}`)

    const sub = await req('POST', `/erp/sale/order/${A.id}/submit`, { token })
    const app = await req('POST', `/erp/sale/order/${A.id}/approve`, { token })
    ok('A2 submit/approve 均 200', Number(sub.json?.code) === 200 && Number(app.json?.code) === 200,
      `submit=${sub.json?.code} approve=${app.json?.code} ${app.text.slice(0, 120)}`)
    const aStatus = num(one(`SELECT status FROM erp_sale_order WHERE id=${A.id}`)[0])
    ok('A2 订单 status=2（待发货）', aStatus === 2, `status=${aStatus}`)
    const aFrozen = num(one(`SELECT frozen_quantity FROM erp_stock WHERE ${FX} AND deleted=0`)[0])
    ok('A2 审批冻结 = 订单量(本仓品1=2)', aFrozen === Number(BASE_ERP[0].frozen) + 2,
      `frozen=${aFrozen} 基线=${BASE_ERP[0].frozen}`)
    ok('A2 不变式 = 0', invariant() === 0, `drift=${invariant()}`)

    // ═══════════ A3. 事件主通道：approve 后不调 HTTP，WMS 自动建单（待办 #33） ═══════════
    section('A3. 事件主通道：approve 后不调 HTTP → WMS 自动出现拣货任务')
    const a3Task = await waitPickTask(A.id, 5000)
    ok('A3 审批后 WMS 自动出现拣货任务（事件主通道生效）', !!a3Task,
      a3Task ? `task_no=${a3Task[1]}` : '等待 5s 未出现')
    if (a3Task) {
      WAVES.push(a3Task[2])
      ok('A3 source_type=1（销售出库）', num(a3Task[3]) === 1, `source_type=${a3Task[3]}`)
      ok('A3 source_order_no=订单号', a3Task[5] === A.no, `source_order_no=${a3Task[5]}`)
      ok('A3 该订单恰好 1 条拣货任务', num(one(`SELECT count(*) FROM wms_pick_task WHERE source_order_id=${A.id} AND deleted=0`)[0]) === 1,
        `count=${one(`SELECT count(*) FROM wms_pick_task WHERE source_order_id=${A.id} AND deleted=0`)[0]}`)
      ok('A3 total_items=2 非 0', num(a3Task[6]) === 2, `total_items=${a3Task[6]}`)
      ok('A3 total_quantity=5 非 0', num(a3Task[7]) === 5, `total_quantity=${a3Task[7]}`)
      ok('A3 status=0 待拣货', num(a3Task[8]) === 0, `status=${a3Task[8]}`)
      ok('A3 wave_id 非空', !!a3Task[2] && a3Task[2] !== 'null', `wave_id=${a3Task[2]}`)
      const a3Dets = rowsOf(`SELECT line_no, product_id, expected_quantity, location_id, status
        FROM wms_pick_detail WHERE task_id=${a3Task[0]} ORDER BY line_no`)
      ok('A3 明细行数=订单可拣行数(2)', a3Dets.length === 2, `rows=${a3Dets.length}`)
      if (a3Dets.length === 2) {
        ok('A3 行1 expected=2（订单量-已出库量）', num(a3Dets[0][2]) === 2 && a3Dets[0][1] === PRODUCT, `qty=${a3Dets[0][2]}`)
        ok('A3 行2 expected=3（订单量-已出库量）', num(a3Dets[1][2]) === 3 && a3Dets[1][1] === PRODUCT2, `qty=${a3Dets[1][2]}`)
      }
      const a3Wave = one(`SELECT order_count, item_count, total_quantity FROM wms_pick_wave WHERE id=${a3Task[2]}`)
      ok('A3 波次累计非 0（1/2/5）', a3Wave && num(a3Wave[0]) === 1 && num(a3Wave[1]) === 2 && num(a3Wave[2]) === 5,
        `wave=${a3Wave && a3Wave.join('/')}`)
    }
    ok('A3 不变式 = 0', invariant() === 0, `drift=${invariant()}`)

    // ═══════════ B. HTTP 兜底通道：模拟事件漏建 → 补推 → 建任务/明细/波次 ═══════════
    section('B. 兜底通道：模拟事件漏建 → POST /wms/erp/sale-order 补推 → 真实任务号 + 任务/明细/波次')
    // 事件主通道已在 A3 建过单；这里删掉它模拟“事件漏建/需要重放”，验证 HTTP 端点仍能独立建单（#30 能力不回退）。
    if (a3Task) {
      sql(`DELETE FROM wms_pick_detail WHERE task_id=${a3Task[0]}`)
      sql(`DELETE FROM wms_pick_task WHERE id=${a3Task[0]}`)
      sql(`DELETE FROM wms_pick_wave WHERE id=${a3Task[2]}`)
    }
    const b = await req('POST', '/wms/erp/sale-order', { token, body: { id: A.id, orderNo: A.no } })
    const bMsg = b.json?.data || ''
    ok('B1 返回 200', Number(b.json?.code) === 200, `code=${b.json?.code} ${b.text.slice(0, 160)}`)
    ok('B1 文案含真实任务号 PK…', /拣货任务已创建，任务单号: PK/.test(bMsg), `msg=${bMsg}`)
    const task = one(`SELECT id, task_no, wave_id, source_type, source_order_id, source_order_no, total_items,
      total_quantity, status FROM wms_pick_task WHERE source_order_id=${A.id} AND deleted=0 ORDER BY id DESC LIMIT 1`)
    ok('B2 该订单恰好 1 条拣货任务', num(one(`SELECT count(*) FROM wms_pick_task WHERE source_order_id=${A.id} AND deleted=0`)[0]) === 1,
      `task=${task && task[1]}`)
    if (task) {
      WAVES.push(task[2])
      ok('B2 source_type=1（销售出库）', num(task[3]) === 1, `source_type=${task[3]}`)
      ok('B2 source_order_no=订单号', task[5] === A.no, `source_order_no=${task[5]}`)
      ok('B2 wave_id 非空', !!task[2] && task[2] !== 'null', `wave_id=${task[2]}`)
      ok('B2 total_items=2 非 0', num(task[6]) === 2, `total_items=${task[6]}`)
      ok('B2 total_quantity=5 非 0', num(task[7]) === 5, `total_quantity=${task[7]}`)
      ok('B2 status=0 待拣货', num(task[8]) === 0, `status=${task[8]}`)
      ok('B2 任务号回传一致', bMsg.includes(task[1]), `msg=${bMsg} task_no=${task[1]}`)
    } else {
      ok('B2 任务字段断言', false, '未查到任务')
    }
    const dets = rowsOf(`SELECT line_no, product_id, expected_quantity, location_id, status
      FROM wms_pick_detail WHERE task_id=${task && task[0]} ORDER BY line_no`)
    ok('B3 明细行数=订单可拣行数(2)', dets.length === 2, `rows=${dets.length}`)
    if (dets.length === 2) {
      ok('B3 行1 expected=2（订单量-已出库量）', num(dets[0][2]) === 2 && dets[0][1] === PRODUCT, `qty=${dets[0][2]}`)
      ok('B3 行2 expected=3（订单量-已出库量）', num(dets[1][2]) === 3 && dets[1][1] === PRODUCT2, `qty=${dets[1][2]}`)
      ok('B3 每行 location_id IS NULL', dets.every(d => d[3] === 'null' || d[3] === ''), `loc=${dets.map(d => d[3]).join(',')}`)
      ok('B3 每行 status=0', dets.every(d => num(d[4]) === 0), `status=${dets.map(d => d[4]).join(',')}`)
    }
    const wave = one(`SELECT order_count, item_count, total_quantity FROM wms_pick_wave WHERE id=${task && task[2]}`)
    ok('B4 波次 order_count=1 非 0', wave && num(wave[0]) === 1, `order_count=${wave && wave[0]}`)
    ok('B4 波次 item_count=2 非 0', wave && num(wave[1]) === 2, `item_count=${wave && wave[1]}`)
    ok('B4 波次 total_quantity=5 非 0', wave && num(wave[2]) === 5, `total_quantity=${wave && wave[2]}`)
    ok('B5 不变式 = 0', invariant() === 0, `drift=${invariant()}`)

    // ═══════════ C. 幂等 ═══════════
    section('C. 同一订单重复下达 → 幂等')
    const taskCntB = num(one(`SELECT count(*) FROM wms_pick_task WHERE source_order_id=${A.id} AND deleted=0`)[0])
    const detCntB = num(one(`SELECT count(*) FROM wms_pick_detail WHERE task_id=${task && task[0]}`)[0])
    const c = await req('POST', '/wms/erp/sale-order', { token, body: { id: A.id, orderNo: A.no } })
    ok('C 返回 200', Number(c.json?.code) === 200, `code=${c.json?.code} ${c.text.slice(0, 160)}`)
    ok('C 文案如实说明未创建', /未创建拣货任务/.test(c.json?.data || ''), `msg=${c.json?.data}`)
    ok('C 未新建第二条拣货任务', num(one(`SELECT count(*) FROM wms_pick_task WHERE source_order_id=${A.id} AND deleted=0`)[0]) === taskCntB,
      `count=${one(`SELECT count(*) FROM wms_pick_task WHERE source_order_id=${A.id} AND deleted=0`)[0]}（前 ${taskCntB}）`)
    ok('C 明细未变', num(one(`SELECT count(*) FROM wms_pick_detail WHERE task_id=${task && task[0]}`)[0]) === detCntB, `detail=${detCntB}`)
    ok('C 不变式 = 0', invariant() === 0, `drift=${invariant()}`)

    // ═══════════ D. 状态门控（草稿） ═══════════
    section('D. status=0 草稿订单下达 → 不建任务/波次/明细')
    const D = await createOrder(token, `${TAG}-D`, [
      { productId: PRODUCT, code: PRODUCT_CODE, name: PRODUCT_NAME, unit: UNIT, qty: 1, price: 25 },
    ])
    const dStatus = num(one(`SELECT status FROM erp_sale_order WHERE id=${D.id}`)[0])
    const waveBefore = num(one(`SELECT count(*) FROM wms_pick_wave`)[0])
    const d = await req('POST', '/wms/erp/sale-order', { token, body: { id: D.id, orderNo: D.no } })
    ok('D 返回 200 且文案如实', Number(d.json?.code) === 200 && /未创建拣货任务/.test(d.json?.data || ''),
      `code=${d.json?.code} msg=${d.json?.data}`)
    ok('D 订单确为草稿 status=0', dStatus === 0, `status=${dStatus}`)
    ok('D 未建拣货任务', num(one(`SELECT count(*) FROM wms_pick_task WHERE source_order_id=${D.id}`)[0]) === 0, 'task=0')
    ok('D 未建拣货明细', num(one(`SELECT count(*) FROM wms_pick_detail WHERE task_id IN
      (SELECT id FROM wms_pick_task WHERE source_order_id=${D.id})`)[0]) === 0, 'detail=0')
    ok('D 未建波次（全表波次数不变）', num(one(`SELECT count(*) FROM wms_pick_wave`)[0]) === waveBefore,
      `before=${waveBefore} after=${one(`SELECT count(*) FROM wms_pick_wave`)[0]}`)
    ok('D 不变式 = 0', invariant() === 0, `drift=${invariant()}`)

    // ═══════════ E. 拣货闭环 → 自动发货任务（#22） ═══════════
    section('E. 拣货 start → confirm → complete → 自动生成 wms_ship_task')
    const start = await req('POST', `/wms/pick/task/start?taskId=${task[0]}&userId=1&userName=${TAG}`, { token })
    ok('E 开始拣货 200', Number(start.json?.code) === 200, `${start.json?.code} ${start.text.slice(0, 140)}`)
    const eDets = rowsOf(`SELECT id, expected_quantity FROM wms_pick_detail WHERE task_id=${task[0]} ORDER BY line_no`)
    for (const dd of eDets) {
      const cf = await req('POST', `/wms/pick/detail/confirm?detailId=${dd[0]}&pickedQuantity=${dd[1]}`, { token })
      ok(`E 确认明细#${dd[0]} 200`, Number(cf.json?.code) === 200, `${cf.json?.code} ${cf.text.slice(0, 120)}`)
    }
    const beforeShip = num(one(`SELECT count(*) FROM wms_ship_task WHERE source_order_id=${A.id} AND deleted=0`)[0])
    const done = await req('POST', `/wms/pick/task/complete?taskId=${task[0]}`, { token })
    ok('E 完成拣货 200', Number(done.json?.code) === 200, `${done.json?.code} ${done.text.slice(0, 140)}`)
    const shipCnt = num(one(`SELECT count(*) FROM wms_ship_task WHERE source_order_id=${A.id} AND deleted=0`)[0])
    ok('E 自动生成恰好 1 张 wms_ship_task', shipCnt === beforeShip + 1 && shipCnt === 1, `count=${shipCnt}（前 ${beforeShip}）`)
    const st = one(`SELECT id, pick_task_id, source_order_id, source_order_no, total_items, total_quantity, status
      FROM wms_ship_task WHERE source_order_id=${A.id} AND deleted=0 ORDER BY id DESC LIMIT 1`)
    ok('E 发货任务 pick_task_id = 拣货任务 id', st && st[1] === String(task[0]), `pick_task_id=${st && st[1]} 期望 ${task[0]}`)
    ok('E 发货任务 source_order_id = 销售订单 id', st && st[2] === String(A.id), `source_order_id=${st && st[2]}`)
    ok('E 发货任务 quantity=5 / items=2', st && num(st[4]) === 2 && num(st[5]) === 5, `items=${st && st[4]} qty=${st && st[5]}`)
    const sd = num(one(`SELECT count(*) FROM wms_ship_detail WHERE ship_id=${st && st[0]}`)[0])
    ok('E 发货明细 2 行', sd === 2, `detail=${sd}`)
    const taskStatus = num(one(`SELECT status FROM wms_pick_task WHERE id=${task[0]}`)[0])
    ok('E 拣货任务 status=2 已完成', taskStatus === 2, `status=${taskStatus}`)
    ok('E 完成后不变式 = 0', invariant() === 0, `drift=${invariant()}`)

    // 结束前快照一致性（restore 应能复原）
    const eFrozen = num(one(`SELECT frozen_quantity FROM erp_stock WHERE ${FX} AND deleted=0`)[0])
    ok('E erp 冻结仍为审批冻结量(2)', eFrozen === Number(BASE_ERP[0].frozen) + 2, `frozen=${eFrozen}`)
  } catch (e) {
    fail++
    console.error(`\n!! 异常中止: ${e.message}`)
    console.error(e.stack)
  } finally {
    const warns = cleanup()
    const drift = invariant()
    console.log(`\n[清理后] 不变式 drift=${drift}`)
    const stockNow = one(`SELECT quantity, available_quantity, frozen_quantity FROM erp_stock WHERE ${FX} AND deleted=0`)
    const wmsNow = one(`SELECT sum(quantity), sum(available_quantity), sum(frozen_quantity) FROM wms_inventory WHERE ${FX} AND deleted=0`)
    const left = {
      order: num(one(`SELECT count(*) FROM erp_sale_order WHERE order_no LIKE '${TAG}%'`)[0]),
      orderItem: num(one(`SELECT count(*) FROM erp_sale_order_item WHERE order_id IN (${ORDER_SUBQ})`)[0]),
      pickTask: num(one(`SELECT count(*) FROM wms_pick_task WHERE source_order_id IN (${ORDER_SUBQ}) OR task_no LIKE '${TAG}%'`)[0]),
      pickDetail: num(one(`SELECT count(*) FROM wms_pick_detail WHERE task_id IN
        (SELECT id FROM wms_pick_task WHERE source_order_id IN (${ORDER_SUBQ}) OR task_no LIKE '${TAG}%')`)[0]),
      wave: num(one(`SELECT count(*) FROM wms_pick_wave WHERE ${WAVES.length ? `id IN (${WAVES.join(',')})` : '1=0'}`)[0]),
      shipTask: num(one(`SELECT count(*) FROM wms_ship_task WHERE source_order_id IN (${ORDER_SUBQ})`)[0]),
      shipDetail: num(one(`SELECT count(*) FROM wms_ship_detail WHERE ship_id IN
        (SELECT id FROM wms_ship_task WHERE source_order_id IN (${ORDER_SUBQ}))`)[0]),
      stockLog: num(one(`SELECT count(*) FROM erp_stock_log WHERE ${FX} AND create_time >= '${START_TS}'`)[0]),
      wmsLog: num(one(`SELECT count(*) FROM wms_inventory_log WHERE ${FX} AND create_time >= '${START_TS}'`)[0]),
    }
    console.log('[残留] ' + JSON.stringify(left))
    console.log(`[库存还原] erp=${stockNow && stockNow.join('/')} 基线=${BASE_ERP[0] && [BASE_ERP[0].q, BASE_ERP[0].avail, BASE_ERP[0].frozen].join('/')}`
      + ` | wms=${wmsNow && wmsNow.join('/')} 基线=${BASE_WMS[0] && [BASE_WMS[0].q, BASE_WMS[0].avail, BASE_WMS[0].frozen].join('/')}`)
    ok('库存已还原到基线(erp qty/avail/frozen)', stockNow &&
      stockNow[0] === BASE_ERP[0].q && stockNow[1] === BASE_ERP[0].avail && stockNow[2] === BASE_ERP[0].frozen,
      `erp=${stockNow && stockNow.join('/')}`)
    ok('库存已还原到基线(wms qty/avail/frozen)', wmsNow &&
      wmsNow[0] === BASE_WMS[0].q && wmsNow[1] === BASE_WMS[0].avail && wmsNow[2] === BASE_WMS[0].frozen,
      `wms=${wmsNow && wmsNow.join('/')}`)
    ok('清理后不变式 = 0', drift === 0, `drift=${drift}`)
    ok('无夹具残留', Object.values(left).every(v => v === 0), JSON.stringify(left))
    if (warns.length) ok('清理无告警', false, warns.join(' | '))
  }
  console.log(`\n结果: PASS=${pass} FAIL=${fail}`)
  console.log('RESULTS_JSON ' + JSON.stringify(results))
  if (fail > 0) process.exitCode = 1
})()
