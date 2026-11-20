<template>
  <div class="login-page">
    <div class="login-header">
      <div class="logo">
        <van-icon name="logistics" size="36" color="#fff" />
      </div>
      <h1>企智连仓库作业</h1>
      <p>使用企业分配的后台账号登录</p>
    </div>

    <div class="login-form">
      <van-form @submit="handleLogin">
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
          <van-field
            v-model="form.captcha"
            name="captcha"
            label="验证码"
            placeholder="请输入 4 位验证码"
            maxlength="4"
            :rules="[{ required: true, message: '请输入验证码' }]"
          >
            <template #extra>
              <img
                v-if="captchaImg"
                :src="captchaImg"
                class="captcha-img"
                alt="验证码"
                title="点击刷新"
                @click="fetchCaptcha"
              >
              <span v-else class="captcha-refresh" @click="fetchCaptcha">获取验证码</span>
            </template>
          </van-field>
        </van-cell-group>

        <div class="options">
          <van-checkbox v-model="form.rememberMe">记住用户名</van-checkbox>
        </div>

        <div class="actions">
          <van-button block round type="primary" native-type="submit" :loading="loading">
            登录
          </van-button>
        </div>
      </van-form>

      <p class="tip">账号与 PC 管理端一致；权限不足请联系租户管理员</p>
    </div>
  </div>
</template>

<script setup lang="ts">
import { reactive, ref, onMounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { showToast, showSuccessToast } from 'vant'
import { api } from '@/api'
import { useUserStore } from '@/stores/user'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()

const loading = ref(false)
const captchaImg = ref('')
const captchaKey = ref('')
const form = reactive({
  username: '',
  password: '',
  captcha: '',
  rememberMe: false
})

const fetchCaptcha = async () => {
  try {
    const res: any = await api.auth.getCaptcha()
    const data = res?.data ?? res
    captchaImg.value = data?.img || ''
    captchaKey.value = data?.uuid || ''
  } catch {
    captchaImg.value = ''
    captchaKey.value = ''
  }
}

onMounted(() => {
  const saved = localStorage.getItem('remembered_username')
  if (saved) {
    form.username = saved
    form.rememberMe = true
  }
  void fetchCaptcha()
})

const handleLogin = async () => {
  if (!captchaKey.value) {
    showToast('验证码未加载，请点击验证码重试')
    await fetchCaptcha()
    return
  }
  loading.value = true
  try {
    const res: any = await api.auth.login({
      username: form.username,
      password: form.password,
      captcha: form.captcha,
      captchaKey: captchaKey.value
    })
    // 请求拦截器已解包 Result<T>，这里的 res 就是登录载荷
    const data = res ?? {}
    if (data.needSelectTenant) {
      throw new Error('该账号可访问多个企业，请在 PC 端选择企业后登录')
    }
    if (!data.token) {
      throw new Error(res?.message || '登录失败')
    }

    userStore.setUser({
      id: Number(data.userId || 0),
      phone: '',
      nickname: form.username,
      avatar: '',
      token: data.token
    })

    if (form.rememberMe) localStorage.setItem('remembered_username', form.username)
    else localStorage.removeItem('remembered_username')

    showSuccessToast('登录成功')
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/task'
    router.replace(redirect)
  } catch (e: any) {
    showToast(e?.response?.data?.message || e?.message || '登录失败')
    form.captcha = ''
    await fetchCaptcha()
  } finally {
    loading.value = false
  }
}
</script>

<style scoped lang="scss">
.login-page {
  min-height: 100vh;
  min-height: 100dvh;
  background:
    radial-gradient(560px 440px at 10% 4%, rgba(47, 107, 255, 0.30), transparent 62%),
    radial-gradient(500px 400px at 92% 16%, rgba(109, 94, 248, 0.24), transparent 58%),
    linear-gradient(160deg, #0b1220 0%, #101b33 58%, #0b1220 100%);
  padding: calc(52px + var(--safe-area-top, 0px)) 20px 24px;
}

.login-header {
  text-align: center;
  color: #fff;
  margin-bottom: 30px;

  .logo {
    width: 72px;
    height: 72px;
    margin: 0 auto 14px;
    border-radius: 18px;
    display: flex;
    align-items: center;
    justify-content: center;
    background: linear-gradient(150deg, #2f6bff, #6d5ef8);
    box-shadow: 0 10px 24px rgba(47, 107, 255, 0.35);
  }

  h1 {
    margin: 0;
    font-size: 22px;
  }

  p {
    margin: 8px 0 0;
    font-size: 13px;
    opacity: 0.8;
  }
}

.login-form {
  background: #fff;
  border-radius: 18px;
  padding: 20px 16px;
  box-shadow: 0 20px 48px rgba(15, 23, 42, 0.18);

  .options {
    padding: 16px 16px 0;
  }

  .actions {
    padding: 22px 12px 8px;
  }

  .tip {
    margin: 12px 0 0;
    text-align: center;
    font-size: 12px;
    color: #64748b;
  }
}

:deep(.van-field__body) {
  align-items: center;
}

:deep(.van-field__extra) {
  flex-shrink: 0;
  padding-left: 8px;
}

:deep(.van-field__control) {
  min-width: 0;
}

.captcha-img {
  width: 82px;
  height: 30px;
  cursor: pointer;
  border-radius: 4px;
  object-fit: contain;
  background: #fff;
}

.captcha-refresh {
  color: var(--brand-500, #2f6bff);
  cursor: pointer;
  font-size: 13px;
}
</style>
