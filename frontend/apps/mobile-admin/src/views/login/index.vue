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
              v-if="captchaUrl"
              :src="captchaUrl"
              class="captcha-img"
              alt="验证码"
              title="点击刷新验证码"
              @click="fetchCaptcha"
            >
            <span
              v-else
              class="captcha-refresh"
              @click="fetchCaptcha"
            >获取验证码</span>
          </template>
        </van-field>
      </van-cell-group>

      <div class="login-options">
        <van-checkbox v-model="form.rememberMe">记住用户名</van-checkbox>
      </div>

      <p v-if="loginError" class="login-error" role="alert" aria-live="assertive">
        {{ loginError }}
      </p>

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

    <van-action-sheet
      v-model:show="tenantSheetVisible"
      :actions="tenantActions"
      title="选择企业"
      cancel-text="取消"
      @select="onTenantSelect"
    />
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, onMounted, computed } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { showToast, showSuccessToast } from 'vant'
import { useUserStore } from '@/stores/user'
import { api } from '@/api'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()

const loading = ref(false)
const tenantSheetVisible = ref(false)
const tenantActions = computed(() =>
  (userStore.pendingTenants || []).map((t: any) => ({
    name: t.tenantName || t.tenantCode || String(t.id),
    subname: t.tenantCode || '',
    value: String(t.id)
  }))
)
const captchaUrl = ref('')
const captchaKey = ref('')
/** 登录失败的内联提示：Vant toast 读屏不友好，这里额外给一个 aria-live 区域 */
const loginError = ref('')
const form = reactive({
  username: '',
  password: '',
  captcha: '',
  rememberMe: false
})

/** 后端登录强制图形验证码；没有验证码时任何账号都登不进去 */
const fetchCaptcha = async () => {
  try {
    const res: any = await api.auth.getCaptcha()
    const data = res?.data ?? res
    if (data?.img) {
      captchaUrl.value = data.img
      captchaKey.value = data.uuid
    } else {
      captchaUrl.value = ''
      captchaKey.value = ''
    }
  } catch {
    captchaUrl.value = ''
    captchaKey.value = ''
  }
}

onMounted(() => {
  const savedUsername = localStorage.getItem('remembered_username')
  if (savedUsername) {
    form.username = savedUsername
    form.rememberMe = true
  }
  void fetchCaptcha()
})

const handleLogin = async () => {
  loginError.value = ''
  if (!captchaKey.value) {
    loginError.value = '验证码未加载，请点击验证码重试'
    showToast('验证码未加载，请点击验证码重试')
    await fetchCaptcha()
    return
  }
  loading.value = true
  try {
    await userStore.login({
      username: form.username,
      password: form.password,
      captcha: form.captcha,
      captchaKey: captchaKey.value
    })

    if (form.rememberMe) {
      localStorage.setItem('remembered_username', form.username)
    } else {
      localStorage.removeItem('remembered_username')
    }

    showSuccessToast('登录成功')
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/'
    router.replace(redirect)
  } catch (error: any) {
    if (error?.message === 'NEED_SELECT_TENANT') {
      tenantSheetVisible.value = true
      return
    }
    loginError.value = error?.response?.data?.message || error?.message || '登录失败，请检查网络后重试'
    showToast(loginError.value)
    form.captcha = ''
    await fetchCaptcha()
  } finally {
    loading.value = false
  }
}

const onTenantSelect = async (action: any) => {
  tenantSheetVisible.value = false
  try {
    await userStore.selectTenant(String(action.value))
    showSuccessToast('登录成功')
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/'
    router.replace(redirect)
  } catch (e: any) {
    showToast(e?.response?.data?.message || e?.message || '选择企业失败')
  }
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
  background: var(--surface);
  border: 1px solid var(--border-subtle);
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
    color: var(--brand-500);
    font-size: 14px;
  }
}

.login-error {
  margin: 12px 16px 0;
  padding: 10px 12px;
  border-radius: var(--radius-md, 10px);
  background: var(--danger-50);
  color: var(--danger-600);
  font-size: 13px;
  line-height: 1.5;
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
  border-radius: var(--radius-xs);
  object-fit: contain;
  background: var(--surface);
}

.captcha-refresh {
  color: var(--brand-500);
  cursor: pointer;
  font-size: 13px;
}
</style>