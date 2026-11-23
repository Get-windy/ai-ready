/**
 * 端到端测试通用登录辅助
 *
 * 背景（踩过的坑）：
 * 1. 登录页带 4 位图形验证码，接口 `GET /api/auth/captcha` 返回 `{ data: { uuid, img } }`，
 *    其中 `img` 是 **SVG 的 base64 dataURL**。验证码字符就是 SVG 里所有 `<text>…</text>` 的内容，
 *    没有扭曲字体、没有噪点字符，直接按顺序拼接即可，无需 OCR。
 * 2. 登录页共 6 个 input、2 个 form、2 个 `.login-button`（密码登录 + 手机登录）。
 *    手机登录的 form 用 `v-show` 隐藏，`.login-button` 仍然存在于 DOM 中，
 *    因此必须点 **可见的** `.login-button:visible`，否则会点到隐藏按钮上而一直卡在登录页。
 * 3. 不能"先 page.goto 再去页面上抓验证码图片再解码" —— 图片是浏览器端渲染的，
 *    在 Playwright 里解码 dataURL 很麻烦。这里的做法是：直接从头像接口拿一次验证码，
 *    同时在浏览器端用 `waitForResponse` 捕获页面自己请求到的那个验证码响应，
 *    保证「我们解的码」与「页面持有的 captchaKey」是同一对。
 */
import { expect, type Page } from '@playwright/test'

/** 默认账号（后端初始化数据） */
export const DEFAULT_USERNAME = 'admin'
export const DEFAULT_PASSWORD = 'admin123'

/**
 * 从 SVG dataURL 中解出验证码文本。
 *
 * @param img 形如 `data:image/svg+xml;base64,PHN2Zy...` 的字符串（也兼容纯 base64）
 * @returns 按出现顺序拼接的 `<text>` 文本，例如 `2DQY`
 */
export function solveCaptcha(img: string): string {
  if (!img) throw new Error('[auth] 验证码图片为空')

  const base64 = img.includes(',') ? img.slice(img.indexOf(',') + 1) : img
  let svg: string
  try {
    svg = Buffer.from(base64, 'base64').toString('utf8')
  } catch (err: any) {
    throw new Error(`[auth] 验证码 base64 解码失败: ${err?.message || err}`)
  }

  // 提取所有 <text ...>内容</text>，去掉可能存在的内部标签与空白
  const texts = [...svg.matchAll(/<text\b[^>]*>([\s\S]*?)<\/text>/gi)]
    .map(m => m[1].replace(/<[^>]+>/g, '').trim())
    .filter(Boolean)

  const code = texts.join('')
  if (!code) throw new Error(`[auth] 未能从验证码 SVG 中提取字符（片段: ${svg.slice(0, 120)}）`)
  return code
}

/** 记录控制台/页面错误，登录失败时一起抛出，方便定位 */
function attachDiagnostics(page: Page) {
  const consoleErrors: string[] = []
  const failures: string[] = []

  page.on('console', msg => {
    if (msg.type() === 'error') consoleErrors.push(msg.text().slice(0, 300))
  })
  page.on('pageerror', err => failures.push(`pageerror: ${err.message.slice(0, 300)}`))
  page.on('requestfailed', req => {
    const url = req.url()
    // 后端未启用的可选服务（SSE / actuator / 静态资源）失败不计入
    if (!/\/sse\/|actuator|favicon/.test(url)) {
      failures.push(`requestfailed: ${req.method()} ${url.slice(0, 150)}`)
    }
  })

  return {
    consoleErrors,
    failures,
    summary() {
      const parts: string[] = []
      if (consoleErrors.length) parts.push(`console: ${consoleErrors.slice(-5).join(' | ')}`)
      if (failures.length) parts.push(`net: ${failures.slice(-5).join(' | ')}`)
      return parts.join('\n')
    }
  }
}

/** 登录失败时抛出带上下文的错误 */
async function failWithContext(page: Page, message: string, diag?: { summary(): string }): Promise<never> {
  const title = await page.title().catch(() => '<无法获取标题>')
  const url = page.url()
  const bodyText = await page
    .locator('body')
    .innerText({ timeout: 3000 })
    .catch(() => '')
  const diagText = diag?.summary?.() || ''
  throw new Error(
    `[auth] ${message}\n` +
      `  URL: ${url}\n` +
      `  页面标题: ${title}\n` +
      `  页面文本片段: ${bodyText.replace(/\s+/g, ' ').slice(0, 400)}\n` +
      (diagText ? `  诊断: ${diagText}` : '')
  )
}

/**
 * 登录到 PC 管理端，成功返回时已停留在 `/dashboard` 且侧栏已渲染。
 *
 * @param page Playwright Page
 * @param options.username / options.password 可覆盖默认账号
 */
export async function login(
  page: Page,
  options: { username?: string; password?: string } = {}
): Promise<void> {
  const username = options.username ?? DEFAULT_USERNAME
  const password = options.password ?? DEFAULT_PASSWORD
  const diag = attachDiagnostics(page)

  // ── 1. 建立响应监听（页面可能已经在加载，goto 之前挂上最稳妥）───────
  // 页面加载时会自己请求一次验证码；这里以页面那次响应为准，
  // 保证"我们解的码"对应"页面记住的 captchaKey"。
  const captchaResponsePromise = page
    .waitForResponse(
      resp => resp.url().includes('/auth/captcha') && resp.request().method() === 'GET',
      { timeout: 20_000 }
    )
    .catch(() => null)

  await page.goto('/login', { waitUntil: 'domcontentloaded' })

  // ── 2. 用户名 / 密码 ────────────────────────────────────────────
  const usernameInput = page.locator('input[placeholder="请输入用户名"]').first()
  try {
    await usernameInput.waitFor({ state: 'visible', timeout: 20_000 })
  } catch {
    await failWithContext(page, '登录页未渲染出「请输入用户名」输入框', diag)
  }
  await usernameInput.fill(username)

  const passwordInput = page.locator('input[placeholder="请输入密码"]').first()
  await passwordInput.fill(password)

  // ── 3. 租户选择（可选分支，当前后端在登录前不需要）───────────────
  const tenantInput = page.locator('input[placeholder*="租户"]').first()
  if (await tenantInput.isVisible({ timeout: 500 }).catch(() => false)) {
    await tenantInput.fill('系统租户')
  }

  // ── 4. 解析验证码 ──────────────────────────────────────────────
  let captcha = ''
  const captchaResponse = await captchaResponsePromise
  if (captchaResponse) {
    const json: any = await captchaResponse.json().catch(() => null)
    const img = json?.data?.img
    if (img) {
      captcha = solveCaptcha(img)
    }
  }

  // 兜底：若页面尚未请求验证码（或响应结构异常），直接调用接口再取一次。
  // 但此时页面持有的 captchaKey 可能与我们的不一致 —— 因此先点一下验证码图片刷新，
  // 让页面重新拉取，再重新捕获响应。
  if (!captcha) {
    const retry = page.waitForResponse(
      resp => resp.url().includes('/auth/captcha') && resp.request().method() === 'GET',
      { timeout: 15_000 }
    )
    await page.locator('.captcha-image').first().click({ timeout: 5000 }).catch(() => {})
    const resp = await retry.catch(() => null)
    const json: any = resp ? await resp.json().catch(() => null) : null
    const img = json?.data?.img
    if (!img) await failWithContext(page, '无法获取登录验证码（/auth/captcha 无有效响应）', diag)
    captcha = solveCaptcha(img)
  }

  const captchaInput = page.locator('input[placeholder="请输入验证码"]').first()
  await captchaInput.fill(captcha)

  // ── 5. 提交（必须点可见按钮）────────────────────────────────────
  const loginApiPromise = page
    .waitForResponse(
      resp => /\/auth\/login\b/.test(resp.url()) && resp.request().method() === 'POST',
      { timeout: 25_000 }
    )
    .catch(() => null)

  const submitButton = page.locator('.login-button:visible').first()
  try {
    await submitButton.waitFor({ state: 'visible', timeout: 10_000 })
  } catch {
    await failWithContext(page, '未找到可见的登录按钮 .login-button:visible', diag)
  }
  await submitButton.click()

  const loginResponse = await loginApiPromise
  if (loginResponse) {
    const payload: any = await loginResponse.json().catch(() => null)
    if (payload?.code && payload.code !== 200) {
      await failWithContext(page, `登录接口返回失败 code=${payload.code} message=${payload.message}`, diag)
    }
  }

  // ── 6. 多企业账号：可能弹企业选择框 ─────────────────────────────
  const tenantPicker = page.locator('.tenant-picker, .ant-modal:has-text("选择企业")').first()
  if (await tenantPicker.isVisible({ timeout: 1500 }).catch(() => false)) {
    await tenantPicker
      .locator('.tenant-option, .ant-list-item, .ant-radio-wrapper')
      .first()
      .click()
      .catch(() => {})
  }

  // ── 7. 等待进入工作台 ──────────────────────────────────────────
  try {
    await page.waitForURL('**/dashboard**', { timeout: 30_000 })
  } catch {
    await failWithContext(page, '登录后未跳转到 /dashboard', diag)
  }

  // 侧栏渲染完成（动态路由 + 菜单下发后才会有 .mega-sidebar-item）
  const sidebarItem = page.locator('.mega-sidebar-item').first()
  try {
    await sidebarItem.waitFor({ state: 'visible', timeout: 30_000 })
  } catch {
    await failWithContext(page, '登录成功但侧栏 .mega-sidebar-item 未渲染', diag)
  }

  const sidebarCount = await page.locator('.mega-sidebar-item').count()
  if (sidebarCount < 1) {
    await failWithContext(page, '侧栏菜单数量为 0', diag)
  }

  // 登录后的一次性提示（message.success 等）稍等收尾，避免影响后续点击
  await page.waitForTimeout(500)
}

/** 断言辅助：把错误信息以中文写入报告 */
export function describeUrl(url: string): string {
  try {
    const u = new URL(url)
    return u.pathname + u.search
  } catch {
    return url
  }
}

export { expect }
