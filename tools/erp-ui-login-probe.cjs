/**
 * 探路：打开 pc-admin 登录页，dump 表单元素，确认自动化登录要填哪些控件。
 * 运行： NODE_PATH=I:/AI-Ready/frontend/node_modules node tools/erp-ui-login-probe.cjs
 */
const path = require('path')
const { chromium } = require('playwright')

const OUT = path.join(__dirname, 'out')
const sleep = ms => new Promise(r => setTimeout(r, ms))

;(async () => {
  const browser = await chromium.launch({ headless: true })
  const page = await browser.newPage({ viewport: { width: 1600, height: 900 }, locale: 'zh-CN' })
  page.on('console', m => { if (m.type() === 'error') console.log('[console.error]', m.text().slice(0, 200)) })

  await page.goto('http://127.0.0.1:5656/login', { waitUntil: 'domcontentloaded', timeout: 60000 })
  await sleep(5000)
  console.log('URL:', page.url())

  const dump = await page.evaluate(() => {
    const vis = e => e.offsetParent !== null
    const inputs = [...document.querySelectorAll('input')].filter(vis).map(e => ({
      type: e.type, name: e.name, id: e.id, placeholder: e.placeholder, cls: String(e.className).slice(0, 60),
    }))
    const buttons = [...document.querySelectorAll('button')].filter(vis).map(e => (e.innerText || '').trim())
    const tabs = [...document.querySelectorAll('[class*=tab],[role=tab]')].filter(vis).map(e => (e.innerText || '').trim()).filter(Boolean)
    const imgs = [...document.querySelectorAll('img')].filter(vis).map(e => (e.src || '').slice(0, 60))
    return { inputs, buttons, tabs: [...new Set(tabs)].slice(0, 20), imgs, title: document.title }
  })
  console.log(JSON.stringify(dump, null, 1))
  await page.screenshot({ path: path.join(OUT, 'login-probe.png'), fullPage: false })
  console.log('截图 → tools/out/login-probe.png')
  await browser.close()
})()
