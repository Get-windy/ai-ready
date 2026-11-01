<template>
  <div :class="['page-tabs', {
    'page-tabs--with-panes': withPanes,
    'page-tabs--dense': tabs.length > 5,
  }]">
    <!-- 通用页签栏：深色居中，与 CategoryListLayout 的页签保持一致 -->
    <div class="tab-bar">
      <div class="tab-items">
        <div
          v-for="tab in tabs"
          :key="tab.key"
          :class="['tab-item', { active: activeKey === tab.key }]"
          @click="select(tab.key)"
        >
          <slot
            name="tab"
            :tab="tab"
          >{{ tab.label }}</slot>
        </div>
      </div>
      <div
        v-if="$slots.extra"
        class="tab-extra"
      >
        <slot name="extra" />
      </div>
    </div>

    <!--
      默认保留 a-tabs 的内容面板：业务页仍用 <a-tab-pane> 写内容，
      这里只负责把 Ant 默认的页签头隐藏、换成上面的通用页签栏。
      内容在外部自行按 activeKey 切换的页面（如固定资产）传 :with-panes="false"。
    -->
    <a-tabs
      v-if="withPanes"
      :active-key="activeKey"
      class="page-tabs__panes"
      @change="select"
    >
      <slot />
    </a-tabs>
  </div>
</template>

<script setup lang="ts">
export interface PageTab {
  key: string
  label: string
}

const props = withDefaults(defineProps<{
  tabs: PageTab[]
  /** 当前激活页签 */
  activeKey?: string
  /** 是否渲染 a-tabs 内容面板；仅借用页签栏时传 false */
  withPanes?: boolean
}>(), {
  activeKey: '',
  withPanes: true,
})

const emit = defineEmits<{
  'update:activeKey': [key: string]
  'change': [key: string]
}>()

function select(key: string) {
  // 点击当前页签不重复触发 @change，避免业务页重复拉接口
  if (key === props.activeKey) return
  emit('update:activeKey', key)
  emit('change', key)
}
</script>

<style scoped>
.page-tabs {
  display: flex;
  flex-direction: column;
  min-height: 0;
  flex-shrink: 0;
}
/* 带内容面板时作为父级 flex 容器的剩余高度承载者；仅页签栏模式不参与拉伸 */
.page-tabs--with-panes {
  flex: 1;
}

/* ── 页签栏：深色背景 + 居中，与 CategoryListLayout 同一视觉 ── */
.tab-bar {
  display: flex;
  align-items: flex-end;
  background: #4a4a4a;
  flex-shrink: 0;
  position: relative;
  z-index: 3;
}
.tab-items {
  display: flex;
  justify-content: center;
  align-items: flex-end;
  gap: 4px;
  height: 38px;
  padding: 0 20px;
  flex: 1;
  min-width: 0;
  overflow-x: auto;
  scrollbar-width: none;
}
.tab-items::-webkit-scrollbar {
  display: none;
}
/* 页签较多时收紧间距并从左排列，避免居中导致两侧被裁掉 */
.page-tabs--dense .tab-items {
  justify-content: flex-start;
  padding: 0 12px;
}
.page-tabs--dense .tab-item {
  padding: 6px 12px;
  font-size: 13px;
}
.tab-item {
  padding: 6px 22px;
  font-size: 14px;
  color: rgba(255, 255, 255, 0.7);
  cursor: pointer;
  transition: color 0.2s;
  user-select: none;
  white-space: nowrap;
  position: relative;
  border-radius: 6px 6px 0 0;
  border: 1px solid rgba(255, 255, 255, 0.15);
  border-bottom: none;
}
.tab-item:hover:not(.active) {
  color: #fff;
  background: rgba(255, 255, 255, 0.08);
}
.tab-item.active {
  color: var(--text-1, #0f172a);
  background: var(--surface, #fff);
  font-weight: 500;
  border-color: #fff;
  padding-bottom: 8px;
  margin-bottom: -1px;
  z-index: 2;
}
.tab-item.active::before,
.tab-item.active::after {
  content: '';
  position: absolute;
  bottom: 0;
  width: 9999px;
  height: 1px;
  background: rgba(255, 255, 255, 0.15);
}
.tab-item.active::before { right: 100%; }
.tab-item.active::after { left: 100%; }
.tab-extra {
  padding: 0 16px 8px;
  color: rgba(255, 255, 255, 0.75);
  font-size: 12px;
  white-space: nowrap;
  flex-shrink: 0;
}

/* ── 内容面板：隐藏 Ant 自带页签头，内容区撑满 ── */
.page-tabs__panes {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.page-tabs__panes :deep(.ant-tabs-nav) {
  display: none;
}
.page-tabs__panes :deep(.ant-tabs-content-holder) {
  flex: 1;
  min-height: 0;
}
.page-tabs__panes :deep(.ant-tabs-content) {
  height: 100%;
}
.page-tabs__panes :deep(.ant-tabs-tabpane) {
  height: 100%;
}
</style>
