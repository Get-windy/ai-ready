<template>
  <a-layout class="shell">
    <a-layout-sider class="sider" :width="236" :trigger="null" collapsible>
      <div class="brand">
        <div class="brand-mark">AI</div>
        <div class="brand-text">
          <div class="brand-name">企智连 · 伙伴</div>
          <div class="brand-sub">Partner Portal</div>
        </div>
      </div>

      <nav class="nav">
        <router-link
          v-for="item in menus"
          :key="item.path"
          :to="item.path"
          class="nav-item"
          :class="{ active: route.path === item.path }"
        >
          <component :is="item.icon" class="nav-icon" />
          <span>{{ item.label }}</span>
        </router-link>
      </nav>

      <div class="sider-foot">
        <div class="level-card">
          <div class="level-label">伙伴等级</div>
          <div class="level-value">{{ auth.profile?.partnerLevel || 'B' }} 级</div>
          <div class="level-hint">
            {{ contractText }}
          </div>
        </div>
      </div>
    </a-layout-sider>

    <a-layout>
      <a-layout-header class="header">
        <div>
          <div class="header-title">{{ route.meta.title || '工作台' }}</div>
          <div class="header-sub">{{ greeting }}，{{ auth.displayName }}</div>
        </div>
        <a-space :size="14">
          <a-tag color="purple">{{ auth.partnerName }}</a-tag>
          <a-dropdown>
            <a class="user-entry" @click.prevent>
              <a-avatar :size="30" class="avatar">{{ avatarText }}</a-avatar>
              <span class="user-name">{{ auth.displayName }}</span>
              <DownOutlined class="down" />
            </a>
            <template #overlay>
              <a-menu>
                <a-menu-item disabled>{{ roleText }}</a-menu-item>
                <a-menu-divider />
                <a-menu-item key="logout" @click="handleLogout">退出登录</a-menu-item>
              </a-menu>
            </template>
          </a-dropdown>
        </a-space>
      </a-layout-header>

      <a-layout-content class="content">
        <router-view />
      </a-layout-content>
    </a-layout>
  </a-layout>
</template>

<script setup lang="ts">
import { computed, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  AppstoreOutlined,
  DownOutlined,
  GiftOutlined,
  LineChartOutlined,
  RiseOutlined,
  TeamOutlined,
  WalletOutlined
} from '@ant-design/icons-vue'
import dayjs from 'dayjs'
import { useAuthStore } from '@/stores/auth'

defineOptions({ name: 'PartnerLayout' })

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const menus = [
  { path: '/dashboard', label: '工作台', icon: AppstoreOutlined },
  { path: '/tenants', label: '我的客户', icon: TeamOutlined },
  { path: '/commissions', label: '佣金明细', icon: WalletOutlined },
  { path: '/settlements', label: '结算单', icon: RiseOutlined },
  { path: '/assessments', label: '考核结果', icon: LineChartOutlined },
  { path: '/materials', label: '推广素材', icon: GiftOutlined }
]

const avatarText = computed(() => (auth.displayName || 'P').slice(0, 1).toUpperCase())

const greeting = computed(() => {
  const h = dayjs().hour()
  if (h < 6) return '夜深了'
  if (h < 12) return '早上好'
  if (h < 14) return '中午好'
  if (h < 18) return '下午好'
  return '晚上好'
})

const roleText = computed(() => {
  const map: Record<string, string> = { OWNER: '伙伴负责人', FINANCE: '伙伴财务', SALES: '伙伴业务员' }
  return map[auth.profile?.roleCode || ''] || '伙伴成员'
})

const contractText = computed(() => {
  const end = auth.profile?.contractEnd
  if (!end) return '合同长期有效'
  const days = dayjs(end).diff(dayjs(), 'day')
  if (days < 0) return '合同已到期，请联系平台'
  return `合同剩余 ${days} 天`
})

async function handleLogout() {
  await auth.logout()
  router.replace('/login')
}

onMounted(() => {
  // 刷新页面后补一次最新档案（合同到期、角色等），失败不打断浏览
  auth.refreshProfile().catch(() => {})
})
</script>

<style scoped>
.shell {
  min-height: 100vh;
}

.sider {
  background: linear-gradient(180deg, #1e1b4b 0%, #312e81 55%, #1e3a8a 100%);
  display: flex;
  flex-direction: column;
}

.brand {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 22px 20px 18px;
  color: #fff;
}

.brand-mark {
  width: 38px;
  height: 38px;
  border-radius: 12px;
  background: linear-gradient(135deg, #818cf8, #22d3ee);
  display: flex;
  align-items: center;
  justify-content: center;
  font-weight: 800;
  letter-spacing: 0.5px;
  color: #0f172a;
}

.brand-name {
  font-size: 15px;
  font-weight: 700;
  letter-spacing: 0.02em;
}

.brand-sub {
  font-size: 11px;
  color: rgba(226, 232, 240, 0.66);
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.nav {
  padding: 10px 12px;
  flex: 1;
}

.nav-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 11px 14px;
  margin-bottom: 6px;
  border-radius: 10px;
  color: rgba(226, 232, 240, 0.78);
  font-size: 14px;
  text-decoration: none;
  transition: all 0.18s ease;
}

.nav-item:hover {
  color: #fff;
  background: rgba(255, 255, 255, 0.08);
}

.nav-item.active {
  color: #fff;
  background: rgba(255, 255, 255, 0.16);
  box-shadow: inset 0 0 0 1px rgba(255, 255, 255, 0.12);
}

.nav-icon {
  font-size: 16px;
}

.sider-foot {
  padding: 16px;
}

.level-card {
  border-radius: 14px;
  padding: 14px 16px;
  background: rgba(255, 255, 255, 0.08);
  border: 1px solid rgba(255, 255, 255, 0.12);
  color: #fff;
}

.level-label {
  font-size: 11px;
  color: rgba(226, 232, 240, 0.66);
}

.level-value {
  font-size: 20px;
  font-weight: 700;
  margin: 4px 0 6px;
}

.level-hint {
  font-size: 11px;
  color: rgba(226, 232, 240, 0.66);
  line-height: 1.5;
}

.header {
  background: #fff;
  border-bottom: 1px solid var(--border);
  padding: 0 26px;
  height: 66px;
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.header-title {
  font-size: 17px;
  font-weight: 700;
}

.header-sub {
  font-size: 12px;
  color: var(--text-3);
  margin-top: 2px;
}

.user-entry {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  color: var(--text-1);
}

.avatar {
  background: linear-gradient(135deg, #6366f1, #8b5cf6);
}

.user-name {
  font-size: 13px;
  font-weight: 500;
}

.down {
  font-size: 10px;
  color: var(--text-3);
}

.content {
  background: var(--bg-page);
  min-height: calc(100vh - 66px);
}
</style>
