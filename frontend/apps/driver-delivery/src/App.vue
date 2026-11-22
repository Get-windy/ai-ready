<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import TabBar from '@/components/layout/TabBar.vue'

const route = useRoute()

/** 路由显式声明 `showTabBar: false` 时隐藏（登录/详情/签收/验车/绑定/交车等）；未声明默认显示 */
const showTabBar = computed(() => route.meta.showTabBar !== false)

const tabBarItems = [
  { key: 'order', icon: 'todo-list-o', text: '订单', path: '/order' },
  { key: 'delivery', icon: 'logistics', text: '配送', path: '/delivery' },
  { key: 'myRoute', icon: 'logistics', text: '路线', path: '/my-route' },
  { key: 'map', icon: 'location-o', text: '地图', path: '/map' },
  { key: 'user', icon: 'user-o', text: '我的', path: '/user' }
]
</script>

<template>
  <div class="delivery-app" :class="{ 'with-tabbar': showTabBar }">
    <router-view v-slot="{ Component }">
      <keep-alive>
        <component :is="Component" />
      </keep-alive>
    </router-view>
    <TabBar v-if="showTabBar" :items="tabBarItems" />
  </div>
</template>

<style lang="scss">
.delivery-app {
  min-height: 100vh;
  min-height: 100dvh;
  background-color: var(--surface-sunken, #f5f7fb);

  &.with-tabbar {
    padding-bottom: calc(var(--van-tabbar-height, 54px) + env(safe-area-inset-bottom, 0px));
  }
}
</style>