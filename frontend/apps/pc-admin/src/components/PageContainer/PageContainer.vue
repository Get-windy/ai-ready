<template>
  <div
    ref="containerRef"
    :class="['page-container', {
      'page-container--full-height': fullHeight,
      'page-container--padded': bodyPadding
    }]"
  >
    <!-- 网络重连横幅 -->
    <ReconnectBanner />

    <!-- 顶部区域：面包屑/标题 -->
    <slot name="header">
      <div
        v-if="title || $slots.headerContent"
        class="page-container__header"
      >
        <div class="page-container__header-left">
          <h2
            v-if="title"
            class="page-container__title"
          >
            {{ title }}
          </h2>
          <slot name="headerContent" />
        </div>
        <div class="page-container__header-right">
          <slot name="headerExtra" />
        </div>
      </div>
    </slot>

    <!-- 搜索/筛选区 -->
    <div
      v-if="$slots.filter"
      class="page-container__filter"
    >
      <slot name="filter" />
    </div>

    <!-- 核心内容区：flex-grow 占据剩余所有空间 -->
    <div class="page-container__body">
      <slot />
    </div>

    <!-- 底部区域：分页等 -->
    <div
      v-if="$slots.footer"
      class="page-container__footer"
    >
      <slot name="footer" />
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, onUnmounted } from 'vue'
import ReconnectBanner from '@/components/ReconnectBanner/ReconnectBanner.vue'

defineProps<{
  title?: string
  fullHeight?: boolean
  bodyPadding?: boolean
}>()

const containerRef = ref<HTMLDivElement>()

// 窗口 resize 时触发自定义事件，让子组件（如 TableList）可以重新计算高度
const emit = defineEmits<{
  resize: [height: number]
}>()

let resizeObserver: ResizeObserver | null = null

onMounted(() => {
  if (containerRef.value) {
    resizeObserver = new ResizeObserver((entries) => {
      for (const entry of entries) {
        emit('resize', entry.contentRect.height)
      }
    })
    resizeObserver.observe(containerRef.value)
  }
})

onUnmounted(() => {
  if (resizeObserver) {
    resizeObserver.disconnect()
    resizeObserver = null
  }
})
</script>

<style scoped>
.page-container {
  display: flex;
  flex-direction: column;
  height: 100%;
  width: 100%;
  overflow: hidden; /* 禁止容器本身滚动，让子区域内部滚动 */
  /* 页面底统一浅灰：白色卡片/表格/弹层才能与背景分层（Ant Design Pro 口径） */
  background: var(--surface-page);
}

/* 全高模式：填满整个视口高度（100dvh 兼容移动端地址栏收起） */
.page-container--full-height {
  height: 100vh;
  height: 100dvh;
}

/* 内边距模式 */
.page-container--padded {
  padding: var(--space-4) var(--space-5);
}

/* ---- 顶部标题/面包屑 ---- */
.page-container__header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-shrink: 0;
  padding: var(--space-4) var(--space-5) var(--space-2);
  /* 标题直接落在页面灰底上，不再单独铺一层白 */
  background: transparent;
  min-height: 56px;
}

.page-container__header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}

.page-container__title {
  font-size: var(--font-size-h4);
  font-weight: 650;
  letter-spacing: var(--letter-spacing-tight);
  color: var(--text-1);
  margin: 0;
  line-height: var(--line-height-tight);
}

.page-container__header-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

/* ---- 搜索/筛选区 ---- */
.page-container__filter {
  flex-shrink: 0;
  padding: var(--space-3) var(--space-4);
  background: var(--surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-xs);
  margin: 0 var(--space-5) var(--space-2);
}

/* ---- 核心内容区 ---- */
.page-container__body {
  flex: 1;
  overflow: hidden; /* 内容区本身不滚动，让内部表格控制滚动 */
  display: flex;
  flex-direction: column;
  min-height: 0; /* flex 子项收缩所需 */
  padding-top: var(--space-2);
}

/* padded 模式已经有外层留白，内部区域不再重复缩进 */
.page-container--padded .page-container__filter {
  margin-left: 0;
  margin-right: 0;
}

/* ---- 底部栏 ---- */
.page-container__footer {
  flex-shrink: 0;
  background: var(--surface);
  border-top: 1px solid var(--border-subtle);
}
</style>
