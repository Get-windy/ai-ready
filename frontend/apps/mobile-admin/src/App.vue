<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import TabBar from '@/components/layout/TabBar.vue'

const route = useRoute()
const showTabBar = computed(() => route.meta.showTabBar === true)

const tabBarItems = [
  { key: 'home', icon: 'wap-home-o', text: '首页', path: '/' },
  { key: 'approval', icon: 'todo-list-o', text: '审批', path: '/approval' },
  { key: 'customer', icon: 'friends-o', text: '客户', path: '/customer' },
  { key: 'order', icon: 'orders-o', text: '订单', path: '/order' },
  { key: 'user', icon: 'user-o', text: '我的', path: '/profile' }
]
</script>

<template>
  <div
    class="mobile-admin-app"
    :class="{ 'has-tabbar': showTabBar }"
  >
    <router-view v-slot="{ Component }">
      <keep-alive>
        <component :is="Component" />
      </keep-alive>
    </router-view>
    <TabBar v-if="showTabBar" :items="tabBarItems" />
  </div>
</template>

<style lang="scss">
.mobile-admin-app {
  min-height: 100vh;
  min-height: 100dvh;
  background-color: var(--surface-sunken, #f5f7fb);
}

.mobile-admin-app.has-tabbar {
  padding-bottom: calc(var(--van-tabbar-height, 54px) + env(safe-area-inset-bottom, 0px));
}
</style>