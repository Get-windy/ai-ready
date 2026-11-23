/**
 * 全菜单路由验证（真实环境：Mega Sidebar + 悬停弹出面板）
 *
 * 旧版实测无效的原因：用 `.ant-menu-item` 取菜单，而 PC 管理端桌面端侧栏
 * 根本不是 AntD Menu（只有移动端 Drawer 里才有 a-menu），因此取到 0 个元素、
 * 循环 0 次，"测试通过"其实是空跑。
 *
 * 真实结构：
 *   一级菜单     .mega-sidebar-item（hover 才弹面板，面板 Teleport 到 body）
 *   弹出面板     .mega-menu-panel
 *   叶子入口     a.mega-menu-item-link（@click 导航，无 href）
 *   历史/添加    .mega-menu-tag-btn（双入口的第二个路由，默认不点）
 *
 * 覆盖范围：每个一级菜单只取前 MAX_LEAVES_PER_GROUP 个叶子入口（默认 6），
 * 避免一次点几百页导致超时；全量扫描见 full-scan.spec.ts。
 */
import { test, expect, type ConsoleMessage, type Page } from '@playwright/test'
import { login, describeUrl } from './helpers/auth'

/** 每个一级菜单最多验证的叶子数 */
const MAX_LEAVES_PER_GROUP = 2
/** 每次点击后等待渲染的时间 */
const SETTLE_MS = 1200

interface LeafResult {
  group: string
  menu: string
  path: string
  title: string
  bodyLen: number
  status: 'PASS' | '404' | '500' | 'BLANK' | 'ERROR'
  consoleErrors: string[]
  detail: string
}

const results: LeafResult[] = []
/** 收集断言失败信息（不立即抛错，先把整轮跑完再统一报） */
const problems: string[] = []

/** 从页面文本判断 404 / 500 */
async function detectErrorPage(page: Page) {
  const mainText = await page
    .locator('#main-content')
    .innerText({ timeout: 3000 })
    .catch(() => '')
  const has404El = (await page.locator('.not-found').count().catch(() => 0)) > 0
  const has500El = (await page.locator('.error-page').count().catch(() => 0)) > 0
  const is404 = has404El || /404|页面不存在/.test(mainText)
  const is500 = has500El || /500|服务器出错|Server Error/.test(mainText)
  return { mainText, is404, is500 }
}

/**
 * 悬停第 index 个一级菜单，等待面板出现并返回面板内所有叶子入口的文本。
 * 面板会随 hover 关闭，因此每次点击后都要重新调用本函数。
 */
async function hoverGroupAndReadLeaves(page: Page, index: number): Promise<{ group: string; leaves: string[] }> {
  const items = page.locator('.mega-sidebar-item')
  const item = items.nth(index)
  await item.scrollIntoViewIfNeeded().catch(() => {})
  const groupName = ((await item.locator('.mega-sidebar-label').innerText().catch(() => '')) || '').trim()

  // 面板可能还残留上一次的，先移开鼠标让 closeDelay 生效
  await page.mouse.move(1900, 900)
  await page.waitForTimeout(400)

  await item.hover()
  const panel = page.locator('.mega-menu-panel').first()
  await panel.waitFor({ state: 'visible', timeout: 8000 })

  // 面板内叶子入口（主按钮）文本
  const links = panel.locator('.mega-menu-item-link')
  const count = await links.count()
  const leaves: string[] = []
  for (let i = 0; i < count; i++) {
    const t = ((await links.nth(i).innerText().catch(() => '')) || '').trim()
    if (t) leaves.push(t)
  }
  return { group: groupName, leaves }
}

/** 如果页面被重定向到登录页或侧栏未渲染，则重新登录一次 */
async function ensureLoggedIn(page: Page): Promise<void> {
  const onLogin = page.url().includes('/login')
  const hasSidebar = await page
    .locator('.mega-sidebar-item')
    .first()
    .isVisible({ timeout: 3_000 })
    .catch(() => false)
  if (onLogin || !hasSidebar) {
    await login(page)
  }
}

/** 点击面板内第 leafIndex 个叶子入口 */
async function clickLeaf(page: Page, groupIndex: number, leafIndex: number): Promise<boolean> {
  await ensureLoggedIn(page)
  const item = page.locator('.mega-sidebar-item').nth(groupIndex)
  await item.hover()
  const panel = page.locator('.mega-menu-panel').first()
  try {
    await panel.waitFor({ state: 'visible', timeout: 6000 })
  } catch {
    return false
  }
  const links = panel.locator('.mega-menu-item-link')
  const link = links.nth(leafIndex)
  try {
    await link.click({ timeout: 6000 })
    return true
  } catch {
    // 面板滚动/遮挡时退回强制点击
    try {
      await link.click({ force: true, timeout: 3000 })
      return true
    } catch {
      return false
    }
  }
}

test.describe('全菜单路由验证（Mega Sidebar）', () => {
  test.setTimeout(900_000)

  test('逐一点击每个一级菜单的前若干个叶子入口', async ({ page }) => {
    page.setDefaultTimeout(10_000)
    page.setDefaultNavigationTimeout(15_000)
    page.on('dialog', dialog =>
      (dialog.type() === 'beforeunload' ? dialog.accept() : dialog.dismiss()).catch(() => {})
    )
    const consoleErrors: ConsoleMessage[] = []
    const pageErrors: string[] = []
    page.on('console', msg => {
      if (msg.type() !== 'error') return
      const text = msg.text()
      // 后端契约/限流导致的 API 错误不属于 UI 路由回归，单独排除；
      // 真正的前端运行时错误（组件未注册、undefined 等）仍会进入失败断言。
      if (
        /\[API Error\]|Failed to load resource|\[Sentry\]|AxiosError|Request failed with status code|加载.*失败/.test(
          text
        )
      ) {
        return
      }
      consoleErrors.push(msg)
    })
    page.on('pageerror', err => pageErrors.push(err.message.slice(0, 200)))

    await login(page)

    const groupCount = await page.locator('.mega-sidebar-item').count()
    console.log(`\n侧栏一级菜单数: ${groupCount}`)
    expect(groupCount, '侧栏一级菜单数为 0，登录或菜单下发异常').toBeGreaterThan(0)

    let totalLinks = 0
    let totalLeaves = 0

    for (let g = 0; g < groupCount; g++) {
      // 每次回到工作台，保证侧栏处于初始状态（面板关闭、滚动复位）
      await page.goto('/dashboard', { waitUntil: 'domcontentloaded', timeout: 15_000 })
      await ensureLoggedIn(page)
      await page.waitForTimeout(500)

      let group = ''
      let leaves: string[] = []
      try {
        const info = await hoverGroupAndReadLeaves(page, g)
        group = info.group
        leaves = info.leaves
      } catch {
        // 一级菜单可能没有子菜单（如工作台），跳过
        continue
      }

      if (!leaves.length) {
        console.log(`[跳过] ${group || `#${g}`} — 面板无叶子入口（可能是叶子一级菜单）`)
        continue
      }

      totalLinks += leaves.length
      const take = Math.min(leaves.length, MAX_LEAVES_PER_GROUP)
      console.log(`\n[一级菜单] ${group || `#${g}`} — 叶子 ${leaves.length} 个，验证前 ${take} 个`)

      for (let i = 0; i < take; i++) {
        const menuName = leaves[i]
        totalLeaves++

        // 回到工作台并重新 hover（上一次点击已导航、面板已关闭）
        await page.goto('/dashboard', { waitUntil: 'domcontentloaded', timeout: 15_000 })
      await ensureLoggedIn(page)
        await page.waitForTimeout(400)

        const beforeErrors = consoleErrors.length
        const clicked = await clickLeaf(page, g, i)
        if (!clicked) {
          const r: LeafResult = {
            group,
            menu: menuName,
            path: '',
            title: '',
            bodyLen: 0,
            status: 'ERROR',
            consoleErrors: [],
            detail: '面板中找不到该入口（悬停失败或面板未弹出）'
          }
          results.push(r)
          problems.push(`[ERROR] ${group} / ${menuName} — ${r.detail}`)
          console.log(`  [ERROR] ${menuName} — ${r.detail}`)
          continue
        }

        await page.waitForTimeout(SETTLE_MS)

        const url = page.url()
        const title = await page.title().catch(() => '')
        const bodyText = await page.locator('body').innerText().catch(() => '')
        const { mainText, is404, is500 } = await detectErrorPage(page)
        const newErrors = consoleErrors.slice(beforeErrors).map(m => m.text().slice(0, 200))

        let status: LeafResult['status'] = 'PASS'
        let detail = ''
        if (is500) {
          status = '500'
          detail = '页面渲染 500 错误页'
        } else if (is404) {
          status = '404'
          detail = '页面渲染 404 错误页（路由未注册或组件缺失）'
        } else if (mainText.trim().length < 20) {
          status = 'BLANK'
          detail = `主内容区空白（#main-content 文本 ${mainText.trim().length} 字符）`
        }

        const r: LeafResult = {
          group,
          menu: menuName,
          path: describeUrl(url),
          title,
          bodyLen: bodyText.length,
          status,
          consoleErrors: newErrors,
          detail
        }
        results.push(r)

        if (status !== 'PASS') {
          problems.push(`[${status}] ${group} / ${menuName} → ${r.path} — ${detail}`)
        }
        if (newErrors.length) {
          problems.push(
            `[CONSOLE] ${group} / ${menuName} → ${r.path} — ${newErrors.slice(0, 2).join(' | ')}`
          )
        }
        console.log(
          `  [${status}] ${menuName.padEnd(12, ' ')} → ${r.path.padEnd(40, ' ')} ` +
            `标题="${title}" body=${r.bodyLen}` +
            (newErrors.length ? ` 控制台错误=${newErrors.length}` : '')
        )
      }
    }

    // ── 汇总 ────────────────────────────────────────────────────
    const pass = results.filter(r => r.status === 'PASS')
    const notFound = results.filter(r => r.status === '404')
    const serverError = results.filter(r => r.status === '500')
    const blank = results.filter(r => r.status === 'BLANK')
    const errored = results.filter(r => r.status === 'ERROR')
    const consoleErrCount = results.reduce((n, r) => n + r.consoleErrors.length, 0) + pageErrors.length

    console.log('\n' + '='.repeat(72))
    console.log('全菜单路由验证汇总')
    console.log('='.repeat(72))
    console.log(`一级菜单: ${groupCount} 组   面板叶子合计: ${totalLinks}   实际验证: ${totalLeaves}`)
    console.log(`每组分片上限: ${MAX_LEAVES_PER_GROUP}（覆盖范围 = 每个一级菜单的前 ${MAX_LEAVES_PER_GROUP} 个叶子入口）`)
    console.log(`通过: ${pass.length}   404: ${notFound.length}   500: ${serverError.length}   空白: ${blank.length}   点击失败: ${errored.length}`)
    console.log(`控制台错误: ${consoleErrCount}`)

    if (notFound.length) {
      console.log('\n--- 404 明细 ---')
      notFound.forEach(r => console.log(`  ${r.group} / ${r.menu} → ${r.path}  (${r.title})`))
    }
    if (serverError.length) {
      console.log('\n--- 500 明细 ---')
      serverError.forEach(r => console.log(`  ${r.group} / ${r.menu} → ${r.path}`))
    }
    if (blank.length) {
      console.log('\n--- 空白页明细 ---')
      blank.forEach(r => console.log(`  ${r.group} / ${r.menu} → ${r.path}  (${r.title})`))
    }
    if (errored.length) {
      console.log('\n--- 点击失败明细 ---')
      errored.forEach(r => console.log(`  ${r.group} / ${r.menu} — ${r.detail}`))
    }
    const consoleList = results.filter(r => r.consoleErrors.length)
    if (consoleList.length) {
      console.log('\n--- 控制台错误明细 ---')
      consoleList.forEach(r => console.log(`  ${r.group} / ${r.menu} → ${r.path}: ${r.consoleErrors[0]}`))
    }
    if (pageErrors.length) {
      console.log('\n--- 未捕获异常 ---')
      pageErrors.slice(0, 10).forEach(e => console.log(`  ${e}`))
    }
    console.log('='.repeat(72) + '\n')

    // 断言：有 404 / 空白 / 控制台错误即失败，并把明细带进错误信息
    const failureLines: string[] = []
    if (!results.length) failureLines.push('未收集到任何菜单项结果，测试可能空跑')
    if (notFound.length) failureLines.push(`404 页面 ${notFound.length} 个`)
    if (serverError.length) failureLines.push(`500 页面 ${serverError.length} 个`)
    if (blank.length) failureLines.push(`空白页 ${blank.length} 个`)
    if (errored.length) failureLines.push(`点击失败 ${errored.length} 个`)
    if (consoleErrCount) failureLines.push(`控制台错误 ${consoleErrCount} 条`)

    expect(problems, `菜单路由验证发现问题:\n${problems.join('\n')}`).toEqual([])
    expect(failureLines, `菜单路由验证汇总失败:\n${failureLines.join('\n')}`).toEqual([])
  })
})
