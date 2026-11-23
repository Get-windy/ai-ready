<template>
  <div class="page">
    <van-nav-bar title="修改密码" left-arrow @click-left="router.back()" />

    <van-form class="form" @submit="handleSubmit">
      <van-cell-group inset>
        <van-field
          v-model="form.oldPassword"
          type="password"
          label="原密码"
          placeholder="请输入原密码"
          :rules="[{ required: true, message: '请输入原密码' }]"
        />
        <van-field
          v-model="form.newPassword"
          type="password"
          label="新密码"
          placeholder="不少于 6 位"
          :rules="[{ required: true, message: '请输入新密码' }, { pattern: /^.{6,}$/, message: '密码不少于 6 位' }]"
        />
        <van-field
          v-model="form.confirmPassword"
          type="password"
          label="确认密码"
          placeholder="请再次输入新密码"
          :rules="[{ required: true, message: '请确认新密码' }]"
        />
      </van-cell-group>

      <div class="actions">
        <van-button round block type="primary" native-type="submit" :loading="loading">保存</van-button>
      </div>
    </van-form>
  </div>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { showSuccessToast, showToast } from 'vant'
import { api } from '@/api'
import { useUserStore } from '@/stores/user'

const router = useRouter()
const userStore = useUserStore()
const loading = ref(false)
const form = reactive({
  oldPassword: '',
  newPassword: '',
  confirmPassword: ''
})

const handleSubmit = async () => {
  if (form.newPassword !== form.confirmPassword) {
    showToast('两次输入的新密码不一致')
    return
  }
  loading.value = true
  try {
    await api.user.changePassword({ ...form })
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
.page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
}

.form {
  padding-top: 16px;
}

.actions {
  padding: 28px 20px;
}
</style>
