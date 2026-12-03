<template>
  <div
    class="tabs-view"
    @contextmenu.prevent="handleContextMenu"
  >
    <div
      ref="tabsScrollRef"
      class="tabs-scroll"
      role="tablist"
      aria-label="已打开页面"
    >
      <div
        v-for="tab in tabsStore.tabs"
        :key="tab.path"
        class="tabs-tab"
        :class="{
          active: tabsStore.activeTabPath === tab.path,
          pinned: tab.pinned,
          dirty: tab.dirty
        }"
        role="tab"
        :aria-selected="tabsStore.activeTabPath === tab.path"
        :tabindex="tabsStore.activeTabPath === tab.path ? 0 : -1"
        :data-path="tab.path"
        draggable="false"
        @click="switchTab(tab)"
        @keydown.enter.prevent="switchTab(tab)"
        @keydown.space.prevent="switchTab(tab)"
        @mouseup.middle="handleMiddleClick(tab)"
      >
        <LoadingOutlined
          v-if="tab.loading"
          class="tab-loading"
          aria-hidden="true"
        />
        <PushpinFilled
          v-if="tab.pinned"
          class="tab-pin"
          aria-hidden="true"
        />
        <div class="tab-title">
          <span class="tab-title-text">{{ tab.title }}</span>
          <span
            v-if="tab.dirty"
            class="tab-dirty-dot"
            aria-label="有未保存修改"
          >●</span>
        </div>
        <button
          v-if="!tab.pinned"
          type="button"
          class="tab-close"
          :aria-label="`关闭 ${tab.title}`"
          @click.stop="closeTab(tab)"
        >
          <CloseOutlined aria-hidden="true" />
        </button>
      </div>
    </div>

    <!-- 标签页操作菜单 -->
    <a-dropdown
      v-model:open="contextMenuVisible"
      :trigger="['contextmenu']"
    >
      <div style="display: none" />
      <template #overlay>
        <a-menu @click="handleContextAction">
          <a-menu-item key="close-current">
            <CloseOutlined /> 关闭当前
          </a-menu-item>
          <a-menu-item key="close-others">
            <FileTextOutlined /> 关闭其他
          </a-menu-item>
          <a-menu-item key="close-right">
            <ArrowRightOutlined /> 关闭右侧
          </a-menu-item>
          <a-menu-divider />
          <a-menu-item key="close-all">
            <DeleteOutlined /> 关闭全部
          </a-menu-item>
          <a-menu-divider />
          <a-menu-item key="pin-current">
            <PushpinOutlined /> {{ contextTab?.pinned ? '取消固定' : '固定标签页' }}
          </a-menu-item>
        </a-menu>
      </template>
    </a-dropdown>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import {
  CloseOutlined,
  LoadingOutlined,
  FileTextOutlined,
  ArrowRightOutlined,
  DeleteOutlined,
  PushpinOutlined,
  PushpinFilled
} from '@ant-design/icons-vue'
import { useTabsStore, type TabItem } from '@/stores/tabs'

const router = useRouter()
const route = useRoute()
const tabsStore = useTabsStore()

const contextMenuVisible = ref(false)
const contextTab = ref<TabItem | null>(null)
const tabsScrollRef = ref<HTMLDivElement>()

function switchTab(tab: TabItem) {
  if (tabsStore.activeTabPath !== tab.path) {
    tabsStore.activeTabPath = tab.path
    router.push(tab.path)
  }
}

function closeTab(tab: TabItem) {
  if (tab.pinned) return
  const nextPath = tabsStore.closeTab(tab.path)
  // 关闭的不是当前页签时，activeTabPath 不变，nextPath 就是当前路由。
  // 重复 push 会被 Vue Router 判为 duplicated，afterEach 中的耗时统计会错记成
  // 上一次导航的累计值（实测表现为同路由 8~14s 的假耗时）。
  if (nextPath !== route.path && nextPath !== route.fullPath) {
    router.push(nextPath)
  }
}

function handleMiddleClick(tab: TabItem) {
  if (!tab.pinned) {
    closeTab(tab)
  }
}

function handleContextMenu(e: MouseEvent) {
  const target = (e.target as HTMLElement).closest('.tabs-tab')
  if (target) {
    const path = target.getAttribute('data-path')
    contextTab.value = tabsStore.tabs.find(t => t.path === path) || null
    if (contextTab.value) {
      contextMenuVisible.value = true
    }
  }
}

function handleContextAction({ key }: Record<string, any>) {
  const tab = contextTab.value
  if (!tab) return

  switch (key) {
    case 'close-current':
      closeTab(tab)
      break
    case 'close-others':
      tabsStore.closeOtherTabs(tab.path)
      if (tabsStore.activeTabPath !== route.path) {
        router.push(tabsStore.activeTabPath)
      }
      break
    case 'close-right':
      tabsStore.closeRightTabs(tab.path)
      if (tabsStore.activeTabPath !== route.path) {
        router.push(tabsStore.activeTabPath)
      }
      break
    case 'close-all':
      tabsStore.closeAllTabs()
      if (tabsStore.activeTabPath !== route.path && tabsStore.activeTabPath !== route.fullPath) {
        router.push(tabsStore.activeTabPath)
      }
      break
    case 'pin-current':
      tab.pinned = !tab.pinned
      break
  }
  contextMenuVisible.value = false
}
</script>

<style scoped>
/* 2026 视觉刷新：由「浏览器标签页」改为轻量胶囊页签 */
.tabs-view {
  display: flex;
  align-items: center;
  height: 40px;
  padding: 0 8px;
  background: var(--surface);
  border-bottom: 1px solid var(--border-default);
  user-select: none;
}

.tabs-scroll {
  display: flex;
  align-items: center;
  gap: 6px;
  overflow-x: auto;
  overflow-y: hidden;
  flex: 1;
  padding: 6px 0;
  scrollbar-width: none;
}

.tabs-scroll::-webkit-scrollbar {
  display: none;
}

.tabs-tab {
  position: relative;
  display: flex;
  align-items: center;
  gap: 4px;
  height: 28px;
  padding: 0 10px 0 12px;
  flex-shrink: 0;
  font-size: 13px;
  color: var(--text-2);
  white-space: nowrap;
  cursor: pointer;
  background: transparent;
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  transition: background var(--motion-fast) var(--ease-standard),
    color var(--motion-fast) var(--ease-standard),
    border-color var(--motion-fast) var(--ease-standard);
}

.tabs-tab:hover {
  color: var(--text-1);
  background: var(--surface-hover);
}

.tabs-tab.active {
  color: var(--brand-600);
  font-weight: 600;
  background: var(--brand-50);
  border-color: var(--brand-100);
}

.tab-pin {
  font-size: 10px;
  color: var(--brand-500);
  transform: rotate(-20deg);
}

.tab-title {
  display: flex;
  align-items: center;
  gap: 4px;
}

.tab-title-text {
  max-width: 140px;
  overflow: hidden;
  text-overflow: ellipsis;
}

.tab-dirty-dot {
  color: var(--warning-500);
  font-size: 10px;
}

.tab-loading {
  font-size: 12px;
  color: var(--brand-500);
  animation: spin 1s linear infinite;
}

.tab-close {
  position: static;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  margin-left: 2px;
  padding: 0;
  font-size: 10px;
  line-height: 1;
  color: var(--text-4);
  background: transparent;
  border: 0;
  border-radius: var(--radius-xs);
  cursor: pointer;
  opacity: 0;
  transition: opacity var(--motion-fast) var(--ease-standard),
    background var(--motion-fast) var(--ease-standard),
    color var(--motion-fast) var(--ease-standard);
}

.tabs-tab:hover .tab-close,
.tabs-tab.active .tab-close,
.tabs-tab:focus-within .tab-close {
  opacity: 1;
}

.tab-close:hover {
  color: var(--danger-500);
  background: color-mix(in srgb, var(--danger-500) 12%, transparent);
}

@keyframes spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}
</style>
