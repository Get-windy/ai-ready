import { createRouter, createWebHistory } from 'vue-router'
import type { RouteRecordRaw } from 'vue-router'
import { useAuthStore } from '@/stores/auth'

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'PartnerLogin',
    component: () => import('@/views/login/index.vue'),
    meta: { title: '登录', public: true }
  },
  {
    path: '/',
    component: () => import('@/layouts/PartnerLayout.vue'),
    redirect: '/dashboard',
    children: [
      {
        path: 'dashboard',
        name: 'PartnerDashboard',
        component: () => import('@/views/dashboard/index.vue'),
        meta: { title: '工作台' }
      },
      {
        path: 'tenants',
        name: 'PartnerTenants',
        component: () => import('@/views/tenants/index.vue'),
        meta: { title: '我的客户' }
      },
      {
        path: 'commissions',
        name: 'PartnerCommissions',
        component: () => import('@/views/commissions/index.vue'),
        meta: { title: '佣金明细' }
      },
      {
        path: 'settlements',
        name: 'PartnerSettlements',
        component: () => import('@/views/settlements/index.vue'),
        meta: { title: '结算单' }
      },
      {
        path: 'assessments',
        name: 'PartnerAssessments',
        component: () => import('@/views/assessments/index.vue'),
        meta: { title: '考核结果' }
      },
      {
        path: 'materials',
        name: 'PartnerMaterials',
        component: () => import('@/views/materials/index.vue'),
        meta: { title: '推广素材' }
      }
    ]
  },
  { path: '/:pathMatch(.*)*', redirect: '/dashboard' }
]

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes,
  scrollBehavior: () => ({ top: 0 })
})

router.beforeEach((to) => {
  const auth = useAuthStore()
  if (to.meta.public) {
    if (auth.isLoggedIn && to.path === '/login') {
      return { path: '/dashboard' }
    }
    return true
  }
  if (!auth.isLoggedIn) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  return true
})

router.afterEach((to) => {
  document.title = to.meta.title
    ? `${to.meta.title} · 推广伙伴门户`
    : '推广伙伴门户 · 企智连 AI-Ready'
})

export default router
