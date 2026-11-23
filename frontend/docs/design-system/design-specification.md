# AI-Ready 前端设计规范

> 统一的设计语言和组件库规范
> 设计师: ui-mnj0fukd
> 创建日期: 2026-04-27
> 版本: v1.1
> 最后更新: 2026-11-23

> **唯一来源声明（重要）**：本规范中的颜色、圆角、字号、间距、阴影全部由
> `frontend/packages/styles/src/tokens.css` 定义，它是全端（PC 管理端、手机管理端、
> 司机端、订货商城、PDA）**唯一**的设计 token 来源。页面与组件**不得写死语义色**
> （如 `#2f6bff`、`#16a34a`、`rgb(15 23 42 / 0.45)`），一律引用 token 变量；
> 暗色主题由 tokens 的 `@media (prefers-color-scheme: dark)` 与 `:root.dark` 两处提供，
> 页面不应再自行编写暗色色值。本文件中的色值均为 token 的**当前取值**，仅供阅读参考，
> 与 tokens.css 冲突时以 tokens.css 为准。

---

## 目录

1. [设计原则](#1-设计原则)
2. [色彩规范](#2-色彩规范)
3. [字体规范](#3-字体规范)
4. [布局与间距](#4-布局与间距)
5. [组件规范](#5-组件规范)
6. [交互规范](#6-交互规范)
7. [响应式规范](#7-响应式规范)
8. [无障碍规范](#8-无障碍规范)

---

## 1. 设计原则

### 1.1 核心原则

- **一致性**：所有界面保持统一的视觉风格和交互模式
- **易用性**：简化操作流程，降低学习成本
- **美观性**：现代简洁的设计风格，注重细节
- **可访问性**：支持键盘导航、屏幕阅读器等辅助功能
- **性能优先**：轻量级实现，快速响应

### 1.2 设计语言

- **现代简约**：采用扁平化设计，避免过度装饰
- **科技感**：蓝色主色调，传达专业和可靠
- **清晰的层次**：通过色彩、大小、间距建立视觉层次
- **反馈及时**：每个操作都有明确的视觉反馈

---

## 2. 色彩规范

> 以下为 `tokens.css` 中 token 的当前取值（亮色）。**页面只引用变量名，不写死色值。**

### 2.1 品牌色（Brand）

```css
/* 科技蓝品牌色阶：--brand-50 … --brand-900，主色为 --brand-500 */
--brand-50:  #eef3ff;
--brand-100: #dce6ff;
--brand-200: #c2d3ff;
--brand-300: #9ab5ff;
--brand-400: #6d8eff;
--brand-500: #2f6bff;   /* 主色：主按钮、链接、选中态 */
--brand-600: #1f55e0;
--brand-700: #1944b8;
--brand-800: #173a93;
--brand-900: #142f73;

/* 品牌渐变：仅用于登录页/品牌标识等少量强调场景 */
--brand-gradient: linear-gradient(135deg, #2f6bff 0%, #6d5ef8 55%, #14b8a6 120%);
--brand-gradient-soft: linear-gradient(135deg, #eef3ff 0%, #f3f0ff 55%, #ecfdf8 100%);
```

### 2.2 功能色（语义色）

```css
/* 成功 */
--success-50:  #ecfdf3;
--success-500: #16a34a;
--success-600: #12823c;

/* 警告 */
--warning-50:  #fff8e6;
--warning-500: #f59e0b;
--warning-600: #d97706;

/* 危险 / 错误 */
--danger-50:  #fff0f0;
--danger-500: #e5484d;
--danger-600: #c93a3f;

/* 信息（中性偏蓝灰） */
--info-50:  #f1f5f9;
--info-500: #64748b;
--info-600: #475569;

/* 强调辅色 */
--accent-teal:   #14b8a6;
--accent-violet: #6d5ef8;
```

### 2.3 中性色与语义别名

```css
/* 中性色阶 */
--ink-50: #f6f8fc;  --ink-100: #eef2f7; --ink-200: #e2e8f0;
--ink-300: #cbd5e1; --ink-400: #94a3b8; --ink-500: #64748b;
--ink-600: #475569; --ink-700: #334155; --ink-800: #1e293b;
--ink-900: #0f172a; --ink-950: #0b1220;

/* 表面 */
--surface: #fff;            /* 卡片/弹层 */
--surface-raised: #fff;     /* 抬升层 */
--surface-sunken: #eef2f7;  /* 页面底、表头、斑马纹 */
--surface-page: #eef2f7;
--surface-hover: #f4f7fd;
--surface-active: #eef3ff;

/* 文本（按信息层级，页面只用这四档） */
--text-1: #0f172a;  /* 主要文本 */
--text-2: #475569;  /* 次要文本 */
--text-3: #64748b;  /* 辅助文本 */
--text-4: #94a3b8;  /* 占位/禁用 */

/* 边框 */
--border-subtle: #eef2f7;
--border-default: #e2e8f0;
--border-strong: #cbd5e1;

/* 阴影（柔和分层，避免重投影） */
--shadow-xs:      0 1px 2px rgb(15 23 42 / 0.04);
--shadow-card:    0 1px 2px rgb(15 23 42 / 0.04), 0 8px 24px rgb(15 23 42 / 0.05);
--shadow-popover: 0 12px 32px rgb(15 23 42 / 0.12), 0 2px 8px rgb(15 23 42 / 0.06);
--shadow-float:   0 20px 48px rgb(15 23 42 / 0.16);
```

兼容层：`--color-primary` / `--color-success` / `--color-danger` / `--color-text-primary` /
`--color-bg-layout` / `--color-border-base` / `--color-mask` 等旧变量名在 tokens 中已映射到上表 token，
存量页面无需改类名即可跟随主题。

### 2.4 深色模式

深色由 tokens.css 两处提供，取值一致：`@media (prefers-color-scheme: dark) :root:not(.light)`
（跟随系统）与 `:root.dark`（手动切换；`:root.light` 可强制亮色）。关键差异：

| token | 亮色 | 暗色 |
|-------|------|------|
| `--surface` | `#fff` | `#0f172a` |
| `--surface-raised` | `#fff` | `#141f36` |
| `--surface-sunken` / `--surface-page` | `#eef2f7` | `#0b1220` |
| `--text-1` … `--text-4` | `#0f172a` / `#475569` / `#64748b` / `#94a3b8` | `#e8eefb` / `#aab8ce` / `#8595ae` / `#64748b` |
| `--brand-500` | `#2f6bff` | `#6d9bff` |
| `--color-primary-light-1…5` | 近白蓝阶 | 品牌色向 `--surface` 混合（`color-mix`） |
| `--color-mask` | `rgb(15 23 42 / 0.45)` | `rgb(0 0 0 / 0.6)` |

> 页面不得自行编写暗色色值；新增语义 token 必须同时在 tokens.css 的**两处暗色块**补齐。

---

## 3. 字体规范

### 3.1 字体族

```css
--font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto,
               'Helvetica Neue', Arial, 'Noto Sans', sans-serif,
               'Apple Color Emoji', 'Segoe UI Emoji', 'Segoe UI Symbol',
               'Noto Color Emoji';

--font-family-code: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo,
                     Courier, monospace;
```

### 3.2 字号体系

字号只使用 tokens 中的 7 档（12 / 14 / 16 / 18 / 20 / 24 / 30），不再新造字号：

| token | 字号 | 行高 | 字重 | 使用场景 |
|-------|------|------|------|----------|
| `--font-size-caption` | 12px | `--line-height-body` 1.6 | 400 | 辅助文本、表头说明、字数统计 |
| `--font-size-body` | 14px | `--line-height-body` 1.6 | 400 | 正文、表格内容、表单值 |
| `--font-size-title` | 16px | `--line-height-tight` 1.3 | 500/600 | 卡片标题、段落小标题 |
| `--font-size-h4` | 18px | `--line-height-tight` 1.3 | 600 | 模块内小标题 |
| `--font-size-h3` | 20px | `--line-height-tight` 1.3 | 650 | 页面标题（`.ar-page-title`） |
| `--font-size-h2` | 24px | `--line-height-tight` 1.3 | 600 | 大模块标题、弹层标题 |
| `--font-size-h1` | 30px | `--line-height-tight` 1.3 | 700 | 登录页/看板大标题 |

```css
--font-size-caption: 12px;
--font-size-body: 14px;
--font-size-title: 16px;
--font-size-h4: 18px;
--font-size-h3: 20px;
--font-size-h2: 24px;
--font-size-h1: 30px;

--line-height-tight: 1.3;
--line-height-body: 1.6;
--letter-spacing-tight: -0.01em;
```

### 3.3 字重

| 值 | 用途 |
|----|------|
| 400 | 正文 |
| 500 | 按钮、标签、次强调 |
| 600 | 卡片标题、表头 |
| 650 | 页面标题、激活态 |
| 700 | 价格、大标题 |

### 3.4 字间距

```css
--letter-spacing-tight: -0.01em; /* 标题统一收一点，正文不加字距 */
```

---

## 4. 布局与间距

### 4.1 间距系统

采用 4px 基准的 8 点网格系统：

| 变量 | 值 | 使用场景 |
|------|-----|----------|
| --space-0 | 0 | 无间距 |
| --space-1 | 4px | 极小间距 |
| --space-2 | 8px | 小间距 |
| --space-3 | 12px | 较小间距 |
| --space-4 | 16px | 基础间距 |
| --space-5 | 20px | 中间距 |
| --space-6 | 24px | 中大间距 |
| --space-7 | 28px | 较大间距 |
| --space-8 | 32px | 大间距 |
| --space-10 | 40px | 超大间距 |
| --space-12 | 48px | 特大间距 |
| --space-16 | 64px | 极大间距 |

### 4.2 圆角规范

圆角只使用 tokens 中的 6 档 + 胶囊，**不再使用 2px / 8px / 12px / 16px 这类历史值**：

| token | 值 | 使用场景 |
|-------|-----|----------|
| `--radius-xs` | 4px | 标签、徽标、小徽章 |
| `--radius-sm` | 6px | 输入框、按钮、下拉项、骨架块 |
| `--radius-md` | 10px | 次级卡片、分组容器 |
| `--radius-lg` | 14px | 主卡片、Vant 单元格组 |
| `--radius-xl` | 18px | 弹窗、弹层、移动端弹卡 |
| `--radius-2xl` | 24px | 大面板、整屏弹层 |
| `--radius-pill` | 999px | 胶囊标签、搜索框、底部 Tab 激活块 |

```css
--radius-xs: 4px;
--radius-sm: 6px;
--radius-md: 10px;
--radius-lg: 14px;
--radius-xl: 18px;
--radius-2xl: 24px;
--radius-pill: 999px;
```

### 4.3 页面布局

布局尺寸同样来自 tokens：侧边栏 `--sidebar-width: 148px`（收起 `--sidebar-collapsed-width: 64px`）、
顶栏 `--header-height: 56px`。

```
┌─────────────────────────────────────────────────────┐
│  Header (--header-height: 56px, 固定)               │
├──────────┬──────────────────────────────────────────┤
│ Sidebar  │         Main Content                     │
│ 148px /  │  .ar-page（padding: 16px 20px）          │
│ 64px 收起 │                                          │
└──────────┴──────────────────────────────────────────┘
```

### 4.4 容器宽度（与断点表一致）

| 断点 | 容器最大宽度 |
|------|------------|
| xs < 576px | 100% |
| sm 576px+ | 540px |
| md 768px+ | 720px |
| lg 992px+ | 960px |
| xl 1200px+ | 1140px |
| xxl 1600px+ | 1320px |

---

## 5. 组件规范

### 5.1 Button 按钮组件

`@ai-ready/ui-components` 的 `ARButton` 根元素是原生 `<button>`，颜色全部来自 `--ar-*` 变量，
而 `--ar-*` 又映射到 tokens（详见 components-usage.md），因此按钮随主题自动换肤。

#### 尺寸

| 尺寸 | 高度 | 内边距 | 字号 token |
|------|------|--------|-----------|
| large | 40px | 12px 20px | `--font-size-title`（16px） |
| default | 36px | 8px 16px | `--font-size-body`（14px） |
| small | 32px | 6px 12px | 13px |
| mini | 28px | 4px 8px | `--font-size-caption`（12px） |

移动端（`pointer: coarse`）按钮最小触控高度 44px。

#### 类型（颜色全部引用 token）

| 类型 | 背景色 | 文字色 | 边框 |
|------|--------|--------|------|
| primary | `--brand-500` | `#fff` | 同背景 |
| success | `--success-500` | `#fff` | 同背景 |
| warning | `--warning-500` | `#fff` | 同背景 |
| danger | `--danger-500` | `#fff` | 同背景 |
| info | `--text-3` | `#fff` | 同背景 |
| default | `--surface` | `--text-2` | `--border-strong` |

#### 状态

- **禁用**: opacity 0.6，cursor: not-allowed
- **加载**: 显示 loading 圆点，屏蔽点击
- **聚焦（键盘）**: `:focus-visible` 外轮廓 `2px solid var(--brand-500)`，offset 2px；
  鼠标点击（`:focus:not(:focus-visible)`）不显示轮廓

### 5.2 Input 输入框组件

#### 尺寸

| 尺寸 | 高度 | 字号 token |
|------|------|-----------|
| large | 40px | `--font-size-title`（16px） |
| default | 36px | `--font-size-body`（14px） |
| small | 32px | 13px |
| mini | 28px | `--font-size-caption`（12px） |

#### 状态

| 状态 | 边框色 token | 背景 token |
|------|--------------|-----------|
| 默认 | `--border-strong` | `--surface` |
| 聚焦 | `--brand-500` + 2px 品牌色柔光 | `--surface` |
| 错误 | `--danger-500` | `--surface` |
| 禁用 | `--border-strong` | `--surface-sunken` |
| 只读 | `--border-strong` | `--surface-sunken` |

#### 前后缀

- 前缀图标：padding-left 12px；后缀图标：padding-right 12px
- 清空/密码可见按钮：`role="button"` + `tabindex="0"`，支持 Enter / Space 触发

#### 可访问性

- 必须提供可访问名称：外部 `<label for>`、`aria-labelledby` 或 `ariaLabel` 三者之一
- 错误文案通过 `aria-describedby` 关联，`aria-invalid="true"` 标记错误态

### 5.3 Card 卡片组件

> 组件库**没有** `ARCard` 组件。卡片统一用全局工具类 `.ar-card` + `.ar-card-pad`
> （定义在 `packages/styles/src/pc.css` / `mobile.css`），或用 Ant Design Vue 的 `a-card`。

```css
/* 实际实现（token 化，勿写死色值） */
.ar-card {
  background: var(--surface);
  border: 1px solid var(--border-default);
  border-radius: var(--radius-lg);   /* 14px */
  box-shadow: var(--shadow-card);
}

.ar-card-pad {
  padding: var(--space-4) var(--space-5); /* 16px 20px */
}
```

#### 变体

| 变体 | 描述 |
|------|------|
| `.ar-card` | 默认带边框 + 轻阴影 |
| `.ar-card` + `hover` 交互 | 悬浮时切换 `--surface-hover` 背景 |
| `a-card` | 需要 title/extra 插槽时使用 AntD 卡片 |

### 5.4 Form 表单组件

#### 布局

| 模式 | 描述 |
|------|------|
| horizontal | 水平布局，标签在左（默认，labelWidth 默认 span 6/18） |
| vertical | `labelPosition="top"` 时标签在上 |
| inline | 行内布局，用于筛选条 |

#### 标签

| 尺寸 | 宽度 |
|------|------|
| large | 120px |
| default | 100px（或 span 6） |
| small | 80px |

#### 验证

- 实时验证：失焦（blur）触发为主
- 错误提示：`--danger-500` 文案 + `aria-describedby` 关联
- 必填标识：红色星号（AntD 由 `required` 渲染）
- 表单整体建议提供 `ariaLabel`（如「新增客户」），筛选表单可设 `ariaRole="search"`

---

## 6. 交互规范

### 6.1 动画时长与缓动（来自 tokens）

| token | 值 | 使用场景 |
|-------|-----|----------|
| `--motion-fast` | 140ms | hover、按下、焦点、小控件 |
| `--motion-base` | 220ms | 页面/弹层淡入淡出、Tab 指示器 |
| `--motion-slow` | 320ms | 大范围布局变化 |
| `--ease-standard` | `cubic-bezier(0.2, 0, 0, 1)` | 默认缓动 |
| `--ease-emphasized` | `cubic-bezier(0.3, 0, 0, 1.1)` | 强调型位移（Tab 图标等） |

减少动态：`@media (prefers-reduced-motion: reduce)` 在 `pc.css` / `mobile.css` 中把动画与过渡
压到 0.001ms，并取消移动端的点击缩放反馈。

### 6.2 悬浮与按下

```css
.row:hover  { background: var(--surface-hover); }
.row:active { background: var(--surface-active); }
/* 移动端按钮按下统一轻微缩放（reduced-motion 下禁用） */
```

### 6.3 聚焦状态（键盘可见焦点）

```css
a:focus-visible,
button:focus-visible,
input:focus-visible,
textarea:focus-visible,
select:focus-visible,
[tabindex]:focus-visible {
  outline: 2px solid var(--brand-500);
  outline-offset: 2px;
}

/* 只在「非键盘操作」时去掉轮廓，避免键盘用户丢失焦点位置 */
a:focus:not(:focus-visible) { outline: none; }
```

该规则定义在 `packages/styles/src/mobile.css`，PC 端 `pc.css` 有等价实现；
**不要**再写一刀切的 `:focus { outline: none; }`。

### 6.4 禁用状态

```css
:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}
```

---

## 7. 响应式规范

> 断点以本节为**唯一口径**，`mobile-responsive-adaptation-spec.md` 与本节保持一致，
> 两者不得出现两套互相矛盾的断点。

### 7.1 断点

| 断点 | 屏幕宽度 | 适用设备 | 布局 |
|------|----------|----------|------|
| xs | < 576px | 小屏手机 | 单列、底部 Tab |
| sm | ≥ 576px | 大屏手机 | 1–2 列、底部 Tab |
| md | ≥ 768px | 平板竖屏 | 2–3 列、侧边栏 + 底部 |
| lg | ≥ 992px | 平板横屏 | 多列、侧边栏 + 顶部 |
| xl | ≥ 1200px | 桌面 | 顶部 + 侧边栏 |
| xxl | ≥ 1600px | 大屏桌面 | 同 xl，容器加宽到 1320px |

### 7.2 响应式策略

- **移动优先**：先写窄屏基础样式，再用 `min-width` 增强
- **弹性布局**：flex / grid，避免固定宽度
- **相对单位**：%、rem、vh、vw 优先于写死 px
- **媒体查询**：只按上表断点切换

### 7.3 移动端适配（实现见 `packages/styles/src/mobile.css`）

| 规则 | 取值 | 生效范围 |
|------|------|----------|
| 触控目标最小尺寸 | 44 × 44px | `@media (pointer: coarse)`，粗指针（触屏）设备 |
| `.van-button--small` 最小高度 | 44px | `@media (pointer: coarse)` 兜底 |
| 输入控件字号 | 16px（避免 iOS 聚焦缩放） | `@media (pointer: coarse)` 下的 `input/textarea/select/.van-field__control` |
| 文字最小字号 | 12px | 全端 |
| 输入框/按钮常规高度 | Vant 默认 44px（`--van-button-default-height`） | 移动端变量 |

> 44px 与 16px 输入字号**只在粗指针设备生效**，桌面端（细指针）保持 32–36px 的紧凑密度，
> 避免鼠标用户界面被放大。

---

## 8. 无障碍规范

### 8.1 键盘导航

- Tab 键: 焦点移动
- Enter/Space: 激活按钮和链接
- Esc: 关闭弹窗和菜单
- 方向键: 在列表中导航

### 8.2 焦点管理

- 焦点可见: 清晰的焦点样式
- 焦点顺序: 符合视觉顺序
- 焦点陷阱: 模态框内的焦点循环

### 8.3 ARIA 属性

- aria-label: 元素的文本标签
- aria-describedby: 元素的描述
- aria-expanded: 展开/折叠状态
- aria-hidden: 隐藏的元素
- role: 元素的语义角色

### 8.4 色彩对比度

- 正常文本: 至少 4.5:1
- 大文本 (≥18px): 至少 3:1
- 图标和图形: 至少 3:1

### 8.5 屏幕阅读器

- 提供有意义的 alt 文本
- 使用语义化 HTML 标签
- 为动态内容提供 aria-live 区域

---

## 附录

### A. 图标库

图标使用 Ant Design Icons Vue（组件库依赖 `@ant-design/icons-vue`），移动端另有 Vant 内置图标；
业务代码不得自造 SVG 图标集。

### B. CSS 变量速查（节选，完整列表见 tokens.css）

```css
:root {
  /* 品牌色 */
  --brand-500: #2f6bff;   /* 主色 */

  /* 语义色 */
  --success-500: #16a34a;
  --warning-500: #f59e0b;
  --danger-500: #e5484d;
  --info-500: #64748b;

  /* 文本 / 表面 / 边框 */
  --text-1: #0f172a; --text-2: #475569; --text-3: #64748b; --text-4: #94a3b8;
  --surface: #fff; --surface-sunken: #eef2f7; --surface-page: #eef2f7;
  --border-subtle: #eef2f7; --border-default: #e2e8f0; --border-strong: #cbd5e1;

  /* 字号 / 行高 */
  --font-size-caption: 12px; --font-size-body: 14px; --font-size-title: 16px;
  --font-size-h4: 18px; --font-size-h3: 20px; --font-size-h2: 24px; --font-size-h1: 30px;
  --line-height-tight: 1.3; --line-height-body: 1.6;

  /* 间距 */
  --space-1: 4px; --space-2: 8px; --space-3: 12px; --space-4: 16px;
  --space-5: 20px; --space-6: 24px; --space-8: 32px;

  /* 圆角 */
  --radius-xs: 4px; --radius-sm: 6px; --radius-md: 10px;
  --radius-lg: 14px; --radius-xl: 18px; --radius-2xl: 24px; --radius-pill: 999px;

  /* 阴影 */
  --shadow-card: 0 1px 2px rgb(15 23 42 / 0.04), 0 8px 24px rgb(15 23 42 / 0.05);
  --shadow-popover: 0 12px 32px rgb(15 23 42 / 0.12), 0 2px 8px rgb(15 23 42 / 0.06);
}
```

> 引用顺序：`tokens.css` → `reset.css` → 组件库样式 → `pc.css` / `mobile.css`。
> 组件库的 `--ar-*` 变量只是 tokens 的别名，不构成第二套色板。

---

**文档版本**: v1.1
**最后更新**: 2026-11-23
**维护者**: ui-mnj0fukd
