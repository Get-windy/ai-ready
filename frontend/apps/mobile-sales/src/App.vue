<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import TabBar from '@/components/layout/TabBar.vue'

const route = useRoute()
const showTabBar = computed(() => route.meta.showTabBar === true)

const tabBarItems = [
  { key: 'home', icon: 'apps-o', text: '工作台', path: '/' },
  { key: 'customer', icon: 'friends-o', text: '客户', path: '/customer' },
  { key: 'visit', icon: 'location-o', text: '拜访', path: '/visit' },
  { key: 'order', icon: 'orders-o', text: '订单', path: '/order' },
  { key: 'profile', icon: 'user-o', text: '我的', path: '/profile' }
]
</script>

<template>
  <div class="mobile-sales-app" :class="{ 'has-tabbar': showTabBar }">
    <router-view v-slot="{ Component }">
      <keep-alive>
        <component :is="Component" />
      </keep-alive>
    </router-view>
    <TabBar v-if="showTabBar" :items="tabBarItems" />
  </div>
</template>

<style lang="scss">
.mobile-sales-app {
  min-height: 100vh;
  min-height: 100dvh;
  background-color: var(--surface-sunken, #f5f7fb);
}

.mobile-sales-app.has-tabbar {
  padding-bottom: calc(var(--van-tabbar-height, 54px) + env(safe-area-inset-bottom, 0px));
}
</style>
