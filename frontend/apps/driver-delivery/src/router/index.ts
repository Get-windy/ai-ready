import { createRouter, createWebHistory } from 'vue-router'
import type { RouteRecordRaw } from 'vue-router'

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    redirect: '/order'
  },
  {
    path: '/order',
    name: 'Order',
    component: () => import('@/views/order/index.vue'),
    meta: { title: '待配送订单', showTabBar: true }
  },
  {
    path: '/order/:id',
    name: 'OrderDetail',
    component: () => import('@/views/order/detail.vue'),
    meta: { title: '订单详情', showTabBar: false }
  },
  {
    path: '/delivery',
    name: 'Delivery',
    component: () => import('@/views/delivery/index.vue'),
    meta: { title: '配送任务', showTabBar: true }
  },
  {
    path: '/delivery/:id',
    name: 'DeliveryDetail',
    component: () => import('@/views/delivery/detail.vue'),
    meta: { title: '配送详情', showTabBar: false }
  },
  {
    path: '/delivery/:id/sign',
    name: 'Sign',
    component: () => import('@/views/delivery/sign.vue'),
    meta: { title: '签收', showTabBar: false }
  },
  {
    path: '/delivery/:id/collect',
    name: 'Collect',
    component: () => import('@/views/delivery/collect.vue'),
    meta: { title: '收款', showTabBar: false }
  },
  {
    path: '/map',
    name: 'Map',
    component: () => import('@/views/map/index.vue'),
    meta: { title: '配送地图', showTabBar: true }
  },
  {
    path: '/route',
    name: 'Route',
    component: () => import('@/views/route/index.vue'),
    meta: { title: '路线优化', showTabBar: false }
  },
  {
    path: '/my-route',
    name: 'MyRoute',
    component: () => import('@/views/route/my-route.vue'),
    meta: { title: '我的配送路线', showTabBar: true }
  },
  {
    path: '/navigation',
    name: 'NavigationNew',
    component: () => import('@/views/map/navigation.vue'),
    meta: { title: '导航', showTabBar: false }
  },
  {
    // 2026-09-19：原 `/sign` 是第二套签收页（签收类型硬编码为正常签收、照片走 electron 桥在 Web 下静默失效）。
    // 统一到 /delivery/:id/sign 的四要素签收页，这里只保留旧入口的重定向。
    path: '/sign',
    name: 'SignNew',
    redirect: to => (to.query.orderId
      ? { path: `/delivery/${to.query.orderId}/sign` }
      : { path: '/delivery' })
  },
  {
    path: '/map/navigation/:id',
    name: 'Navigation',
    component: () => import('@/views/map/navigation.vue'),
    meta: { title: '导航', showTabBar: false }
  },
  {
    path: '/user',
    name: 'User',
    component: () => import('@/views/user/index.vue'),
    meta: { title: '个人中心', showTabBar: true }
  },
  {
    path: '/user/history',
    name: 'History',
    component: () => import('@/views/user/history.vue'),
    meta: { title: '配送历史', showTabBar: false }
  },
  {
    path: '/user/statistics',
    name: 'Statistics',
    component: () => import('@/views/user/statistics.vue'),
    meta: { title: '配送统计', showTabBar: false }
  },
  {
    path: '/login',
    name: 'Login',
    component: () => import('@/views/login/index.vue'),
    meta: { title: '登录', showTabBar: false }
  },
  {
    path: '/inspection',
    name: 'Inspection',
    component: () => import('@/views/inspection/index.vue'),
    meta: { title: '出车验车', showTabBar: false }
  },
  {
    path: '/binding',
    name: 'Binding',
    component: () => import('@/views/binding/index.vue'),
    meta: { title: '车辆绑定', showTabBar: false }
  },
  {

    path: '/energy',

    name: 'Energy',

    component: () => import('@/views/energy/index.vue'),

    meta: { requiresAuth: true, showTabBar: false }

  },

  {
    path: '/handover',
    name: 'Handover',
    component: () => import('@/views/handover/index.vue'),
    meta: { title: '交车', showTabBar: false }
  },
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  // 切换页面回到顶部；浏览器前进/后退时恢复原滚动位置
  scrollBehavior(_to, _from, savedPosition) {
    return savedPosition || { top: 0 }
  }
})

/** 无需登录即可访问的页面；其余页面一律要求登录（与管理端同一口径） */
const PUBLIC_ROUTES = new Set(['Login'])

router.beforeEach((to, _from, next) => {
  document.title = (to.meta.title as string) || '企智连配送'

  const hasToken = !!localStorage.getItem('token')
  if (to.name === 'Login') {
    if (hasToken) next({ path: '/order' })
    else next()
    return
  }
  if (!PUBLIC_ROUTES.has(String(to.name)) && !hasToken) {
    next({ path: '/login', query: { redirect: to.fullPath } })
    return
  }
  next()
})

export default router