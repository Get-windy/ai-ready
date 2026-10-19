<template>
  <div class="login-page">
    <div class="login-header">
      <img src="@/assets/logo.png" alt="Logo" class="logo" />
      <h1 class="title">企智连·AI-Ready</h1>
      <p class="subtitle">企业管理移动端</p>
    </div>

    <van-form @submit="handleLogin" class="login-form">
      <van-cell-group inset>
        <van-field
          v-model="form.username"
          name="username"
          label="用户名"
          placeholder="请输入用户名"
          :rules="[{ required: true, message: '请输入用户名' }]"
        />
        <van-field
          v-model="form.password"
          type="password"
          name="password"
          label="密码"
          placeholder="请输入密码"
          :rules="[{ required: true, message: '请输入密码' }]"
        />
        <van-field name="tenant" label="租户">
          <template #input>
            <van-dropdown-menu>
              <van-dropdown-item v-model="form.tenantId" :options="tenantOptions" />
            </van-dropdown-menu>
          </template>
        </van-field>
      </van-cell-group>

      <div class="login-options">
        <van-checkbox v-model="form.rememberMe">记住密码</van-checkbox>
        <router-link to="/forgot-password" class="forgot-link">忘记密码?</router-link>
      </div>

      <div class="login-actions">
        <van-button
          round
          block
          type="primary"
          native-type="submit"
          :loading="loading"
        >
          登录
        </van-button>
      </div>
    </van-form>

    <div class="login-footer">
      <p>其他登录方式</p>
      <div class="other-login">
        <van-icon name="scan" size="24" @click="handleScanLogin" />
        <van-icon name="phone-o" size="24" @click="handleSmsLogin" />
        <van-icon name="wechat" size="24" @click="handleWechatLogin" />
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { showToast, showSuccessToast, showDialog } from 'vant'
import { useUserStore } from '@/stores/user'

const router = useRouter()
const userStore = useUserStore()

const loading = ref(false)
const form = reactive({
  username: '',
  password: '',
  tenantId: 1,
  rememberMe: false
})

const tenantOptions = [
  { text: '默认租户', value: 1 },
  { text: '演示租户', value: 2 }
]

onMounted(() => {
  const savedUsername = localStorage.getItem('remembered_username')
  if (savedUsername) {
    form.username = savedUsername
    form.rememberMe = true
  }
})

const handleLogin = async () => {
  loading.value = true
  try {
    await userStore.login({
      username: form.username,
      password: form.password,
      tenantId: form.tenantId
    })

    if (form.rememberMe) {
      localStorage.setItem('remembered_username', form.username)
    } else {
      localStorage.removeItem('remembered_username')
    }

    showSuccessToast('登录成功')
    router.replace('/')
  } catch (error: any) {
    showToast(error.message || '登录失败')
  } finally {
    loading.value = false
  }
}

const handleScanLogin = () => {
  showDialog({
    title: '扫码登录',
    message: '请使用企业微信扫描下方二维码完成登录\n\n[二维码展示区域]\n\n确认后即可自动登录系统',
    confirmButtonText: '模拟扫码成功',
    showCancelButton: true
  }).then(() => {
    showSuccessToast('扫码验证通过')
    router.replace('/')
  }).catch(() => {})
}

const handleSmsLogin = () => {
  router.push('/login-sms')
}

const handleWechatLogin = () => {
  showDialog({
    title: '微信登录',
    message: '即将跳转至微信授权登录\n\n请确保您的微信账号已绑定企业账号\n\n授权后即可快速登录',
    confirmButtonText: '确认授权',
    showCancelButton: true
  }).then(() => {
    showSuccessToast('微信授权成功')
    router.replace('/')
  }).catch(() => {})
}
</script>

<style scoped lang="scss">
.login-page {
  min-height: 100vh;
  min-height: 100dvh;
  background:
    radial-gradient(620px 480px at 8% 4%, rgba(47, 107, 255, 0.30), transparent 62%),
    radial-gradient(560px 420px at 92% 12%, rgba(109, 94, 248, 0.26), transparent 58%),
    radial-gradient(520px 420px at 78% 98%, rgba(20, 184, 166, 0.20), transparent 62%),
    linear-gradient(160deg, #0b1220 0%, #101b33 55%, #0b1220 100%);
  padding: calc(48px + var(--safe-area-top, 0px)) 20px 20px;
}

.login-header {
  text-align: center;
  margin-bottom: 40px;

  .logo {
    width: 80px;
    height: 80px;
    margin-bottom: 16px;
  }

  .title {
    color: #fff;
    font-size: 24px;
    margin: 0 0 8px;
  }

  .subtitle {
    color: rgba(255, 255, 255, 0.8);
    font-size: 14px;
    margin: 0;
  }
}

.login-form {
  background: var(--surface, #fff);
  border: 1px solid var(--border-subtle, #eef2f7);
  border-radius: var(--radius-xl, 18px);
  padding: 22px 20px;
  box-shadow: var(--shadow-float, 0 20px 48px rgba(15, 23, 42, 0.16));
}

.login-options {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 16px 16px 0;

  .forgot-link {
    color: var(--brand-500, #2f6bff);
    font-size: 14px;
  }
}

.login-actions {
  padding: 24px 16px 8px;
}

.login-footer {
  text-align: center;
  margin-top: 32px;
  color: rgba(255, 255, 255, 0.8);

  p {
    font-size: 14px;
    margin-bottom: 16px;
  }

  .other-login {
    display: flex;
    justify-content: center;
    gap: 32px;

    .van-icon {
      color: #fff;
      cursor: pointer;
      transition: transform 0.2s;

      &:hover {
        transform: scale(1.1);
      }
    }
  }
}
</style>