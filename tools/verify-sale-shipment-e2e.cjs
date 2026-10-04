#!/usr/bin/env node
/**
 * 销售发货链路端到端验收（待办 #28）——真实后端 + devdb 真库，覆盖：
 *   A. #25/#26/#27 订单级「拣完发货」confirmShipment（POST /erp/sale/order/{id}/ship）
 *   B. #20 发货数量守护（POST /wms/erp/sale-outbound 超发必拒）
 *   C. #23 幂等（同一出库单重复下达不建第二张发货任务）
 *   D. #22 拣货完成 → 自动生成发货任务（/wms/pick/task/complete）
 *      —— 2026-10-04 适配 #30：/wms/erp/sale-order 现在自己建波次+拣货任务并回传真实任务号，
 *         本组改为直接驱动该自动任务（不再手工造任务）；并等待工作流异步回调把订单状态落定。
 * 每一步前后断言全局不变式：对每个 (tenant×product×warehouse)
 *   Σ erp_stock.quantity == Σ wms_inventory.quantity（均只算 deleted=0）。
 *
 * 用法：VERIFY_USER=... VERIFY_PASS=... VERIFY_TENANT=... [WMS_ERP_SHARED_TOKEN=...] node tools/verify-sale-shipment-e2e.cjs
 * 凭据只走环境变量（脚本内不内置账号/密码）；WMS_ERP_SHARED_TOKEN 是 /wms/erp/** 的
 * 服务间令牌（待办 #32），dev 未设置时脚本回落到与后端一致的本地默认值，生产必须与服务端一致。
 * 夹具：业务租户 2104228493089542145 的真实「商品×仓库」（甜品汇萌兔轻语圆形慕斯蛋糕 × 酒洲种业冷库）。
 *       订单头/明细经 SQL 落库（原因见下），submit/approve/ship 与 WMS 侧全部走 HTTP。
 * 副作用：会临时改动该 (商品×仓库) 的 erp_stock / wms_inventory / 库存流水，并落测试单据；
 *        finally 中全部还原/硬删除，结束时不变式必须仍为 0。
 *
 * ⚠️ 为什么订单用 SQL 落库而不是 POST /erp/sale/order：
 *   该商品在 erp_product_unit 无「单位价格行」，POST 建单会走 PricingService.resolve →
 *   抛 IllegalArgumentException（"未找到商品单位价格行"）于嵌套 readOnly 事务中，
 *   外层事务被标 rollback-only → 提交时 UnexpectedRollbackException，接口返回 500
 *   「系统异常」。这是被验收代码之外的既有缺陷，脚本不依赖它，故夹具直落库。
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
const WAREHOUSE = '2106386376894181376'
const WAREHOUSE_NAME = '酒洲种业冷库'
const CUSTOMER = '2106386376839655424'
const CUSTOMER_NAME = '玉门市玉泽湖公园帐篷火锅'

const STAMP = String(Date.now()).slice(-9)
const TAG = 'E2E28' + STAMP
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

async function req(method, p, { token, body } = {}) {
  const headers = { 'Content-Type': 'application/json' }
  if (token) headers.Authorization = `Bearer ${token}`
  // 仅 /wms/erp/** 需要内部令牌，避免把该密钥带给无关端点
  if (p.startsWith('/wms/erp')) headers[ERP_TOKEN_HEADER] = ERP_SHARED_TOKEN
  const res = await fetch(BASE + p, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  })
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

let BASE_ERP = null, BASE_WMS = []
const WAVES = []

// ══════════════ 夹具造数 ══════════════
// 说明：`POST /erp/sale/order` 对「有库存但无 erp_product_unit 单位价格行」的商品会 500
//（PricingService.resolve 在嵌套 readOnly 事务里抛 IllegalArgumentException → 外层事务被标
// rollback-only → UnexpectedRollbackException）。见报告「新问题⑤」。故订单头/明细按既有 e2e
// 脚本（e2e-logistics-ship.cjs）的做法用 SQL 落库，submit/approve/ship 仍全部走 HTTP，
// 以保证被测的 confirmShipment 链路是真实 HTTP 端到端。
function insertOrderViaSql(suffix, qty) {
  const orderNo = `${TAG}-${suffix}`
  const amt = qty * 10
  const stmt = `WITH h AS (
      INSERT INTO erp_sale_order(id, tenant_id, deleted, create_time, update_time, order_no, order_date, sale_type, status,
        customer_id, customer_name, customer_code, warehouse_id, warehouse_name,
        total_quantity, product_amount, bill_amount, picked_quantity, shipped_quantity, unshipped_quantity,
        print_count, remark)
      VALUES ((SELECT COALESCE(MAX(id), 9000000000000000000) + 1 FROM erp_sale_order),
        ${TENANT}, 0, now(), now(), '${orderNo}', CURRENT_DATE, 1, 0,
        ${CUSTOMER}, '${CUSTOMER_NAME}', '20250629205247', ${WAREHOUSE}, '${WAREHOUSE_NAME}',
        ${qty}, ${amt}, ${amt}, 0, 0, ${qty}, 0, 'E2E28 fixture')
      RETURNING id
    )
    INSERT INTO erp_sale_order_item(id, order_id, tenant_id, line_no, product_id, product_code, product_name, unit,
      quantity, shipped_quantity, shipped_quantity_detail, picked_quantity, unit_price, amount, warehouse_id, create_time, update_time)
    SELECT (SELECT COALESCE(MAX(id), 9000000000000000000) + 1 FROM erp_sale_order_item),
      h.id, ${TENANT}, 1, ${PRODUCT}, '${PRODUCT_CODE}', '${PRODUCT_NAME}', '${UNIT}',
      ${qty}, 0, 0, 0, 10, ${amt}, ${WAREHOUSE}, now(), now()
    FROM h
    RETURNING order_id`
  const row = one(stmt)
  if (!row || !row[0]) throw new Error(`SQL 建单失败: ${orderNo}`)
  return { id: row[0], orderNo }
}
const createOrder = (_token, suffix, qty) => insertOrderViaSql(suffix, qty)
async function toApproved(token, order) {
  const s = await req('POST', `/erp/sale/order/${order.id}/submit`, { token })
  const a = await req('POST', `/erp/sale/order/${order.id}/approve`, { token })
  return { submit: s, approve: a }
}

// ══════════════ 清理 ══════════════
function cleanup() {
  section('清理（还原库存 + 删除全部夹具）')
  const tries = []
  const run = (label, stmt) => { try { sql(stmt) } catch (e) { tries.push(`${label}: ${e.message.split('\n')[0]}`) } }

  // 1) 还原库存（不改行结构，只回到基线；库位账新建行删除）
  //    ⚠️ 2026-10-04：原先只还原 quantity/frozen，漏掉 available_quantity —— 审批冻结会减 available，
  //    清理时把 frozen 归 0 却不把 available 加回来，导致每次运行净减（实测两轮 -14）。现按快照整体还原。
  if (BASE_ERP) {
    run('erp_stock 还原', `UPDATE erp_stock SET quantity=${BASE_ERP.q}, available_quantity=${BASE_ERP.a},
      frozen_quantity=${BASE_ERP.f} WHERE ${FX} AND deleted=0`)
  }
  for (const w of BASE_WMS) {
    run('wms_inventory 还原', `UPDATE wms_inventory SET quantity=${w.q}, available_quantity=${w.a},
      frozen_quantity=0 WHERE id=${w.id}`)
  }
  const keepIds = BASE_WMS.length ? BASE_WMS.map(w => w.id).join(',') : '-1'
  run('wms_inventory 删新增行', `DELETE FROM wms_inventory WHERE ${FX} AND id NOT IN (${keepIds})`)

  // 2) 删除测试期产生的流水（stock_log / wms_inventory_log）
  run('erp_stock_log 清', `DELETE FROM erp_stock_log WHERE ${FX} AND create_time >= '${START_TS}'`)
  run('wms_inventory_log 清', `DELETE FROM wms_inventory_log WHERE ${FX} AND create_time >= '${START_TS}'`)

  // 3) 删除单据（先子后父）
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
  for (const wid of WAVES) run('wave 删', `DELETE FROM wms_pick_wave WHERE id=${wid}`)
  run('shipment_notify 删', `DELETE FROM erp_shipment_notify WHERE order_id IN (${ORDER_SUBQ})`)
  run('audit_trail 删', `DELETE FROM erp_sale_order_audit_trail WHERE order_id IN (${ORDER_SUBQ})`)
  // 审计留痕（sys_oper_log 无 order_id 列，按 request_params 里的订单 id 匹配；须在订单删除前执行）
  run('sys_oper_log 清', `DELETE FROM sys_oper_log s WHERE EXISTS
    (SELECT 1 FROM erp_sale_order o WHERE o.order_no LIKE '${TAG}%' AND s.request_params LIKE '%' || o.id || '%')`)
  run('promo_detail 删', `DELETE FROM erp_sale_order_promo_detail WHERE order_id IN (${ORDER_SUBQ})`)
  run('ext_info 删', `DELETE FROM erp_sale_order_ext_info WHERE order_id IN (${ORDER_SUBQ})`)
  run('settlement 删', `DELETE FROM erp_sale_order_settlement WHERE order_id IN (${ORDER_SUBQ})`)
  run('deposit 删', `DELETE FROM erp_sale_order_deposit WHERE order_id IN (${ORDER_SUBQ})`)
  run('delivery_addr 删', `DELETE FROM erp_sale_order_delivery_address WHERE order_id IN (${ORDER_SUBQ})`)
  run('logistics 删', `DELETE FROM erp_sale_order_logistics WHERE order_id IN (${ORDER_SUBQ})`)
  run('order_item 删', `DELETE FROM erp_sale_order_item WHERE order_id IN (${ORDER_SUBQ})`)
  run('order 删', `DELETE FROM erp_sale_order WHERE order_no LIKE '${TAG}%'`)
  if (tries.length) console.log('  清理告警: ' + tries.join(' | '))
  return tries
}

// ══════════════ 主流程 ══════════════
;(async () => {
  let token = null
  console.log(`验收目标 ${BASE} / 标签 ${TAG}`)
  try {
    token = (await login()).token
    console.log(`登录成功: ${process.env.VERIFY_USER}`)

    const baseErpRow = one(`SELECT quantity, available_quantity, frozen_quantity FROM erp_stock WHERE ${FX} AND deleted=0`)
    BASE_ERP = baseErpRow ? { q: baseErpRow[0], a: baseErpRow[1], f: baseErpRow[2] } : null
    BASE_WMS = rowsOf(`SELECT id, quantity, available_quantity FROM wms_inventory WHERE ${FX} AND deleted=0`)
      .map(r => ({ id: r[0], q: r[1], a: r[2] }))
    console.log(`基线: erp_stock qty=${BASE_ERP && BASE_ERP.q} avail=${BASE_ERP && BASE_ERP.a} frozen=${BASE_ERP && BASE_ERP.f}; wms行数=${BASE_WMS.length}`)
    ok('前置：全局不变式 = 0', invariant() === 0, `drift=${invariant()}`)
    ok('前置：夹具库存充足(>=10)', !!BASE_ERP && Number(BASE_ERP.q) >= 10, `qty=${BASE_ERP && BASE_ERP.q}`)

    // ═══════════ A. #25/#26/#27 拣完发货 ═══════════
    section('A. 订单级「拣完发货」confirmShipment')
    const QA = 2
    const A = await createOrder(token, 'A', QA)
    console.log(`  A 订单 id=${A.id} no=${A.orderNo} qty=${QA}`)
    const ap = await toApproved(token, A)
    ok('A 提交/审批成功', Number(ap.submit.json?.code) === 200 && Number(ap.approve.json?.code) === 200,
      `submit=${ap.submit.json?.code} approve=${ap.approve.json?.code} ${ap.approve.text.slice(0, 120)}`)
    const frozenAfterApprove = num(one(`SELECT frozen_quantity FROM erp_stock WHERE ${FX} AND deleted=0`)[0])
    ok('A 审批后冻结量 = 订单量', frozenAfterApprove === QA, `frozen=${frozenAfterApprove}`)

    const qtyBefore = num(one(`SELECT quantity FROM erp_stock WHERE ${FX} AND deleted=0`)[0])
    const logsBefore = num(one(`SELECT count(*) FROM erp_stock_log WHERE ${FX} AND create_time >= '${START_TS}'`)[0])
    const ship = await req('POST', `/erp/sale/order/${A.id}/ship?warehouseId=${WAREHOUSE}`, { token })
    ok('A ship 接口返回 200', Number(ship.json?.code) === 200, `code=${ship.json?.code} ${ship.text.slice(0, 200)}`)

    const qtyAfter = num(one(`SELECT quantity FROM erp_stock WHERE ${FX} AND deleted=0`)[0])
    const frozenAfter = num(one(`SELECT frozen_quantity FROM erp_stock WHERE ${FX} AND deleted=0`)[0])
    ok('A1 erp_stock.quantity 恰好减一次（订单量）', qtyAfter === qtyBefore - QA, `${qtyBefore} -> ${qtyAfter}（期望 ${qtyBefore - QA}）`)
    ok('A1 erp_stock.frozen_quantity 归 0', frozenAfter === 0, `frozen=${frozenAfter}`)

    const ob = one(`SELECT id, outbound_no, status, stock_posted, stock_posted_time FROM erp_sale_outbound WHERE order_id=${A.id} ORDER BY id DESC LIMIT 1`)
    ok('A2 出库单存在且唯一', !!ob, ob ? `id=${ob[0]} no=${ob[1]}` : '无')
    if (ob) {
      ok('A2 status=10(SHIPPED)', num(ob[2]) === 10, `status=${ob[2]}`)
      ok('A2 stock_posted=1', num(ob[3]) === 1, `stock_posted=${ob[3]}`)
      ok('A2 stock_posted_time 非空', ob[4] && ob[4] !== 'null', `time=${ob[4]}`)
    }
    const it = one(`SELECT shipped_quantity FROM erp_sale_order_item WHERE order_id=${A.id} ORDER BY line_no LIMIT 1`)
    const ord = one(`SELECT shipped_quantity, unshipped_quantity, status FROM erp_sale_order WHERE id=${A.id}`)
    ok('A3 明细 shipped_quantity = 订单量', num(it[0]) === QA, `item.shipped=${it[0]}`)
    ok('A3 订单头 shipped_quantity = 订单量', num(ord[0]) === QA, `order.shipped=${ord[0]}`)
    ok('A3 订单 status=4', num(ord[2]) === 4, `status=${ord[2]} unshipped=${ord[1]}`)

    const dec = one(`SELECT count(*), min(source_no) FROM erp_stock_log WHERE ${FX} AND change_type='DECREASE' AND create_time >= '${START_TS}'`)
    const logsAfter = num(one(`SELECT count(*) FROM erp_stock_log WHERE ${FX} AND create_time >= '${START_TS}'`)[0])
    ok('A4 erp_stock_log 恰新增 1 条 DECREASE', num(dec[0]) === 1, `DECREASE=${dec[0]} 总新增=${logsAfter - logsBefore}`)
    ok('A4 DECREASE 来源单号 = 出库单号', ob && dec[1] === ob[1], `log.source_no=${dec[1]} outbound_no=${ob && ob[1]}`)

    // A5 重复 ship
    const qBefore2 = num(one(`SELECT quantity FROM erp_stock WHERE ${FX} AND deleted=0`)[0])
    const ship2 = await req('POST', `/erp/sale/order/${A.id}/ship?warehouseId=${WAREHOUSE}`, { token })
    const qAfter2 = num(one(`SELECT quantity FROM erp_stock WHERE ${FX} AND deleted=0`)[0])
    const ord2 = one(`SELECT shipped_quantity, status FROM erp_sale_order WHERE id=${A.id}`)
    const dec2 = num(one(`SELECT count(*) FROM erp_stock_log WHERE ${FX} AND change_type='DECREASE' AND create_time >= '${START_TS}'`)[0])
    ok('A5 重复 ship 被拒', Number(ship2.json?.code) !== 200, `code=${ship2.json?.code} msg=${(ship2.json?.message || '').slice(0, 80)}`)
    ok('A5 重复 ship 后库存无变化', qAfter2 === qBefore2, `${qBefore2} -> ${qAfter2}`)
    ok('A5 重复 ship 后履约量无变化', num(ord2[0]) === QA && num(ord2[1]) === 4, `shipped=${ord2[0]} status=${ord2[1]}`)
    ok('A5 重复 ship 未新增 DECREASE', dec2 === 1, `DECREASE=${dec2}`)
    ok('A6 不变式 = 0', invariant() === 0, `drift=${invariant()}`)

    // ═══════════ B. #20 发货数量守护 ═══════════
    section('B. 发货数量守护（超发必拒）')
    const QB = 3
    const B = await createOrder(token, 'B', QB)
    await toApproved(token, B)
    const st = (sid) => num(one(`SELECT count(*) FROM wms_ship_task WHERE source_order_id=${sid} AND deleted=0`)[0])
    const beforeB = st(B.id)
    const overPayload = {
      id: B.id, outboundNo: `${TAG}-B-OUT`, orderId: B.id, orderNo: B.orderNo,
      warehouseId: WAREHOUSE, warehouseName: WAREHOUSE_NAME, customerId: CUSTOMER, customerName: CUSTOMER_NAME,
      items: [{ productId: PRODUCT, productCode: PRODUCT_CODE, productName: PRODUCT_NAME, unit: UNIT, quantity: QB + 2 }],
    }
    const over = await req('POST', '/wms/erp/sale-outbound', { token, body: overPayload })
    ok('B 超发(合计 5 > 订购 3)被拒', Number(over.json?.code) !== 200 || /超发/.test(over.text),
      `code=${over.json?.code} msg=${(over.json?.message || over.text).slice(0, 160)}`)
    ok('B 超发响应含「超发」字样', /超发/.test(over.text), over.text.slice(0, 160))
    ok('B 超发未新建 wms_ship_task', st(B.id) === beforeB, `count=${st(B.id)}（前 ${beforeB}）`)

    const okPayload = { ...overPayload, items: [{ ...overPayload.items[0], quantity: QB }] }
    const good = await req('POST', '/wms/erp/sale-outbound', { token, body: okPayload })
    ok('B 合计 == 订购量创建成功', Number(good.json?.code) === 200, `code=${good.json?.code} ${good.text.slice(0, 160)}`)
    const bt = one(`SELECT id, task_no, source_order_id, source_order_no, total_quantity, status FROM wms_ship_task WHERE source_order_id=${B.id} AND deleted=0 ORDER BY id DESC LIMIT 1`)
    ok('B 恰好 1 张发货任务', st(B.id) === 1, `count=${st(B.id)}`)
    ok('B 任务 source_order_id = 订单 id', bt && bt[2] === String(B.id), `source_order_id=${bt && bt[2]}`)
    ok('B 任务 source_order_no = 出库单号', bt && bt[3] === `${TAG}-B-OUT`, `source_order_no=${bt && bt[3]}`)
    const bd = one(`SELECT count(*), max(expected_quantity) FROM wms_ship_detail WHERE ship_id=${bt && bt[0]} AND deleted=0`)
    ok('B 任务明细 1 行、数量 = 订购量', num(bd[0]) === 1 && num(bd[1]) === QB, `明细=${bd[0]} qty=${bd[1]}`)

    // ═══════════ C. #23 幂等 ═══════════
    section('C. 幂等（同一出库单重复下达不建第二张）')
    const again = await req('POST', '/wms/erp/sale-outbound', { token, body: okPayload })
    ok('C 重复下达返回 200', Number(again.json?.code) === 200, `code=${again.json?.code} ${again.text.slice(0, 160)}`)
    ok('C 该 source_order_id 未结束任务仍只有 1 张', st(B.id) === 1, `count=${st(B.id)}`)

    // ═══════════ D. #22 拣货完成 → 自动生成发货任务（#30 后 /sale-order 自动建任务） ═══════════
    // ⚠️ 2026-10-04 适配（#30）：receiveSaleOrder 现在自己建波次+拣货任务并回传真实任务号（PK…），
    //    旧脚本「只在响应里找 WV- 波次号、再手工 /wms/pick/task/save 造一张任务」的模型已废弃。
    //    本组改为：/sale-order 建单 → 取回真实任务与波次 → 直接驱动该任务走完 start/confirm/complete。
    //    另：审批若由工作流引擎驱动，终态由异步回调回写（approve 立即返回），故先等 status 落定到 2/3。
    section('D. 拣货完成 → 自动生成发货任务')
    const QD = 2
    const D = await createOrder(token, 'D', QD)
    await toApproved(token, D)
    let dStatus = null
    for (let i = 0; i < 50; i++) {
      dStatus = num(one(`SELECT status FROM erp_sale_order WHERE id=${D.id}`)[0])
      if (dStatus === 2 || dStatus === 3) break
      await new Promise(r => setTimeout(r, 100))
    }
    ok('D 订单已到可拣货状态(2/3)', dStatus === 2 || dStatus === 3, `status=${dStatus}`)

    // ⚠️ 待办 #33 之后：审批通过时**事件主通道**（SaleOrderReadyForPickEvent）已经把拣货任务建好了，
    // 此时直接调 HTTP 兜底端点会命中幂等跳过，返回「未创建拣货任务…」——那是新行为的正确表现。
    // 本组要覆盖的是「HTTP 兜底通道本身能建单」，故先删掉事件建出的单（模拟事件漏建）再调端点。
    const evTask = one(`SELECT id, wave_id FROM wms_pick_task WHERE source_order_id=${D.id} AND deleted=0 ORDER BY id DESC LIMIT 1`)
    if (evTask) {
      sql(`DELETE FROM wms_pick_detail WHERE task_id=${evTask[0]}`)
      sql(`DELETE FROM wms_pick_task WHERE id=${evTask[0]}`)
      if (evTask[1] && evTask[1] !== 'null') sql(`DELETE FROM wms_pick_wave WHERE id=${evTask[1]}`)
    }
    const erpIn = await req('POST', '/wms/erp/sale-order', { token, body: { id: D.id, orderNo: D.orderNo } })
    ok('D ERP 集成接单返回 200', Number(erpIn.json?.code) === 200, erpIn.text.slice(0, 160))
    ok('D 兜底通道回传真实拣货任务号(PK…)', /PK-\S+/.test(erpIn.json?.data || ''), `msg=${erpIn.json?.data}`)
    const dt0 = one(`SELECT id, wave_id FROM wms_pick_task WHERE source_order_id=${D.id} AND deleted=0 ORDER BY id DESC LIMIT 1`)
    const pkId = dt0 ? dt0[0] : null
    ok('D 生成本单拣货任务', !!pkId, `taskId=${pkId}`)
    if (dt0 && dt0[1] && dt0[1] !== 'null') WAVES.push(dt0[1])
    const dwave = pkId ? one(`SELECT item_count, total_quantity FROM wms_pick_wave WHERE id=${dt0[1]}`) : null
    ok('D 生成拣货波次且累计非 0', !!dwave && num(dwave[0]) > 0 && num(dwave[1]) > 0,
      `waveId=${dt0 && dt0[1]} item_count=${dwave && dwave[0]} total=${dwave && dwave[1]}`)

    const pkDet = one(`SELECT id FROM wms_pick_detail WHERE task_id=${pkId} AND deleted=0 ORDER BY line_no LIMIT 1`)

    const start = await req('POST', `/wms/pick/task/start?taskId=${pkId}&userId=1&userName=E2E28`, { token })
    ok('D 开始拣货', Number(start.json?.code) === 200, `${start.json?.code} ${start.text.slice(0, 140)}`)
    const conf = await req('POST', `/wms/pick/detail/confirm?detailId=${pkDet && pkDet[0]}&pickedQuantity=${QD}`, { token })
    ok('D 确认拣货明细', Number(conf.json?.code) === 200, `${conf.json?.code} ${conf.text.slice(0, 140)}`)

    const beforeD = st(D.id)
    const done = await req('POST', `/wms/pick/task/complete?taskId=${pkId}`, { token })
    ok('D 完成拣货', Number(done.json?.code) === 200, `${done.json?.code} ${done.text.slice(0, 140)}`)
    const dt = one(`SELECT id, pick_task_id, source_order_id, source_order_no, total_quantity FROM wms_ship_task WHERE source_order_id=${D.id} AND deleted=0 ORDER BY id DESC LIMIT 1`)
    ok('D 完成后生成 1 张发货任务', st(D.id) === beforeD + 1 && st(D.id) === 1, `count=${st(D.id)}（前 ${beforeD}）`)
    ok('D 发货任务 pick_task_id = 拣货任务 id', dt && dt[1] === String(pkId), `pick_task_id=${dt && dt[1]} 期望 ${pkId}`)
    ok('D 发货任务 source_order_id = 销售订单 id', dt && dt[2] === String(D.id), `source_order_id=${dt && dt[2]}`)
    const dd = one(`SELECT count(*), max(expected_quantity) FROM wms_ship_detail WHERE ship_id=${dt && dt[0]} AND deleted=0`)
    ok('D 发货明细数量 = 实拣量', num(dd[0]) === 1 && num(dd[1]) === QD, `明细=${dd[0]} qty=${dd[1]}`)

    const done2 = await req('POST', `/wms/pick/task/complete?taskId=${pkId}`, { token })
    ok('D 重复完成被拒（状态门控）', Number(done2.json?.code) !== 200, `${done2.json?.code} ${done2.text.slice(0, 100)}`)
    ok('D 重复完成未建第二张', st(D.id) === 1, `count=${st(D.id)}`)

    ok('结束前不变式 = 0', invariant() === 0, `drift=${invariant()}`)
  } catch (e) {
    fail++
    console.error(`\n!! 异常中止: ${e.message}`)
    console.error(e.stack)
  } finally {
    const warns = cleanup()
    // 清理后校验
    const drift = invariant()
    console.log(`\n[清理后] 不变式 drift=${drift}`)
    const leftOrders = num(one(`SELECT count(*) FROM erp_sale_order WHERE order_no LIKE '${TAG}%'`)[0])
    const leftShip = num(one(`SELECT count(*) FROM wms_ship_task WHERE source_order_no LIKE '${TAG}%'`)[0])
    const leftOut = num(one(`SELECT count(*) FROM erp_sale_outbound WHERE outbound_no LIKE '${TAG}%'`)[0])
    const leftLog = num(one(`SELECT count(*) FROM erp_stock_log WHERE ${FX} AND create_time >= '${START_TS}'`)[0])
    const leftWlog = num(one(`SELECT count(*) FROM wms_inventory_log WHERE ${FX} AND create_time >= '${START_TS}'`)[0])
    const leftPick = num(one(`SELECT count(*) FROM wms_pick_task WHERE task_no LIKE '${TAG}%'`)[0])
    const leftWave = num(one(`SELECT count(*) FROM wms_pick_wave WHERE id IN (${WAVES.length ? WAVES.join(',') : '-1'})`)[0])
    const stockNow = one(`SELECT quantity, available_quantity, frozen_quantity FROM erp_stock WHERE ${FX} AND deleted=0`)
    const wmsNow = one(`SELECT sum(quantity), sum(available_quantity) FROM wms_inventory WHERE ${FX} AND deleted=0`)
    console.log(`[残留] order=${leftOrders} ship_task=${leftShip} outbound=${leftOut} stock_log(测试期)=${leftLog}`
      + ` wms_inv_log=${leftWlog} pick_task=${leftPick} wave=${leftWave}`)
    console.log(`[库存还原] erp_stock=${stockNow && stockNow.join('/')}（基线 ${BASE_ERP && [BASE_ERP.q, BASE_ERP.a, BASE_ERP.f].join('/')}）`
      + ` wms_inventory.qty/avail=${wmsNow && wmsNow.join('/')}（基线 ${BASE_WMS[0] && [BASE_WMS[0].q, BASE_WMS[0].a].join('/')}）`)
    ok('库存已还原到基线(qty/avail/frozen)',
      stockNow && stockNow[0] === BASE_ERP.q && stockNow[1] === BASE_ERP.a && stockNow[2] === BASE_ERP.f
      && wmsNow && wmsNow[0] === BASE_WMS[0].q && wmsNow[1] === BASE_WMS[0].a,
      `erp=${stockNow && stockNow.join('/')} wms=${wmsNow && wmsNow.join('/')}`)
    ok('清理后不变式 = 0', drift === 0, `drift=${drift}`)
    ok('无订单残留', leftOrders === 0, `left=${leftOrders}`)
    ok('无出库单残留', leftOut === 0, `left=${leftOut}`)
    ok('无发货任务残留', leftShip === 0, `left=${leftShip}`)
    if (warns.length) ok('清理无告警', false, warns.join(' | '))
  }
  console.log(`\n结果: PASS=${pass} FAIL=${fail}`)
  console.log('RESULTS_JSON ' + JSON.stringify(results))
  if (fail > 0) process.exitCode = 1
})()
