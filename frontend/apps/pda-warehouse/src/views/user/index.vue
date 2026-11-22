<script setup lang="ts">
import { useRouter } from 'vue-router'
import { NavBar, Cell, CellGroup, Button, Dialog } from 'vant'
import { useUserStore } from '@/stores/user'
import { api } from '@/api'

const router = useRouter()
const userStore = useUserStore()

/** 只保留有真实落地页的入口；/user/history、/user/statistics、/user/settings 均未注册，已移除 */
const menuItems = [
  { icon: 'apps-o', title: '库存查询', path: '/inventory' },
  { icon: 'label-o', title: '批次管理', path: '/batch' },
  { icon: 'question-o', title: '帮助中心' }
]

const handleLogout = () => {
  Dialog.confirm({
    title: '提示',
    message: '确定要退出登录吗？'
  }).then(async () => {
    try {
      // 通知后端注销会话；失败也要清掉本地 token
      await api.auth.logout()
    } catch (err) {
      console.warn('[退出登录] 后端注销失败，仍清除本地会话', err)
    }
    userStore.logout()
    router.replace('/login')
  }).catch(() => {})
}

const handleMenuClick = (item: { path?: string }) => {
  if (item.path) {
    router.push(item.path)
  } else {
    Dialog.alert({
      title: '帮助中心',
      message: '如有疑问，请联系仓库管理员\n\n联系电话：400-888-0001\n工作时间：周一至周五 9:00-18:00',
      confirmButtonText: '我知道了'
    })
  }
}
</script>

<template>
  <div class="user-page">
    <NavBar title="个人中心" />

    <div class="user-header">
      <div v-if="userStore.isLoggedIn" class="user-info">
        <div class="avatar">{{ userStore.user?.nickname?.charAt(0) || 'W' }}</div>
        <div class="user-detail">
          <div class="user-name">{{ userStore.user?.nickname || '仓库员' }}</div>
          <div class="user-level" v-if="userStore.user?.phone">
            <span class="level-tag">{{ userStore.user.phone }}</span>
          </div>
        </div>
      </div>

      <div v-else class="login-prompt">
        <div class="avatar">W</div>
        <div class="prompt-text">
          <div class="prompt-title">登录/注册</div>
          <div class="prompt-desc">登录后查看作业数据</div>
        </div>
        <Button
          type="primary"
          size="small"
          @click="router.push('/login')"
        >
          立即登录
        </Button>
      </div>
    </div>

    <CellGroup inset class="menu-group">
      <Cell
        v-for="item in menuItems"
        :key="item.title"
        :icon="item.icon"
        :title="item.title"
        is-link
        @click="handleMenuClick(item)"
      />
    </CellGroup>

    <div v-if="userStore.isLoggedIn" class="logout-section">
      <Button
        block
        type="danger"
        plain
        @click="handleLogout"
      >
        退出登录
      </Button>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.user-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
  padding-bottom: 60px;
}

.user-header {
  padding: 20px 16px;
  background: linear-gradient(135deg, var(--success-500, #16a34a), #39b54a);
  color: #fff;

  .user-info {
    display: flex;
    align-items: center;

    .user-detail {
      flex: 1;
      margin-left: 16px;

      .user-name {
        font-size: 18px;
        font-weight: 600;
      }

      .user-level {
        margin-top: 4px;

        .level-tag {
          font-size: 12px;
          padding: 2px 8px;
          background: rgba(255, 255, 255, 0.2);
          border-radius: 4px;
        }
      }
    }
  }

  .login-prompt {
    display: flex;
    align-items: center;

    .prompt-text {
      flex: 1;
      margin-left: 16px;

      .prompt-title {
        font-size: 18px;
        font-weight: 600;
      }

      .prompt-desc {
        font-size: 14px;
        margin-top: 4px;
        opacity: 0.8;
      }
    }
  }
}

.avatar {
  width: 60px;
  height: 60px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.2);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 24px;
  font-weight: 600;
  color: #fff;
  flex-shrink: 0;
}

.stats-card {
  margin: -20px 16px 16px;
  padding: 16px;
  background: var(--surface, #fff);
  border-radius: 8px;

  .stats-header {
    font-size: 14px;
    color: var(--text-3, #64748b);
    margin-bottom: 12px;
  }

  .stats-row {
    display: flex;
    justify-content: space-around;

    .stat-item {
      text-align: center;

      .stat-value {
        font-size: 24px;
        font-weight: 600;
        color: var(--text-1, #0f172a);

        &.success {
          color: var(--success-500, #16a34a);
        }
      }

      .stat-label {
        font-size: 12px;
        color: var(--text-3, #64748b);
        margin-top: 4px;
      }
    }
  }

  .stats-divider {
    height: 1px;
    background: #eee;
    margin: 16px 0;
  }
}

.menu-group {
  margin: 16px;
}

.logout-section {
  margin: 16px;
}

.edit-form {
  padding: 16px 0;
}
</style>
