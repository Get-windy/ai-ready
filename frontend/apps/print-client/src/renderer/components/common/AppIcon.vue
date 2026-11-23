<script setup lang="ts">
/**
 * 本地 SVG 图标集（不引入 @ant-design/icons-vue，避免新增依赖）。
 *
 * 统一 24x24 viewBox、纯 stroke 描边、currentColor 取色，
 * 因此在任意文字颜色/暗色主题下都能自动跟随，也不会出现 emoji 在不同
 * Windows 字体下渲染不一致的问题。
 */
export type IconName =
  | 'text'
  | 'variable'
  | 'table'
  | 'image'
  | 'minus'
  | 'mobile'
  | 'square'
  | 'barcode'
  | 'qrcode'
  | 'refresh'
  | 'close'

withDefaults(
  defineProps<{
    /** 图标名称 */
    name: IconName
    /** 像素尺寸，默认 20 */
    size?: number | string
    /** 线宽，默认 1.75（24 网格下视觉最稳） */
    strokeWidth?: number | string
  }>(),
  {
    size: 20,
    strokeWidth: 1.75
  }
)
</script>

<template>
  <svg
    class="app-icon"
    :width="size"
    :height="size"
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    :stroke-width="strokeWidth"
    stroke-linecap="round"
    stroke-linejoin="round"
    aria-hidden="true"
    focusable="false"
  >
    <!-- 文本：T 字形 -->
    <g v-if="name === 'text'">
      <path d="M5 5h14" />
      <path d="M12 5v14" />
      <path d="M9 19h6" />
    </g>

    <!-- 变量：代码尖括号 -->
    <g v-else-if="name === 'variable'">
      <path d="M9 7 4 12l5 5" />
      <path d="m15 7 5 5-5 5" />
    </g>

    <!-- 表格：九宫格 -->
    <g v-else-if="name === 'table'">
      <rect x="3" y="4" width="18" height="16" rx="2" />
      <path d="M3 10h18" />
      <path d="M3 15h18" />
      <path d="M9 10v10" />
      <path d="M15 10v10" />
    </g>

    <!-- 图片：相框 + 山 + 太阳 -->
    <g v-else-if="name === 'image'">
      <rect x="3" y="4" width="18" height="16" rx="2" />
      <circle cx="8.5" cy="9.5" r="1.5" />
      <path d="m4 17 5-5 4 4 3-3 4 4" />
    </g>

    <!-- 线条 -->
    <g v-else-if="name === 'minus'">
      <path d="M4 12h16" />
    </g>

    <!-- 手机 -->
    <g v-else-if="name === 'mobile'">
      <rect x="7" y="2.5" width="10" height="19" rx="2.5" />
      <path d="M11 18.5h2" />
    </g>

    <!-- 方形/占位框 -->
    <g v-else-if="name === 'square'">
      <rect x="4" y="4" width="16" height="16" rx="2" />
    </g>

    <!-- 条形码 -->
    <g v-else-if="name === 'barcode'">
      <path d="M4 6v12" />
      <path d="M7 6v12" />
      <path d="M10 6v12" />
      <path d="M13 6v8" />
      <path d="M16 6v12" />
      <path d="M20 6v12" />
    </g>

    <!-- 二维码 -->
    <g v-else-if="name === 'qrcode'">
      <rect x="3.5" y="3.5" width="6" height="6" rx="1" />
      <rect x="14.5" y="3.5" width="6" height="6" rx="1" />
      <rect x="3.5" y="14.5" width="6" height="6" rx="1" />
      <path d="M14.5 14.5h3v3h-3z" />
      <path d="M20.5 14.5v6h-6" />
    </g>

    <!-- 刷新 -->
    <g v-else-if="name === 'refresh'">
      <path d="M20 12a8 8 0 1 1-2.4-5.7" />
      <path d="M20 4v5h-5" />
    </g>

    <!-- 关闭 -->
    <g v-else-if="name === 'close'">
      <path d="m6 6 12 12" />
      <path d="m18 6-12 12" />
    </g>
  </svg>
</template>

<style scoped>
.app-icon {
  display: inline-block;
  flex-shrink: 0;
  vertical-align: middle;
}
</style>
