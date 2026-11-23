<template>
  <div class="profile-page">
    <div class="header">
      <van-image round width="64" height="64" :src="avatar">
        <template #error>
          <div class="avatar-fallback">{{ initial }}</div>
        </template>
      </van-image>
      <div class="info">
        <p class="name">{{ userStore.user?.nickname || userStore.user?.username || '业务员' }}</p>
        <p class="meta">{{ userStore.user?.department || '—' }}</p>
        <div class="roles">
          <van-tag v-for="r in userStore.user?.roles || []" :key="r" plain type="primary">{{ r }}</van-tag>
        </div>
      </div>
    </div>

    <van-cell-group inset class="group">
      <van-cell title="消息通知" is-link :value="unread ? `${unread} 条未读` : ''" @click="router.push('/notification')" />
      <van-cell title="我的客户" is-link @click="router.push('/customer')" />
      <van-cell title="我的商机" is-link @click="router.push('/opportunity')" />
      <van-cell title="我的报价" is-link @click="router.push('/quotation')" />
      <van-cell title="我的合同" is-link @click="router.push('/contract')" />
      <van-cell title="回款/收款" is-link @click="router.push('/receipt')" />
    </van-cell-group>

    <van-cell-group inset class="group">
      <van-cell title="修改密码" is-link @click="router.push('/profile/change-password')" />
      <van-cell title="账号" :value="userStore.user?.username || '—'" />
      <van-cell title="手机号" :value="userStore.user?.phone || '—'" />
    </van-cell-group>

    <div class="logout">
      <van-button block round type="danger" plain :loading="loggingOut" @click="handleLogout">退出登录</van-button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, onMounted, onActivated } from 'vue'
import { useRouter } from 'vue-router'
import { showConfirmDialog, showToast } from 'vant'
import { useUserStore } from '@/stores/user'
import { api } from '@/api'

const router = useRouter()
const userStore = useUserStore()

const unread = ref(0)
const loggingOut = ref(false)
const avatar = computed(() => userStore.user?.avatar || '')
const initial = computed(() => (userStore.user?.nickname || userStore.user?.username || '业').slice(0, 1))

const loadUnread = async () => {
  try {
    const res: any = await api.notification.unreadCount()
    // 后端 UnreadCountVO 的总未读字段是 total
    const d = res?.data ?? res
    unread.value = Number(d?.total) || 0
  } catch {
    unread.value = 0
  }
}

let firstActivated = true
onMounted(loadUnread)
onActivated(() => {
  if (firstActivated) {
    firstActivated = false
    return
  }
  loadUnread()
})

const handleLogout = async () => {
  try {
    await showConfirmDialog({ title: '退出登录', message: '确定要退出当前账号吗？' })
  } catch {
    return
  }
  loggingOut.value = true
  try {
    await userStore.logout()
    showToast('已退出')
    router.replace('/login')
  } finally {
    loggingOut.value = false
  }
}
</script>

<style scoped lang="scss">
.profile-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 24px;
}

.header {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: calc(24px + var(--safe-area-top, 0px)) 20px 28px;
  background: linear-gradient(150deg, #2f6bff 0%, #4b7dff 50%, #6d5ef8 100%);
  color: #fff;
}

.avatar-fallback {
  width: 64px;
  height: 64px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.25);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 24px;
  color: #fff;
}

.info {
  .name {
    margin: 0;
    font-size: 19px;
    font-weight: 600;
  }

  .meta {
    margin: 4px 0 8px;
    font-size: 13px;
    opacity: 0.85;
  }

  .roles {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }
}

.group {
  margin-top: 14px;
}

.logout {
  padding: 28px 20px 0;
}
</style>
