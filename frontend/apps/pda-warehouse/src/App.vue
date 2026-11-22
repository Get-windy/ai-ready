<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import TabBar from '@/components/layout/TabBar.vue'

const route = useRoute()
/** 仅当路由 meta.showTabBar !== false 时显示；未声明 meta 的页面默认显示 */
const showTabBar = computed(() => route.meta.showTabBar !== false)

const tabBarItems = [
  { key: 'task', icon: 'todo-list-o', text: '任务', path: '/task' },
  { key: 'receive', icon: 'logistics', text: '收货', path: '/receive' },
  { key: 'pick', icon: 'goods-collect-o', text: '拣货', path: '/pick' },
  { key: 'check', icon: 'passed', text: '盘点', path: '/check' },
  { key: 'user', icon: 'user-o', text: '我的', path: '/user' }
]
</script>

<template>
  <div class="pda-app" :class="{ 'with-tabbar': showTabBar }">
    <router-view v-slot="{ Component }">
      <keep-alive>
        <component :is="Component" />
      </keep-alive>
    </router-view>
    <TabBar v-if="showTabBar" :items="tabBarItems" />
  </div>
</template>

<style lang="scss">
.pda-app {
  min-height: 100vh;
  min-height: 100dvh;
  background-color: var(--surface-sunken, #f5f7fb);

  &.with-tabbar {
    padding-bottom: calc(var(--van-tabbar-height, 54px) + env(safe-area-inset-bottom, 0px));
  }
}
</style>