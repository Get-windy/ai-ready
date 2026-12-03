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
            autocomplete="username"
            :rules="[{ required: true, message: '请输入用户名' }]"
          />
          <van-field
            v-model="form.password"
            type="password"
            name="password"
            label="密码"
            placeholder="请输入密码"
            autocomplete="current-password"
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
              <!-- 验证码区域整体作为按钮：热区至少 44px 高，键盘/读屏也能操作 -->
              <button
                type="button"
                class="captcha-trigger"
                :aria-label="captchaImg ? '刷新验证码' : '获取验证码'"
                @click="fetchCaptcha"
              >
                <img
                  v-if="captchaImg"
                  :src="captchaImg"
                  class="captcha-img"
                  alt="图形验证码"
                >
                <span v-else class="captcha-refresh">获取验证码</span>
              </button>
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

      <!-- 登录失败提示：role="alert" 让读屏在失败时立即播报 -->
      <p v-if="loginError" class="login-error" role="alert" aria-live="assertive">
        {{ loginError }}
      </p>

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
/** 登录失败原因单独展示：toast 会消失，读屏用户读不到（模板里配 role="alert"） */
const loginError = ref('')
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
    loginError.value = e?.response?.data?.message || e?.message || '登录失败'
    showToast(loginError.value)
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
    border-radius: var(--radius-xl);
    display: flex;
    align-items: center;
    justify-content: center;
    background: var(--brand-gradient);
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
  background: var(--surface);
  border-radius: var(--radius-xl);
  padding: 20px 16px;
  box-shadow: 0 20px 48px rgba(15, 23, 42, 0.18);

  .options {
    padding: 16px 16px 0;
  }

  .actions {
    padding: 22px 12px 8px;
  }

  .login-error {
    margin: 12px 0 0;
    padding: 8px 12px;
    border-radius: var(--radius-control);
    background: var(--danger-50);
    color: var(--danger-600);
    font-size: 13px;
    line-height: 1.5;
    text-align: center;
  }

  .tip {
    margin: 12px 0 0;
    text-align: center;
    font-size: 12px;
    color: var(--text-3);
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

/* 验证码触发区：44px 高触控热区 + 去掉按钮默认样式，保留可点即刷新的语义 */
.captcha-trigger {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 96px;
  min-height: 44px;
  padding: 0 4px;
  border: none;
  background: none;
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;

  &:focus-visible {
    outline: 2px solid var(--brand-500);
    outline-offset: 2px;
    border-radius: var(--radius-sm, 6px);
  }
}

.captcha-img {
  width: 82px;
  height: 32px;
  border-radius: var(--radius-xs);
  object-fit: contain;
  background: var(--surface);
}

.captcha-refresh {
  color: var(--brand-500);
  font-size: 14px;
}
</style>
