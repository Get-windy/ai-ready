import { createRouter, createWebHistory } from 'vue-router'
import type { RouteRecordRaw } from 'vue-router'

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    name: 'Home',
    component: () => import('@/views/home/index.vue'),
    meta: { title: '业务工作台', showTabBar: true }
  },
  {
    path: '/customer',
    name: 'Customer',
    component: () => import('@/views/customer/index.vue'),
    meta: { title: '我的客户', showTabBar: true }
  },
  {
    path: '/customer/:id',
    name: 'CustomerDetail',
    component: () => import('@/views/customer/detail.vue'),
    meta: { title: '客户详情', showTabBar: false }
  },
  {
    path: '/customer/:id/follow-up',
    name: 'CustomerFollowUp',
    component: () => import('@/views/customer/follow-up.vue'),
    meta: { title: '新增跟进', showTabBar: false }
  },
  {
    path: '/visit',
    name: 'Visit',
    component: () => import('@/views/visit/index.vue'),
    meta: { title: '拜访签到', showTabBar: true }
  },
  {
    path: '/opportunity',
    name: 'Opportunity',
    component: () => import('@/views/opportunity/index.vue'),
    meta: { title: '我的商机', showTabBar: false }
  },
  {
    path: '/opportunity/:id',
    name: 'OpportunityDetail',
    component: () => import('@/views/opportunity/detail.vue'),
    meta: { title: '商机详情', showTabBar: false }
  },
  {
    path: '/quotation',
    name: 'Quotation',
    component: () => import('@/views/quotation/index.vue'),
    meta: { title: '我的报价', showTabBar: false }
  },
  {
    path: '/quotation/:id',
    name: 'QuotationDetail',
    component: () => import('@/views/quotation/detail.vue'),
    meta: { title: '报价详情', showTabBar: false }
  },
  {
    path: '/contract',
    name: 'Contract',
    component: () => import('@/views/contract/index.vue'),
    meta: { title: '我的合同', showTabBar: false }
  },
  {
    path: '/order',
    name: 'Order',
    component: () => import('@/views/order/index.vue'),
    meta: { title: '我的订单', showTabBar: true }
  },
  {
    // 必须排在 /order/:id 之前，否则 "create" 会被当成订单 ID
    path: '/order/create',
    name: 'OrderCreate',
    component: () => import('@/views/order/create.vue'),
    meta: { title: '新建销售订单', showTabBar: false }
  },
  {
    path: '/order/:id',
    name: 'OrderDetail',
    component: () => import('@/views/order/detail.vue'),
    meta: { title: '订单详情', showTabBar: false }
  },
  {
    path: '/receipt',
    name: 'Receipt',
    component: () => import('@/views/receipt/index.vue'),
    meta: { title: '回款/收款', showTabBar: false }
  },
  {
    path: '/notification',
    name: 'Notification',
    component: () => import('@/views/notification/index.vue'),
    meta: { title: '消息通知', showTabBar: false }
  },
  {
    path: '/profile',
    name: 'Profile',
    component: () => import('@/views/profile/index.vue'),
    meta: { title: '我的', showTabBar: true }
  },
  {
    path: '/profile/change-password',
    name: 'ChangePassword',
    component: () => import('@/views/profile/change-password.vue'),
    meta: { title: '修改密码', showTabBar: false }
  },
  {
    path: '/login',
    name: 'Login',
    component: () => import('@/views/login/index.vue'),
    meta: { title: '登录', showTabBar: false }
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  // 切换页面回到顶部；浏览器前进/后退时恢复原滚动位置
  scrollBehavior(_to, _from, savedPosition) {
    return savedPosition || { top: 0 }
  }
})

const PUBLIC_ROUTES = new Set(['Login'])

router.beforeEach((to, _from, next) => {
  document.title = (to.meta.title as string) || '企智连业务端'

  const hasToken = !!localStorage.getItem('token')
  if (to.name === 'Login') {
    if (hasToken) next({ path: '/' })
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
