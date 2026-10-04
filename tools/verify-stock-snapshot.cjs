#!/usr/bin/env node
/**
 * STK-BREAK-04 验证：erp_stock 展示快照列不再为空（2026-09-21）
 *
 * 要防的是这条链路上真实存在的问题：`erp_stock` 有一组冗余展示列
 * （product_name / product_code / unit / warehouse_name），但写入口口径不一致 ——
 * `recordStockIn`、`saveInitialStock` 会带上它们，而 `increaseStock`、`checkStock`
 * 只收 id（调用方如 wms 的 ERP 轨镜像、盘点调整**无从传入**）⇒ 新建的行天然空快照；
 * 而期初库存列表的「仓库」列是**直接取快照、没有 COALESCE 回退**的。
 *
 * 三向断言（缺一条都可能是假绿）：
 *   ① 存量回填：迁移 V11.449.0 之后，所有行的 product_name / warehouse_name 非空；
 *   ② 新建补齐：走**库存调整单**绝对量写入口（`adjustToAbsolute`，只传 id）建出的
 *      **新行**快照有值（证明确实改在写入口上，而不是只靠一条 UPDATE 迁移糊过去）；
 *   ③ 自愈：把某行快照人为清空后再触发一次写路径，值应被补回（证明不是一次性的）。
 *
 * 用法：node tools/verify-stock-snapshot.cjs
 * 凭据：VERIFY_USER / VERIFY_PASS / VERIFY_TENANT —— **只走环境变量**，脚本内不内置
 *       任何账号/密码；VERIFY_TENANT 必须是**拥有下方夹具的那个业务租户**名。
 * 夹具：全部可用环境变量覆盖（TEST_TENANT_ID / TEST_PRODUCT_ID / TEST_WAREHOUSE_ID /
 *       TEST_PRODUCT_NAME / TEST_PRODUCT_CODE / TEST_PRODUCT_UNIT / TEST_WAREHOUSE_NAME）。
 *       默认值是 devdb 中真实存在的**业务租户**档案数据（tenant_id != 1），非凭据。
 * 副作用：会创建 1 行 (测试商品 × 默认仓库) 的库存并在 finally 里硬删除；另落若干张
 *       source_batch='VERIFY-SNAPSHOT' 的库存调整单，同样在 finally 里删除。
 *
 * ── 2026-10-04 变更（必须知道，否则会以为脚本坏了）──────────────────────────
 * 原实现用 `POST /erp/stock/increase` 制造写入。该端点**已删除** —— 它直接调
 * `StockService.increaseStock`，不落任何单据、不发任何事件通知，是"改了 erp_stock 却不通知
 * wms 库位账"的写入口（见 docs/库存扣减点裁决书-20261004.md / 本轮的 #16 清单）。
 * 现改走**库存调整单**：
 *   `insertAdjustmentDraft()` 落草稿(source=MANUAL) → `POST /erp/stock/adjustment/post-pending`
 *   → 过账经 `StockService.adjustToAbsolute`（绝对量唯一写入口，新建与更新**两个分支都** fillSnapshot）。
 * 调整单没有 HTTP 建单端点（只有 post / post-pending，刻意如此：不让外部系统直调业务端点），
 * 故草稿由本脚本经 tools/sql.cjs 落库。
 *
 * ── 夹具从平台租户改到业务租户（2026-10-04，待办 #24）────────────────────────
 * 原夹具把 `tenant_id = 1`（平台租户）与测试商品/仓库写死在脚本里。但平台租户按设计
 * **不能写业务数据**：devdb 实测 `POST /erp/stock/adjustment/post-pending` 首轮 applied=0，
 * fail_reason=「平台租户未选择目标租户，不能在 erp_stock 写业务数据」（要等 30s 调度器
 * 换到具体租户上下文才成功）⇒ ②新建补齐 / ③自愈 两条断言在平台租户下**必然失败**，
 * 脚本长期处于"改过了但跑不绿"的状态。
 * 现改为**业务租户夹具**（默认取 devdb 中真实存在的业务租户档案数据，可用 TEST_* 环境
 * 变量覆盖），并加前置守卫：解析出的 tenant_id 若为 1，立即带清晰原因退出。
 */
const { execFileSync } = require('child_process')
const path = require('path')

const PORT = process.env.PORT || '5655'
const BASE = `http://localhost:${PORT}/api`
const REPO = path.resolve(__dirname, '..')
// 登录凭据**只走环境变量**（脚本内不内置任何账号/密码）。
// ②③ 要**写库存**，必须是**业务租户**会话 —— 平台租户（tenant_id=1，系统租户）会被
// 「平台租户未选择目标租户，不能在 erp_stock 写业务数据」的拦截器挡住（devdb 实测：
// post-pending 首轮 applied=0，fail_reason 即该句；30s 后调度器换租户上下文才成功）。
// VERIFY_TENANT 必须是**拥有下方夹具的那个业务租户**名。
const ADMIN = {
  u: process.env.VERIFY_USER,
  p: process.env.VERIFY_PASS,
  t: process.env.VERIFY_TENANT,
}
const MISSING_ENV = ['VERIFY_USER', 'VERIFY_PASS', 'VERIFY_TENANT'].filter(k => !process.env[k])
if (MISSING_ENV.length) {
  console.error(`缺少环境变量: ${MISSING_ENV.join(', ')}`
    + '（凭据只走环境变量，脚本内不内置账号密码）')
  process.exit(1)
}

// 夹具：默认值取自 devdb 中**真实存在**的业务租户（tenant_id != 1）档案数据，均为非敏感
// 业务数据，可用 TEST_* 环境变量覆盖。默认组合（商品 2106386390181736448 × 仓库
// 2106386413200076800）在当前 devdb 中**没有** erp_stock 行，配合 finally 前的 cleanup
// 可确保 adjustToAbsolute 走"新建"分支；商品与仓库同属业务租户
// 2104228493089542145（肃州区皇朝酒店用品商行）。
const TEST_TENANT_ID = String(process.env.TEST_TENANT_ID || '2104228493089542145')
const TEST_PRODUCT_ID = String(process.env.TEST_PRODUCT_ID || '2106386390181736448')
const TEST_WAREHOUSE_ID = String(process.env.TEST_WAREHOUSE_ID || '2106386413200076800')
const EXPECT_NAME = process.env.TEST_PRODUCT_NAME || '妙可蓝多精制芝士碎'
const EXPECT_CODE = process.env.TEST_PRODUCT_CODE || 'hcmkld01'
const EXPECT_UNIT = process.env.TEST_PRODUCT_UNIT || '袋'
const EXPECT_WAREHOUSE = process.env.TEST_WAREHOUSE_NAME || '配送中心'

// 前置守卫：平台租户（tenant_id=1）按设计不能写业务数据，夹具落到它上面 ②③ 必然失败。
// 与其让脚本"看起来改了但仍跑不绿"，不如在产生任何副作用前直接退出并说清原因。
if (TEST_TENANT_ID === '1') {
  console.error('夹具租户为平台租户（tenant_id=1）——平台租户不能写业务数据'
    + '（会被「平台租户未选择目标租户」拦截器挡住），②③ 必然失败。'
    + '请改用业务租户夹具，或经 TEST_TENANT_ID / TEST_PRODUCT_ID / TEST_WAREHOUSE_ID'
    + ' 传入真实业务租户数据。')
  process.exit(1)
}

let pass = 0, fail = 0
const ok = (n, c, e = '') => {
  if (c) { pass++; console.log(`  [PASS] ${n}${e ? ' — ' + e : ''}`) }
  else { fail++; console.log(`  [FAIL] ${n}${e ? ' — ' + e : ''}`) }
}
const section = (t) => console.log(`\n${t}`)

function sql(stmt) {
  return execFileSync('node', [path.join(REPO, 'tools', 'sql.cjs'), stmt], {
    cwd: REPO, encoding: 'utf8', maxBuffer: 8 * 1024 * 1024,
  })
}

/** 解析 sql.cjs 的表格输出（表头 / 分隔线 / 数据行 / 末尾 `(N rows)`） */
function rowsOf(stmt) {
  const lines = sql(stmt).replace(/\r/g, '').trim().split('\n')
    .filter(l => l.trim() && !/^\(\d+ rows\)$/.test(l.trim()) && !/^-+$/.test(l.trim()))
  return lines.slice(1).map(l => l.split('|').map(s => s.trim()))
}

async function req(method, p, { token, body } = {}) {
  const res = await fetch(BASE + p, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  const text = await res.text()
  let json = null
  try { json = JSON.parse(text) } catch { /* 非 JSON */ }
  return { status: res.status, json, text }
}

async function login(user) {
  const cap = await req('GET', '/auth/captcha')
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

const TEST_WHERE = `product_id = ${TEST_PRODUCT_ID} AND warehouse_id = ${TEST_WAREHOUSE_ID} AND tenant_id = ${TEST_TENANT_ID}`
const cleanup = () => {
  try { sql(`DELETE FROM erp_stock WHERE ${TEST_WHERE}`) } catch (e) { console.log('  [清理失败] ' + e.message) }
  // 派生账也要清：夹具业务租户开通了 wms 时，过账经 StockAbsoluteSetEvent 会派生仓库级
  // wms_inventory 行。只删 erp_stock 会留下孤儿库位行 ⇒ Σ(erp_stock) ≠ Σ(wms_inventory)。
  // （旧版脚本用平台租户时就正是这样留下过 1 组漂移，2026-10-04 实测发现并清理。）
  try { sql(`DELETE FROM wms_inventory_log WHERE ${TEST_WHERE}`) } catch (e) { console.log('  [清理库位流水失败] ' + e.message) }
  try { sql(`DELETE FROM wms_inventory WHERE ${TEST_WHERE}`) } catch (e) { console.log('  [清理库位账失败] ' + e.message) }
  try {
    sql(`DELETE FROM erp_stock_adjustment_item WHERE adjustment_id IN `
      + `(SELECT id FROM erp_stock_adjustment WHERE source = 'MANUAL' AND source_batch LIKE 'VERIFY-SNAPSHOT%')`)
    sql(`DELETE FROM erp_stock_adjustment WHERE source = 'MANUAL' AND source_batch LIKE 'VERIFY-SNAPSHOT%'`)
  } catch (e) { console.log('  [清理调整单失败] ' + e.message) }
}

/**
 * 落一张库存调整单草稿（绝对量：把 (product, warehouse) 置为 qtyAfter），供 post-pending 过账。
 *
 * **必须一条语句原子插入「头 + 明细」**：若是先后两条 INSERT，会存在「头已存在、明细还没插」的空档，
 * 而后端每 30 秒的 `StockAdjustmentServiceImpl.scheduledPostPending` 会在这个空档把单据捞走 →
 * `listItems` 为空 → 单被标成 POSTED（total=0），库存永远不会写，脚本随后的 post-pending 只能返回 0。
 * 用数据修改型 CTE（`WITH h AS (INSERT ... RETURNING id) INSERT ... SELECT ... FROM h`）一条语句落库即可消除竞态。
 *
 * 调整单必填 source_batch / idempotency_key（NOT NULL）。**source_batch 必须每张草稿唯一**：
 * erp_stock_adjustment_item 上有唯一约束 uk_stock_adj_item_biz_key(tenant_id, source_batch, warehouse_id, product_id)，
 * 若所有草稿共用一个固定批次名，第二次建草稿必然撞唯一键。故用 `${key}`（前缀仍是 VERIFY-SNAPSHOT，
 * 便于 finally 按 LIKE 前缀清理）。
 *
 * tenant_id 必须写成夹具业务租户：post-pending 按会话租户过滤，且调整单/明细都受租户拦截器约束。
 * 明细只传 productId/warehouseId（product_name 等留空）——正是要验的「只传 id 的写入口也要补全快照」。
 */
function insertAdjustmentDraft(productId, warehouseId, qtyAfter) {
  const key = `VERIFY-SNAPSHOT-${Date.now()}-${productId}`
  sql(`WITH h AS (
        INSERT INTO erp_stock_adjustment(id, tenant_id, adjust_no, source, source_batch, adjust_reason,
          warehouse_id, status, idempotency_key, item_count, diff_quantity, deleted, create_time, update_time)
        VALUES ((SELECT COALESCE(MAX(id), 9000000000000000000) + 1 FROM erp_stock_adjustment),
          ${TEST_TENANT_ID}, '${key}', 'MANUAL', '${key}', 'snapshot-verify', ${warehouseId}, 'DRAFT',
          '${key}', 1, ${qtyAfter}, 0, now(), now())
        RETURNING id
      )
      INSERT INTO erp_stock_adjustment_item(id, tenant_id, adjustment_id, source_batch, warehouse_id, product_id,
        qty_before, qty_after, diff_qty, applied, deleted, create_time, update_time)
      SELECT (SELECT COALESCE(MAX(id), 9000000000000000000) + 1 FROM erp_stock_adjustment_item),
        ${TEST_TENANT_ID}, h.id, '${key}', ${warehouseId}, ${productId},
        0, ${qtyAfter}, ${qtyAfter}, false, 0, now(), now()
      FROM h`)
}

;(async () => {
  console.log(`验证目标: ${BASE}`)
  try {
    cleanup() // 先清上一次可能的残留，保证 adjustToAbsolute 一定走"新建"分支

    const token = await login(ADMIN)
    console.log(`登录成功: ${ADMIN.u}`)

    // ══════════ ① 存量回填（迁移 V11.449.0）══════════
    section('① 存量回填 —— 迁移后所有行的展示列都不为空')
    const nullRows = rowsOf(`SELECT count(*) FROM erp_stock WHERE deleted = 0 `
      + `AND (product_name IS NULL OR product_name = '' OR warehouse_name IS NULL OR warehouse_name = '')`)
    ok('没有「商品名或仓库名为空」的库存行', Number(nullRows[0][0]) === 0, `空行数=${nullRows[0][0]}`)

    const total = rowsOf(`SELECT count(*) FROM erp_stock WHERE deleted = 0`)
    ok('前置：库里确实有库存行（不是靠"没有数据"蒙对的）', Number(total[0][0]) > 0, `行数=${total[0][0]}`)

    // ══════════ ② 新建行补齐（走真实写路径）══════════
    section('② 新建补齐 —— 只传 id 的绝对量写入口（库存调整单）也要写全快照')
    insertAdjustmentDraft(TEST_PRODUCT_ID, TEST_WAREHOUSE_ID, 7)
    const inc = await req('POST', '/erp/stock/adjustment/post-pending', { token })
    // ⚠️ post-pending 返回的是**裸 Integer**（后端 ResponseEntity<Integer>），不是 { code, data } 包装。
    // 它只统计**本次 HTTP 调用**过账的明细数；后端每 30s 的调度器可能已抢先过账（此时 body=0）。
    // 只要 HTTP 200 即说明通路正常；「过账是否真的发生」由紧接其后的 erp_stock 行断言判定。
    ok('调整单过账请求成功（HTTP 200）', inc.status === 200,
      `status=${inc.status} body=${JSON.stringify(inc.json)}`
      + (Number(inc.json) === 0 ? '（可能已被 30s 调度器先行过账，非失败）' : ''))

    const created = rowsOf(`SELECT product_name, product_code, unit, warehouse_name, quantity FROM erp_stock WHERE ${TEST_WHERE}`)
    ok('新行已建出且只有 1 行', created.length === 1, JSON.stringify(created))
    if (created.length === 1) {
      const [name, code, unit, whName, qty] = created[0]
      ok('product_name 由档案补齐', name === EXPECT_NAME, `实际=${name}`)
      ok('product_code 由档案补齐', code === EXPECT_CODE, `实际=${code}`)
      ok('unit 由档案补齐', unit === EXPECT_UNIT, `实际=${unit}`)
      ok('warehouse_name 由档案补齐', whName === EXPECT_WAREHOUSE, `实际=${whName}`)
      ok('数量写入正确', Number(qty) === 7, `实际=${qty}`)
    }

    // ══════════ ③ 自愈：清空后再写一次应补回 ══════════
    section('③ 自愈 —— 历史空快照行被任何写路径碰过即补齐')
    sql(`UPDATE erp_stock SET product_name = NULL, product_code = NULL, warehouse_name = NULL WHERE ${TEST_WHERE}`)
    const cleared = rowsOf(`SELECT product_name FROM erp_stock WHERE ${TEST_WHERE}`)
    ok('前置：已人为把快照清空', cleared[0][0] === 'null', `实际=${cleared[0][0]}`)

    insertAdjustmentDraft(TEST_PRODUCT_ID, TEST_WAREHOUSE_ID, 8)
    await req('POST', '/erp/stock/adjustment/post-pending', { token })
    const healed = rowsOf(`SELECT product_name, warehouse_name, quantity FROM erp_stock WHERE ${TEST_WHERE}`)
    ok('再次写入后 product_name 被补回', healed[0][0] === EXPECT_NAME, `实际=${healed[0][0]}`)
    ok('再次写入后 warehouse_name 被补回', healed[0][1] === EXPECT_WAREHOUSE, `实际=${healed[0][1]}`)
    ok('数量累加为 8（未被补快照的动作改坏）', Number(healed[0][2]) === 8, `实际=${healed[0][2]}`)

  } catch (e) {
    fail++
    console.error(`\n!! 异常中止: ${e.message}`)
  } finally {
    section('清理')
    cleanup()
    const left = rowsOf(`SELECT count(*) FROM erp_stock WHERE ${TEST_WHERE}`)
    console.log(`  [清理] 测试行已删除（剩余 ${left[0][0]} 行）`)
  }

  console.log(`\n结果: PASS=${pass} FAIL=${fail}`)
  if (fail > 0) process.exitCode = 1
})()
