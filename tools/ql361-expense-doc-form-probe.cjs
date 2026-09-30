/* ql361「费用单」新增页对标探针
 *
 * 目的：费用单明细里的「费用名称」到底是**自由输入**还是**从费用科目里选**（用户 2026-09-30 反馈
 *      "费用名称是费用科目，应该是用户选的"）。抓取：
 *       ① 页面截图
 *       ② 明细表格表头 / 行结构
 *       ③ 「费用名称」列被点开时的弹层（下拉 / 科目树 / 弹窗）
 *       ④ 该页加载的页面级 JS（desktop/views/**）——dojo 的字段定义通常写在里面
 *
 * 运行： cd frontend && node ../tools/ql361-expense-doc-form-probe.cjs
 */
const { chromium } = require('I:/AI-Ready/frontend/node_modules/playwright');
const fs = require('fs');
const path = require('path');
const { cred } = require('./credentials.cjs');

const OUT = path.resolve(__dirname, '../tool-results/ql361/expense-doc-form');
fs.mkdirSync(OUT, { recursive: true });

const dumpStructure = (page) => page.evaluate(() => {
  const txt = el => (el ? (el.innerText || '').trim().replace(/\s+/g, ' ') : '');
  const vis = el => el && el.offsetParent !== null;
  const r = { url: location.href };

  r.desktopTabs = [...document.querySelectorAll('.dijitTab')].filter(vis).map(txt).filter(Boolean);

  const panels = [...document.querySelectorAll('[role=tabpanel], .dijitTabPane')].filter(vis);
  const panel = panels.sort((a, b) => (b.innerText || '').length - (a.innerText || '').length)[0];
  r.panelText = (panel?.innerText || '').slice(0, 4000);

  r.buttons = [...new Set([...document.querySelectorAll('button, [class*=btn], a[class*=button], [role=button]')]
    .filter(vis).map(txt).filter(t => t && t.length < 20))];

  // 明细表格：dgrid 有 header / row
  r.dgrids = [...document.querySelectorAll('.dgrid')].filter(vis).length;
  r.headers = [...document.querySelectorAll('.dgrid-header .dgrid-cell, [role=columnheader], th')]
    .filter(vis).map(txt).filter(Boolean).slice(0, 60);
  const rows = [...document.querySelectorAll('.dgrid-row, tbody tr')].filter(vis).slice(0, 5);
  r.rows = rows.map(tr => [...tr.querySelectorAll('.dgrid-cell, td')].map(td => txt(td)).slice(0, 20));

  // 表头列的 class（dgrid 的列 id 常能看出字段名）
  r.headerCells = [...document.querySelectorAll('.dgrid-header .dgrid-cell, th')].filter(vis)
    .map(el => ({ text: txt(el), id: el.id || '', cls: String(el.className).slice(0, 80), colId: el.getAttribute('data-col-id') || '' }))
    .slice(0, 60);

  // 单头字段（label + 当前值）
  r.formLabels = [...document.querySelectorAll('label, .form-item, [class*=formItem], [class*=field]')]
    .filter(vis).map(txt).filter(t => t && t.length < 40).slice(0, 80);

  return r;
});

const dumpPopups = (page) => page.evaluate(() => {
  const txt = el => (el ? (el.innerText || '').trim() : '');
  const vis = el => el && el.offsetParent !== null;
  const cands = [...document.querySelectorAll('[role=dialog], [class*=dialog], [class*=Dialog], [class*=popup], [class*=Popup], [class*=dropdown], [class*=Dropdown], [class*=tree], [class*=Tree]')]
    .filter(vis).map(c => ({
      cls: String(c.className).slice(0, 90),
      text: txt(c).slice(0, 1500),
      rows: [...c.querySelectorAll('tr, .dgrid-row, li')].filter(vis).map(e => txt(e)).filter(Boolean).slice(0, 30),
    }))
    .filter(d => d.text && d.text.length > 5);
  cands.sort((a, b) => b.text.length - a.text.length);
  return cands.slice(0, 4);
});

(async () => {
  const browser = await chromium.launch({ headless: true });
  const ctx = await browser.newContext({ viewport: { width: 1680, height: 950 }, locale: 'zh-CN' });
  const page = await ctx.newPage();

  const jsUrls = new Set();
  page.on('request', r => {
    const u = r.url();
    if (/\.js(\?|$)/.test(u) && !/dojo|dijit|dojox|require|jquery|bootstrap|log4j/.test(u)) jsUrls.add(u);
  });

  await page.goto('https://www.ql361.com/Account/Logon', { waitUntil: 'networkidle', timeout: 45000 }).catch(() => {});
  await page.fill('input[placeholder="请输入手机号/用户名"]', cred('ql361', 'username', 'QL361_USER')).catch(() => {});
  await page.fill('#pwd', cred('ql361', 'password', 'QL361_PWD')).catch(() => {});
  await page.click('button.logon_button').catch(() => {});
  for (let i = 0; i < 25; i++) {
    await page.waitForTimeout(1000);
    if (!page.url().includes('/Account/Logon')) break;
  }
  await page.waitForTimeout(8000);
  console.log('LOGGED_IN', page.url());
  await page.keyboard.press('Escape').catch(() => {});
  await page.evaluate(() => {
    document.querySelectorAll('.dojoxDialogCloseIcon,.lk-dialog-close,[title=关闭],[aria-label=Close]').forEach(b => b.click());
  }).catch(() => {});
  await page.waitForTimeout(1500);

  // ── 财务 → 费用单（ql361 里费用单是双入口：点菜单名进**新增页**）──
  await page.locator('a.menu-0-item', { hasText: '财务' }).first().click({ force: true });
  await page.waitForTimeout(2000);
  const menuTexts = await page.evaluate(() => [...document.querySelectorAll('.popupmenu__nav-text')].map(e => (e.innerText || '').trim()));
  fs.writeFileSync(path.join(OUT, 'menu-items.json'), JSON.stringify(menuTexts, null, 1));
  console.log('MENU ITEMS:', JSON.stringify(menuTexts.slice(0, 60)));

  // 有些二级项要先 hover 分组
  for (const grpName of ['费用', '资金', '应收应付']) {
    const g = page.locator('.popupmenu__nav-text', { hasText: grpName }).first();
    if (await g.count()) { await g.hover().catch(() => {}); await page.waitForTimeout(700); }
  }
  const clicked = await page.evaluate(() => {
    const norm = s => (s || '').trim().replace(/\s+/g, '');
    const el = [...document.querySelectorAll('.popupmenu__nav-text')].find(e => norm(e.innerText) === '费用单');
    if (el) { el.click(); return 'click-text'; }
    return '';
  });
  console.log('CLICK 费用单:', clicked);
  await page.waitForTimeout(9000);

  await page.screenshot({ path: path.join(OUT, '01-form.png'), fullPage: false });
  const struct = await dumpStructure(page);
  fs.writeFileSync(path.join(OUT, '01-structure.json'), JSON.stringify(struct, null, 1));
  console.log('TABS:', JSON.stringify(struct.desktopTabs));
  console.log('HEADERS:', JSON.stringify(struct.headers));
  console.log('ROWS:', JSON.stringify(struct.rows));
  console.log('HEADERCELLS:', JSON.stringify(struct.headerCells.slice(0, 30)));
  console.log('PANELTEXT:', JSON.stringify((struct.panelText || '').slice(0, 1200)));

  // ── 点开明细「费用名称」单元格，看是什么控件 ──
  const feeColIdx = await page.evaluate(() => {
    const cells = [...document.querySelectorAll('.dgrid-header .dgrid-cell')];
    return cells.findIndex(c => /费用名称|费用项/.test(c.innerText || ''));
  });
  console.log('费用名称列索引:', feeColIdx);

  if (feeColIdx >= 0) {
    const target = page.locator('.dgrid-row').first().locator('.dgrid-cell').nth(feeColIdx);
    if (await target.count()) {
      await target.dblclick({ force: true }).catch(() => {});
      await page.waitForTimeout(2000);
      await page.screenshot({ path: path.join(OUT, '02-cell-editor.png') });
      const p1 = await dumpPopups(page);
      fs.writeFileSync(path.join(OUT, '02-cell-editor.json'), JSON.stringify(p1, null, 1));
      console.log('CELL POPUPS:', JSON.stringify(p1).slice(0, 2500));

      // 再试单击/下拉箭头
      await page.keyboard.press('Escape').catch(() => {});
      await page.waitForTimeout(800);
      await target.click({ force: true }).catch(() => {});
      await page.waitForTimeout(1500);
      await page.screenshot({ path: path.join(OUT, '03-cell-click.png') });
      const p2 = await dumpPopups(page);
      fs.writeFileSync(path.join(OUT, '03-cell-click.json'), JSON.stringify(p2, null, 1));
      console.log('CELL CLICK POPUPS:', JSON.stringify(p2).slice(0, 2500));
    }
  }

  fs.writeFileSync(path.join(OUT, 'js-urls.json'), JSON.stringify([...jsUrls], null, 1));
  console.log('JS URLS:', JSON.stringify([...jsUrls].slice(0, 40)));

  await browser.close();
})().catch(e => { console.error('FAILED', e); process.exit(1); });
