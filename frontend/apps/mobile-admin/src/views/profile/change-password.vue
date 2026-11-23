<template>
  <div class="page">
    <van-nav-bar title="修改密码" left-arrow @click-left="$router.back()" />
    <van-form @submit="onSubmit">
      <van-cell-group inset>
        <van-field v-model="form.oldPassword" type="password" label="原密码" placeholder="请输入原密码" required />
        <van-field v-model="form.newPassword" type="password" label="新密码" placeholder="不少于 6 位" required />
        <van-field v-model="form.confirmPassword" type="password" label="确认密码" placeholder="再次输入新密码" required />
      </van-cell-group>
      <div class="actions">
        <van-button round block type="primary" native-type="submit" :loading="loading">确认修改</van-button>
      </div>
    </van-form>
  </div>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { showToast, showSuccessToast } from 'vant'
import { api } from '@/api'
import { useUserStore } from '@/stores/user'

const router = useRouter()
const userStore = useUserStore()
const loading = ref(false)
const form = reactive({ oldPassword: '', newPassword: '', confirmPassword: '' })

const onSubmit = async () => {
  if (!form.oldPassword) { showToast('请输入原密码'); return }
  if (form.newPassword.length < 6) { showToast('新密码不少于 6 位'); return }
  if (form.newPassword !== form.confirmPassword) { showToast('两次密码不一致'); return }
  loading.value = true
  try {
    await api.user.changePassword({
      oldPassword: form.oldPassword,
      newPassword: form.newPassword,
      confirmPassword: form.confirmPassword
    })
    showSuccessToast('密码已修改，请重新登录')
    await userStore.logout()
    router.replace('/login')
  } catch (e: any) {
    showToast(e?.response?.data?.message || e?.message || '修改失败')
  } finally {
    loading.value = false
  }
}
</script>

<style scoped lang="scss">
.page { min-height: 100vh; /* 100dvh 跟随真实视口，避免底部按钮被地址栏顶出屏幕 */ min-height: 100dvh; background: var(--surface-sunken); }
.actions { padding: 24px 16px; }
</style>
