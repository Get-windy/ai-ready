<script setup lang="ts">
/**
 * 商城 App 根组件。
 *
 * 多租户店铺识别（2026-11-20 调整，对齐业界做法）：
 *  - 店铺的稳定标识是「店铺编码」，不是域名。Shopify 用永久 `{store}.myshopify.com`，
 *    本项目用 `tenant_shop_config.shop_code`；
 *  - 入口优先级：`?shop=编码` / `/s/编码` → `?tenantId=` → 上次记住的店铺 → 环境变量；
 *    `auth_domain`（自定义域名）是可选增强，不要求每个租户都有域名；
 *  - 解析不到店铺时渲染「店铺入口」页，**不发业务请求**，避免整屏 400。
 */
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { useCartStore } from '@/stores/cart'
import { useShopStore } from '@/stores/shop'
import { useMessageStore } from '@/stores/message'
import TabBar from '@/components/layout/TabBar.vue'
import ShopEntry from '@/views/shop-entry/index.vue'
import { currentShopTenantId, resolveShopByCode, resolveShopTenantId } from '@/utils/shop'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const cartStore = useCartStore()
const shopStore = useShopStore()
const messageStore = useMessageStore()

userStore.init()
cartStore.loadCart()

// 同步来源：?tenantId / localStorage / VITE_DEFAULT_TENANT_ID
resolveShopTenantId()

const hasShop = ref(!!currentShopTenantId())
const shopReady = ref(false)

const tabBarItems = [
  { key: 'home', icon: 'wap-home-o', text: '首页', path: '/' },
  { key: 'category', icon: 'apps-o', text: '分类', path: '/category' },
  { key: 'message', icon: 'chat-o', text: '消息', path: '/message' },
  { key: 'cart', icon: 'shopping-cart-o', text: '购物车', path: '/cart' },
  { key: 'user', icon: 'user-o', text: '我的', path: '/user' }
]

const showTabBar = computed(() => route.meta?.showTabBar !== false)

/**
 * 从 URL 识别店铺：`?shop=编码` 或 `/s/编码`（二维码/分享链接的两种等价写法）。
 *
 * 2026-11-20：URL 带店铺时**总是覆盖**本机缓存并刷新为该店铺 ——
 * 原逻辑只在"本机无缓存"时解析，导致已访问过 A 店的用户点 B 店分享链接仍进 A 店。
 * 返回 true 表示 URL 明确携带了店铺参数。
 */
async function resolveShopFromUrl(): Promise<boolean> {
  const queryCode = new URLSearchParams(window.location.search).get('shop')
  const pathMatch = window.location.pathname.match(/^\/s\/([^/?#]+)/)
  const code = queryCode || (pathMatch ? decodeURIComponent(pathMatch[1]) : null)
  if (!code) return false
  const tenantId = await resolveShopByCode(code)
  if (tenantId) {
    hasShop.value = true
  } else {
    // URL 指定了店铺却解析失败：不能继续用缓存里的旧店铺，交给店铺入口页提示
    hasShop.value = false
  }
  return true
}

async function loadShopData() {
  // 店铺配置/标签/公告都依赖 X-Tenant-Id，只有识别到店铺后才请求
  await shopStore.init()
  messageStore.load()
}

onMounted(async () => {
  const fromUrl = await resolveShopFromUrl()
  if (hasShop.value) {
    // 先加载店铺配置再渲染页面：价格三态依赖 guestShowPrice/auditStatus，
    // 配置未到位时会短暂把已认证用户误判成「认证后可见价」。
    await loadShopData()
    shopReady.value = true
    // 入口路径 `/s/{code}` 只是携带店铺，进店后回到首页；`?shop=` 同样清理掉，
    // 避免刷新时反复覆盖（店铺已写入 localStorage，后续沿用）。
    if (/^\/s\//.test(window.location.pathname) || fromUrl) {
      router.replace({ path: '/' })
    }
  } else {
    shopReady.value = true
  }
})

const onShopEntered = async () => {
  hasShop.value = true
  await loadShopData()
  router.replace('/')
}
</script>

<template>
  <div v-if="!shopReady" class="mall-boot">
    <van-loading size="24" vertical>正在进入店铺…</van-loading>
  </div>

  <ShopEntry v-else-if="!hasShop" @entered="onShopEntered" />

  <div v-else class="mall-app">
    <router-view />
    <TabBar v-if="showTabBar" :items="tabBarItems" />
  </div>
</template>

<style lang="scss">
:root {
  /* 后台「店铺设置 → 主题色」下发后会被覆盖（见 stores/shop.ts）；
     未配置时回落到统一品牌色 */
  --mall-primary: var(--brand-500, #2f6bff);
}

.mall-boot {
  min-height: 100vh;
  min-height: 100dvh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--surface-sunken, #f5f7fb);
}

.mall-app {
  min-height: 100vh;
  min-height: 100dvh;
  background-color: var(--surface-sunken, #f5f7fb);
  padding-bottom: calc(var(--van-tabbar-height, 54px) + env(safe-area-inset-bottom, 0px));
}
</style>
