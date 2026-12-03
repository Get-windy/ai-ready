<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { Form, Field, Button, Checkbox, showDialog, showLoadingToast, closeToast, showToast } from 'vant'
import { useUserStore } from '@/stores/user'
import { authApi } from '@/api/auth'

const router = useRouter()
const userStore = useUserStore()

/**
 * ⚠️ 2026-09-27 改为**管理端统一账号体系**（`POST /api/auth/login`）。
 * 原先打 `/api/v1/delivery/auth/login` —— 该前缀下后端**没有任何控制器**
 * （全仓仅测试用例里出现过这个字符串）⇒ 司机端登录恒 404、整端进不去。
 * 司机就是租户内的员工，与管理端共用 Sa-Token 会话，不另立账号体系。
 */
const form = ref({
  username: '',
  password: '',
  captcha: '',
  agree: false
})

const loading = ref(false)
/** 登录失败的内联提示：Vant toast 读屏不友好，这里额外给一个 aria-live 区域 */
const loginError = ref('')
const showPassword = ref(false)
const captchaImg = ref('')
const captchaKey = ref('')

/** 取图形验证码（后端登录必校验 captcha + captchaKey，两者成对） */
const refreshCaptcha = async () => {
  try {
    const res: any = await authApi.captcha()
    captchaImg.value = res?.data?.img || ''
    captchaKey.value = res?.data?.uuid || ''
  } catch (e: any) {
    showToast('验证码加载失败：' + (e?.message || '请检查后端服务'))
  }
}

onMounted(refreshCaptcha)

const handleLogin = async () => {
  loginError.value = ''
  if (!form.value.username) {
    showToast('请输入账号')
    return
  }
  if (!form.value.password) {
    showToast('请输入密码')
    return
  }
  if (!form.value.captcha) {
    showToast('请输入验证码')
    return
  }
  if (!form.value.agree) {
    showToast('请同意用户协议')
    return
  }

  loading.value = true
  showLoadingToast({ message: '登录中...', forbidClick: true, duration: 0 })

  try {
    const res: any = await authApi.login({
      username: form.value.username,
      password: form.value.password,
      captcha: form.value.captcha,
      captchaKey: captchaKey.value
    })

    const data = res?.data || {}
    const token = data.token || data.accessToken
    if (!token) throw new Error('登录响应缺少 token')
    userStore.setToken(token)

    // 登录成功后逐层校验 —— 三种失败必须分别说清，否则用户只会看到"登录失败，请检查网络"
    //   ① 模块门：租户未被授予「配送」模块（系统→租户那一层）→ 后端 403「模块未开通：配送（dms）…」
    //   ② 功能权限：账号没有 dms 权限码（租户超管尚未在角色矩阵里配）
    //   ③ 业务档案：账号没绑定 dms_rider
    let rider: any = null
    try {
      const me: any = await authApi.getMyRider()
      rider = me?.data
    } catch (e: any) {
      const msg: string = e?.response?.data?.message || e?.message || ''
      // 后端约定：当前登录人没有关联配送员档案时返回 404 + 明确文案。
      // 这是业务前置条件，不是网络错误，必须单独提示而不是落到「登录失败」。
      if (
        e?.response?.status === 404 ||
        msg.includes('配送员档案') ||
        msg.includes('关联配送员')
      ) {
        userStore.logout()
        showDialog({
          message: '该账号尚未绑定配送员档案。\n请联系管理员在《配送员管理》中绑定后再登录。'
        })
        return
      }
      if (msg.includes('模块未开通')) {
        userStore.logout()
        showDialog({
          message: '贵司尚未开通「配送」模块，司机端暂不可用。\n请平台管理员为该租户开通后重试。'
        })
        return
      }
      if (e?.response?.status === 403 || msg.includes('权限')) {
        userStore.logout()
        showDialog({
          message: '当前账号没有配送相关权限。\n请联系租户管理员在「角色权限」中授予配送权限后重试。'
        })
        return
      }
      throw e
    }
    if (!rider || !rider.id) {
      userStore.logout()
      showDialog({ message: '该账号未绑定配送员档案，请联系管理员在《配送员管理》绑定后重试' })
      return
    }
    userStore.setUser({
      id: rider.id,
      nickname: rider.realName || form.value.username,
      phone: rider.phone || '',
      avatar: rider.avatar || ''
    } as any)

    router.replace('/order')
  } catch (err: any) {
    loginError.value = err?.response?.data?.message || err?.message || '登录失败，请检查网络连接'
    showToast(loginError.value)
    refreshCaptcha()
  } finally {
    loading.value = false
    closeToast()
  }
}
</script>

<template>
  <div class="login-page">
    <div class="login-header">
      <!-- ⚠️ 2026-09-27：原 logo 指向第三方图片生成服务（trae-api-cn.mchost.guru）——
           既是运行时外部依赖，也会把中文 prompt 外发，属原型期残留。改为纯 CSS 标识。 -->
      <div class="logo logo-text">配</div>
      <div class="title">企智连配送</div>
      <div class="subtitle">配送员登录</div>
    </div>
    
    <div class="login-form">
      <Form @submit="handleLogin">
        <Field
          v-model="form.username"
          label="账号"
          placeholder="请输入登录账号"
          :rules="[{ required: true, message: '请输入账号' }]"
        />

        <Field
          v-model="form.password"
          label="密码"
          placeholder="请输入密码"
          :type="showPassword ? 'text' : 'password'"
          :right-icon="showPassword ? 'eye-o' : 'closed-eye'"
          @click-right-icon="showPassword = !showPassword"
          :rules="[{ required: true, message: '请输入密码' }]"
        />
        
        <Field
          v-model="form.captcha"
          label="验证码"
          placeholder="请输入右侧验证码"
          :rules="[{ required: true, message: '请输入验证码' }]"
        >
          <template #button>
            <img
              v-if="captchaImg"
              :src="captchaImg"
              class="captcha-img"
              alt="验证码"
              @click="refreshCaptcha"
            />
            <span v-else class="captcha-img captcha-reload" @click="refreshCaptcha">点击获取</span>
          </template>
        </Field>

        <div class="form-actions">
          <Checkbox v-model="form.agree" shape="square">
            我已同意
            <span class="link">用户协议</span>
          </Checkbox>
        </div>
        
        <p v-if="loginError" class="login-error" role="alert" aria-live="assertive">
          {{ loginError }}
        </p>

        <div class="submit-section">
          <Button 
            block 
            type="primary" 
            native-type="submit"
            :loading="loading"
          >
            登录
          </Button>
        </div>
      </Form>
      
      <!-- 2026-09-27：移除「微信登录」占位块 —— 无后端支撑的假入口，
           且其图标同样指向第三方图片生成服务。 -->
    </div>
    
    <div class="login-footer">
      <div class="footer-text">如有问题请联系管理员</div>
      <div class="footer-phone">客服电话: 400-888-8888</div>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.login-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface);
  padding: 40px 20px;
}

.login-header {
  text-align: center;
  margin-bottom: 40px;
  
  .logo {
    width: 80px;
    height: 80px;
    margin: 0 auto 16px;
    border-radius: var(--radius-xl);
    overflow: hidden;

    img {
      width: 100%;
      height: 100%;
      object-fit: cover;
    }

    /* 2026-09-27：纯 CSS 标识，替代此前指向第三方图片生成服务的外链 logo */
    &.logo-text {
      display: flex;
      align-items: center;
      justify-content: center;
      background: var(--brand-gradient);
      color: #fff;
      font-size: 40px;
      font-weight: 600;
    }
  }
  
  .title {
    font-size: 24px;
    font-weight: 600;
    color: var(--text-1);
  }
  
  .subtitle {
    font-size: 14px;
    color: var(--text-3);
    margin-top: 8px;
  }
}

.login-form {
  .form-actions {
    padding: 16px;
    
    .link {
      color: var(--brand-500);
    }
  }
  
  .submit-section {
    margin: 16px;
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

.other-login {
  display: flex;
  justify-content: center;
  margin-top: 20px;
  
  .login-item {
    display: flex;
    flex-direction: column;
    align-items: center;
    
    img {
      width: 40px;
      height: 40px;
      border-radius: var(--radius-control);
    }
    
    span {
      margin-top: 8px;
      font-size: 12px;
      color: var(--text-3);
    }
  }
}

.login-footer {
  text-align: center;
  margin-top: 40px;
  
  .footer-text {
    font-size: 12px;
    color: var(--text-3);
  }
  
  .footer-phone {
    font-size: 14px;
    color: var(--brand-500);
    margin-top: 8px;
  }
}

/* 图形验证码（Field 的 #button 插槽内） */
.captcha-img {
  width: 96px;
  height: 36px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-xs);
  object-fit: cover;
  cursor: pointer;
}

.captcha-reload {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  color: var(--text-3);
  background: var(--surface-sunken);
  cursor: pointer;
}
</style>