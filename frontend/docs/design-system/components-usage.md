# 基础组件库使用文档

> AI-Ready 前端基础组件库使用指南
> 包名: `@ai-ready/ui-components`（源码见 `frontend/packages/components`）
> 创建日期: 2026-04-27
> 版本: v1.1
> 最后更新: 2026-11-23

> **颜色来源**：组件库不维护独立色板。`src/styles/variables.scss` 中的 `--ar-*` 变量
> （`--ar-color-primary` / `--ar-color-success` / `--ar-text-color-*` / `--ar-border-*` 等）
> 全部映射到 `@ai-ready/styles` 的 tokens（`--brand-500`、`--success-500`、`--text-*`、`--border-*` …），
> 因此组件库换肤与主系统同步，页面不必对齐两套颜色。使用时请确保先引入 tokens.css。

---

## 目录

1. [快速开始](#快速开始)
2. [ARButton 按钮组件](#arbutton-按钮组件)
3. [ARInput 输入框组件](#arinput-输入框组件)
4. [ARForm 表单组件](#arform-表单组件)
5. [ARFormItem 表单项组件](#arformitem-表单项组件)
6. [卡片（无 ARCard，用 .ar-card）](#卡片无-arcard用-ar-card)

---

## 快速开始

### 引入样式（必须先做）

```typescript
// main.ts
import '@ai-ready/styles/tokens.css'   // 设计 token，唯一颜色来源
import '@ai-ready/styles/reset.css'
import '@ai-ready/ui-components/styles' // 组件库样式（--ar-* → tokens 的映射）
```

### 全局注册

```typescript
// main.ts
import { createApp } from 'vue'
import ARComponents from '@ai-ready/ui-components'

const app = createApp(App)
app.use(ARComponents)
app.mount('#app')
```

### 按需引入

```vue
<script setup lang="ts">
import { ARButton, ARInput } from '@ai-ready/ui-components'
</script>

<template>
  <ARButton type="primary">点击我</ARButton>
  <ARInput v-model="inputValue" aria-label="关键词" placeholder="请输入内容" />
</template>
```

---

## ARButton 按钮组件

### 基础用法

```vue
<template>
  <ARButton>默认按钮</ARButton>
  <ARButton type="primary">主要按钮</ARButton>
  <ARButton type="success">成功按钮</ARButton>
  <ARButton type="warning">警告按钮</ARButton>
  <ARButton type="danger">危险按钮</ARButton>
</template>
```

### 尺寸

```vue
<template>
  <ARButton size="large">大号按钮</ARButton>
  <ARButton>默认按钮</ARButton>
  <ARButton size="small">小号按钮</ARButton>
</template>
```

### 禁用状态

```vue
<template>
  <ARButton disabled>禁用按钮</ARButton>
  <ARButton type="primary" disabled>禁用主按钮</ARButton>
</template>
```

### Loading 状态

```vue
<template>
  <ARButton loading>加载中</ARButton>
  <ARButton type="primary" loading>提交中</ARButton>
</template>
```

### 图标按钮

```vue
<script setup lang="ts">
import { SearchOutlined } from '@ant-design/icons-vue'
</script>

<template>
  <ARButton icon="ar-icon-search">搜索</ARButton>
  <ARButton type="primary">
    <template #icon><SearchOutlined /></template>
    搜索
  </ARButton>
</template>
```

### 圆形和圆角

```vue
<template>
  <ARButton round>圆角按钮</ARButton>
  <ARButton circle>
    <el-icon><Search /></el-icon>
  </ARButton>
</template>
```

### Props

| 参数 | 说明 | 类型 | 可选值 | 默认值 |
|------|------|------|--------|--------|
| type | 类型 | string | primary/default/dashed/text/link | default |
| size | 尺寸 | string | large/default/small | default |
| plain | 朴素按钮 | boolean | - | false |
| round | 圆角按钮 | boolean | - | false |
| circle | 圆形按钮 | boolean | - | false |
| loading | 加载状态 | boolean | - | false |
| disabled | 禁用状态 | boolean | - | false |
| icon | 图标类名 | string | - | - |
| block | 块级按钮 | boolean | - | false |

### Events

| 事件名 | 说明 | 回调参数 |
|--------|------|----------|
| click | 点击事件 | event: MouseEvent |

---

## ARInput 输入框组件

### 基础用法

```vue
<script setup lang="ts">
import { ref } from 'vue'

const inputValue = ref('')
</script>

<template>
  <ARInput v-model="inputValue" placeholder="请输入内容" />
</template>
```

### 禁用状态

```vue
<template>
  <ARInput disabled placeholder="禁用状态" />
</template>
```

### 可清空

```vue
<template>
  <ARInput v-model="inputValue" clearable placeholder="可清空" />
</template>
```

### 图标

```vue
<script setup lang="ts">
import { UserOutlined, LockOutlined } from '@ant-design/icons-vue'
</script>

<template>
  <ARInput v-model="inputValue" prefix-icon="User" placeholder="请输入用户名" />
  <ARInput v-model="passwordValue" prefix-icon="Lock" type="password" placeholder="请输入密码" />
</template>
```

### 尺寸

```vue
<template>
  <ARInput size="large" placeholder="大号输入框" />
  <ARInput placeholder="默认输入框" />
  <ARInput size="small" placeholder="小号输入框" />
</template>
```

### 字数限制

```vue
<template>
  <ARInput v-model="inputValue" maxlength="50" show-word-limit placeholder="限制字数" />
</template>
```

### 可访问名称（必读）

输入框必须有可访问名称，三种方式任选其一：

```vue
<!-- 1. 外部 label（推荐配合 ARFormItem 的 name/prop 自动生成 for） -->
<label for="keyword">关键词</label>
<ARInput id="keyword" v-model="keyword" />

<!-- 2. 组件 prop -->
<ARInput v-model="keyword" aria-label="关键词" />

<!-- 3. 关联外部元素 -->
<span id="kw-label">关键词</span>
<ARInput v-model="keyword" aria-labelledby="kw-label" />
```

错误提示会通过 `aria-describedby` 自动关联，并设置 `aria-invalid="true"`。

### Props

| 参数 | 说明 | 类型 | 可选值 | 默认值 |
|------|------|------|--------|--------|
| type | 输入框类型 | string | text/password/number/email/url/tel | text |
| ariaLabel | 可访问名称 | string | - | - |
| ariaLabelledby | 外部标签元素 id | string | - | - |
| ariaDescribedby | 帮助文本元素 id | string | - | - |
| required | 必填标记（透传 aria-required） | boolean | - | false |
| modelValue | 绑定值 | string/number | - | - |
| placeholder | 占位符 | string | - | - |
| disabled | 禁用状态 | boolean | - | false |
| readonly | 只读状态 | boolean | - | false |
| clearable | 可清空 | boolean | - | false |
| maxlength | 最大长度 | number | - | - |
| showWordLimit | 显示字数统计 | boolean | - | false |
| size | 尺寸 | string | large/default/small | default |
| prefixIcon | 前缀图标 | string | - | - |
| suffixIcon | 后缀图标 | string | - | - |

### Events

| 事件名 | 说明 | 回调参数 |
|--------|------|----------|
| input | 输入事件 | value: string |
| change | 值改变事件 | value: string |
| focus | 获得焦点 | event: FocusEvent |
| blur | 失去焦点 | event: FocusEvent |
| clear | 清空事件 | - |

---

## ARForm 表单组件

### 基础用法

```vue
<script setup lang="ts">
import { reactive } from 'vue'

const formData = reactive({
  username: '',
  password: '',
})

const handleSubmit = () => {
  console.log('提交表单', formData)
}
</script>

<template>
  <ARForm :model="formData" @submit="handleSubmit">
    <ARFormItem label="用户名" prop="username">
      <ARInput v-model="formData.username" />
    </ARFormItem>
    <ARFormItem label="密码" prop="password">
      <ARInput v-model="formData.password" type="password" />
    </ARFormItem>
    <ARFormItem>
      <ARButton type="primary" native-type="submit">提交</ARButton>
    </ARFormItem>
  </ARForm>
</template>
```

### 表单验证

```vue
<script setup lang="ts">
import { reactive } from 'vue'

const formData = reactive({
  email: '',
  age: '',
})

const rules = {
  email: [
    { required: true, message: '请输入邮箱', trigger: 'blur' },
    { type: 'email', message: '邮箱格式不正确', trigger: 'blur' },
  ],
  age: [
    { required: true, message: '请输入年龄', trigger: 'blur' },
    { type: 'number', message: '年龄必须为数字', trigger: 'blur' },
    { min: 18, max: 100, message: '年龄必须在18-100之间', trigger: 'blur' },
  ],
}
</script>

<template>
  <ARForm :model="formData" :rules="rules">
    <ARFormItem label="邮箱" prop="email">
      <ARInput v-model="formData.email" />
    </ARFormItem>
    <ARFormItem label="年龄" prop="age">
      <ARInput v-model="formData.age" type="number" />
    </ARFormItem>
  </ARForm>
</template>
```

### 标签位置

```vue
<template>
  <!-- 标签在左侧 -->
  <ARForm :model="formData" label-position="left">
    <ARFormItem label="用户名" prop="username">
      <ARInput v-model="formData.username" />
    </ARFormItem>
  </ARForm>

  <!-- 标签在右侧 -->
  <ARForm :model="formData" label-position="right">
    <ARFormItem label="用户名" prop="username">
      <ARInput v-model="formData.username" />
    </ARFormItem>
  </ARForm>

  <!-- 标签在顶部 -->
  <ARForm :model="formData" label-position="top">
    <ARFormItem label="用户名" prop="username">
      <ARInput v-model="formData.username" />
    </ARFormItem>
  </ARForm>
</template>
```

### Props

| 参数 | 说明 | 类型 | 可选值 | 默认值 |
|------|------|------|--------|--------|
| model | 表单数据对象 | object | - | {} |
| rules | 表单验证规则 | object | - | {} |
| labelPosition | 表单域标签的位置 | string | left/right/top | right |
| labelWidth | 标签的宽度 | string/number | - | 100px |
| labelSuffix | 表单域标签的后缀 | string | - | - |
| hideRequiredAsterisk | 是否隐藏必填标记 | boolean | - | false |
| showMessage | 是否显示校验错误信息 | boolean | - | true |
| disabled | 是否禁用该表单内的所有组件 | boolean | - | false |
| size | 用于控制该表单内组件的尺寸 | string | large/default/small | - |

### Methods

| 方法名 | 说明 | 参数 |
|--------|------|------|
| validate | 对整个表单进行验证 | callback: (valid: boolean) => void |
| validateField | 对部分表单字段进行验证 | props: string \| string[], callback |
| resetFields | 对整个表单进行重置 | - |
| clearValidate | 清除验证结果 | props: string \| string[] |

---

## ARFormItem 表单项组件

### 基础用法

```vue
<template>
  <ARFormItem label="用户名" prop="username">
    <ARInput v-model="formData.username" />
  </ARFormItem>
</template>
```

### 必填项

```vue
<template>
  <ARFormItem label="邮箱" prop="email" required>
    <ARInput v-model="formData.email" />
  </ARFormItem>
</template>
```

### 自定义验证规则

```vue
<script setup lang="ts">
const customRules = {
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    {
      validator: (rule: any, value: any, callback: any) => {
        if (value && value.length < 3) {
          callback(new Error('用户名长度不能少于3位'))
        } else {
          callback()
        }
      },
      trigger: 'blur',
    },
  ],
}
</script>

<template>
  <ARForm :model="formData" :rules="customRules">
    <ARFormItem label="用户名" prop="username">
      <ARInput v-model="formData.username" />
    </ARFormItem>
  </ARForm>
</template>
```

### Props

| 参数 | 说明 | 类型 | 可选值 | 默认值 |
|------|------|------|--------|--------|
| label | 标签文本 | string | - | - |
| prop | 表单域 model 字段名 | string | - | - |
| required | 是否必填 | boolean | - | false |
| rules | 表单验证规则 | object \| array | - | - |
| error | 表单域验证错误信息 | string | - | - |
| validateStatus | 表单域的校验状态 | string | success/warning/error | - |
| showMessage | 是否显示校验错误信息 | boolean | - | true |
| inlineMessage | 是否以行内形式展示校验信息 | boolean | - | false |

---

## 深色模式

所有组件都支持深色模式，颜色来自 tokens 的暗色分支，有两种开启方式：

1. **跟随系统**：tokens 中已内置 `@media (prefers-color-scheme: dark)`，无需任何代码。
2. **手动切换**：给 `<html>` 加 `.dark` 类（同时保留 `data-theme="dark"` 作为兼容别名），
   加 `.light` 可强制亮色：

```typescript
document.documentElement.classList.add('dark')    // 开启暗色
document.documentElement.classList.remove('dark') // 回到跟随系统
document.documentElement.classList.add('light')   // 强制亮色
```

> 组件库的 `[data-theme='dark']` / `.dark` 分支只覆盖按钮与控件级变量，色值仍来自 tokens，
> 不再有独立的暗色色板。

---

## TypeScript 支持

所有组件都提供了完整的 TypeScript 类型定义：

```typescript
import type { ButtonProps, InputProps, FormProps, FormItemProps } from '@ai-ready/ui-components'

// 使用类型
const buttonProps: ButtonProps = {
  type: 'primary',
  size: 'large',
}
```

---

**文档版本**: v1.1
**最后更新**: 2026-11-23

---

## 卡片（无 ARCard，用 .ar-card）

组件库不提供 `ARCard`。卡片用全局工具类（定义在 `packages/styles/src/pc.css` 与 `mobile.css`）：

```vue
<template>
  <div class="ar-card">
    <div class="ar-card-pad">
      <h3 class="ar-section-title">区域标题</h3>
      <p class="ar-muted">内容描述</p>
    </div>
  </div>
</template>
```

| 类名 | 说明 |
|------|------|
| `.ar-card` | 圆角 `--radius-lg` + `--border-default` 细边 + `--shadow-card` |
| `.ar-card-pad` | 内边距 16/20px（PC）或 16px（移动端） |
| `.ar-page` | 页面根容器，统一内边距与 `--surface-page` 背景 |

需要 title/extra 插槽时直接用 Ant Design Vue 的 `a-card`（`pc.css` 已统一其边框与阴影）。
