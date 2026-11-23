import { createRouter, createWebHistory } from 'vue-router'
import type { RouteRecordRaw } from 'vue-router'

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    name: 'Home',
    component: () => import('@/views/home/index.vue'),
    meta: { title: '首页', showTabBar: true }
  },
  {
    path: '/approval',
    name: 'Approval',
    component: () => import('@/views/approval/index.vue'),
    meta: { title: '审批中心', showTabBar: true }
  },
  {
    path: '/approval/:id',
    name: 'ApprovalDetail',
    component: () => import('@/views/approval/detail.vue'),
    meta: { title: '审批详情', showTabBar: false }
  },
  {
    path: '/customer',
    name: 'Customer',
    component: () => import('@/views/customer/index.vue'),
    meta: { title: '客户管理', showTabBar: true }
  },
  {
    path: '/customer/:id',
    name: 'CustomerDetail',
    component: () => import('@/views/customer/detail.vue'),
    meta: { title: '客户详情', showTabBar: false }
  },
  {
    path: '/customer/:id/follow-up',
    name: 'FollowUp',
    component: () => import('@/views/customer/follow-up.vue'),
    meta: { title: '跟进记录', showTabBar: false }
  },
  {
    path: '/order',
    name: 'Order',
    component: () => import('@/views/order/index.vue'),
    meta: { title: '订单管理', showTabBar: true }
  },
  {
    path: '/order/:id',
    name: 'OrderDetail',
    component: () => import('@/views/order/detail.vue'),
    meta: { title: '订单详情', showTabBar: false }
  },
  {
    path: '/dashboard',
    name: 'Dashboard',
    component: () => import('@/views/dashboard/index.vue'),
    meta: { title: '数据看板', showTabBar: false }
  },
  {
    path: '/user',
    name: 'User',
    component: () => import('@/views/user/index.vue'),
    meta: { title: '个人中心', showTabBar: true }
  },
  {
    path: '/login',
    name: 'Login',
    component: () => import('@/views/login/index.vue'),
    meta: { title: '登录', showTabBar: false }
  },
  {
    path: '/settings',
    name: 'Settings',
    component: () => import('@/views/settings/index.vue'),
    meta: { title: '设置', showTabBar: false }
  },
  {
    path: '/profile',
    name: 'Profile',
    component: () => import('@/views/profile/index.vue'),
    meta: { title: '个人信息', showTabBar: false }
  },
  // 2026-10-02 T5/D6 摘菜单：以下页面的数据源在后端**没有对应能力**（见 api/index.ts 的
  // notImplemented 标注与 T4 两栏对照单），原先是纯本地假数据 ⇒ 路由与页面一并移除，
  // 不留在交付范围里「装作有」：
  //   /statistics（统计分析，后端无 /api/statistics/**）、/report（报表查看）、
  //   /notification（通知中心）、/scan（扫码）、/expense（报销）、/leave（请假）
  //   /settings/login-history（登录记录）—— 后端**有能力**（`GET /api/system/log/login/recent/{userId}`），
  //     但权限码 `log:login:list` 的 module_code 是 `system`（平台级），只授给 SUPER_ADMIN /
  //     PLATFORM_SUPPORT，**业务租户管理员必然 403**（实测确认）。故不是"接线"能解决的，
  //     属权限归属待定项：摘除页面，待 `log:` 族归属重新裁定后再恢复。
  {
    path: '/notification',
    name: 'Notification',
    component: () => import('@/views/notification/index.vue'),
    meta: { title: '消息通知', showTabBar: false }
  },
  {
    path: '/more',
    name: 'More',
    component: () => import('@/views/more/index.vue'),
    meta: { title: '更多功能', showTabBar: false }
  },
  {
    path: '/profile/change-password',
    name: 'ChangePassword',
    component: () => import('@/views/profile/change-password.vue'),
    meta: { title: '修改密码', showTabBar: false }
  },
  {
    path: '/about',
    name: 'About',
    component: () => import('@/views/about/index.vue'),
    meta: { title: '关于我们', showTabBar: false }
  },
  {
    path: '/privacy',
    name: 'Privacy',
    component: () => import('@/views/about/privacy.vue'),
    meta: { title: '隐私政策', showTabBar: false }
  },
  {
    path: '/agreement',
    name: 'Agreement',
    component: () => import('@/views/about/agreement.vue'),
    meta: { title: '用户协议', showTabBar: false }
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

/** 无需登录即可访问的页面；其余页面默认都要求登录 */
const PUBLIC_ROUTES = new Set(['Login', 'About', 'Privacy', 'Agreement'])

router.beforeEach((to, _from, next) => {
  document.title = to.meta.title as string || '企智连管理端'

  // 无 token 直接进业务页会打出一串 401；这里先拦到登录页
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