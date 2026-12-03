<template>
  <ErrorBoundary>
    <div class="login-container">
      <div
        class="login-background"
        aria-hidden="true"
      >
        <div class="background-shapes">
          <div class="shape shape-1" />
          <div class="shape shape-2" />
          <div class="shape shape-3" />
        </div>
      </div>

      <div class="login-wrapper">
        <div class="login-box">
          <div class="login-header">
            <div class="logo">
              <div
                class="logo-icon"
                aria-hidden="true"
              >
                <span class="logo-initials">AR</span>
              </div>
              <h1>企智连·AI-Ready</h1>
            </div>
            <p role="doc-subtitle">
              企业智能管理系统
            </p>
          </div>
        
          <!--
            登录方式切换：**账号密码是主入口（首次默认）**，其余方式用户自选，
            且**记住上次选择**（localStorage，见 readPreferredLoginTab）。
            用户口径（2026-10-17）：「记住用户上次的登录方式作为优先登录方式，不硬编码，
            登录页可以选手机登录、邮箱登录和第三方登录，还是账号密码登录，默认开始都是账号密码」。
            第三方入口由后端按平台配置下发（未配置就不渲染 tab，见 socialProviders），
            不要在前端硬编码按钮。
          -->
          <div class="login-tabs">
            <button
              type="button"
              class="login-tab"
              :class="{ 'is-active': loginTab === 'password' }"
              @click="switchTab('password')"
            >
              账号密码
            </button>
            <button
              type="button"
              class="login-tab"
              :class="{ 'is-active': loginTab === 'email' }"
              @click="switchTab('email')"
            >
              邮箱登录
            </button>
            <button
              type="button"
              class="login-tab"
              :class="{ 'is-active': loginTab === 'sms' }"
              @click="switchTab('sms')"
            >
              手机号登录
            </button>
            <button
              v-if="socialProviders.length"
              type="button"
              class="login-tab"
              :class="{ 'is-active': loginTab === 'social' }"
              @click="switchTab('social')"
            >
              第三方登录
            </button>
          </div>

          <a-form
            v-show="loginTab === 'password' || loginTab === 'email'"
            ref="formRef"
            :model="formState"
            :rules="rules"
            layout="vertical"
            role="form"
            :aria-label="t('login.title')"
            @finish="handleSubmit"
          >
            <a-form-item
              id="form-item-username"
              name="username"
            >
              <a-input
                v-model:value="formState.username"
                size="large"
                :placeholder="loginTab === 'email' ? '请输入邮箱' : '请输入用户名'"
                aria-required="true"
                :aria-describedby="formState.username ? '' : 'form-item-username-error'"
                @keyup.enter="focusNextInput('password')"
              >
                <template #prefix>
                  <MailOutlined
                    v-if="loginTab === 'email'"
                    aria-hidden="true"
                  />
                  <UserOutlined
                    v-else
                    aria-hidden="true"
                  />
                </template>
              </a-input>
            </a-form-item>

            <a-form-item
              id="form-item-password"
              name="password"
            >
              <a-input-password
                ref="passwordInput"
                v-model:value="formState.password"
                size="large"
                placeholder="请输入密码"
                aria-required="true"
                :aria-describedby="formState.password ? '' : 'form-item-password-error'"
                @keyup.enter="focusNextInput('captcha')"
              >
                <template #prefix>
                  <LockOutlined aria-hidden="true" />
                </template>
              </a-input-password>
            </a-form-item>

            <!-- 验证码区域 -->
            <a-form-item
              id="form-item-captcha"
              name="captcha"
            >
              <div class="captcha-container">
                <a-input
                  ref="captchaInput"
                  v-model:value="formState.captcha"
                  size="large"
                  placeholder="请输入验证码"
                  class="captcha-input"
                  aria-required="true"
                  :aria-describedby="formState.captcha ? '' : 'form-item-captcha-error'"
                >
                  <template #prefix>
                    <SafetyOutlined aria-hidden="true" />
                  </template>
                </a-input>
                <div
                  class="captcha-image"
                  role="button"
                  aria-label="刷新验证码"
                  tabindex="0"
                  @click="refreshCaptcha"
                  @keydown.enter="refreshCaptcha"
                  @keydown.space.prevent="refreshCaptcha"
                >
                  <img
                    v-if="captchaUrl"
                    :src="captchaUrl"
                    alt="验证码图片，点击刷新"
                  >
                  <div
                    v-else
                    class="captcha-loading"
                    role="status"
                    aria-label="验证码加载中"
                  >
                    <LoadingOutlined aria-hidden="true" />
                  </div>
                </div>
              </div>
            </a-form-item>

            <div class="login-options">
              <a-checkbox v-model:checked="rememberMe">
                <span class="remember-text">记住我</span>
              </a-checkbox>
              <a
                class="forgot-password"
                role="button"
                aria-label="忘记密码"
                tabindex="0"
                @click="handleForgotPassword"
                @keydown.enter="handleForgotPassword"
              >忘记密码？</a>
            </div>

            <a-form-item>
              <a-button
                type="primary"
                html-type="submit"
                size="large"
                :loading="loading"
                :aria-busy="loading"
                block
                class="login-button"
              >
                {{ loading ? '登录中...' : '登 录' }}
              </a-button>
            </a-form-item>

          </a-form>

          <!-- 手机号验证码登录（国内主流方式） -->
          <a-form
            v-show="loginTab === 'sms'"
            ref="smsFormRef"
            :model="smsFormState"
            :rules="smsRules"
            layout="vertical"
            role="form"
            aria-label="手机号登录"
            @finish="handleSmsSubmit"
          >
            <a-form-item
              id="form-item-phone"
              name="phone"
            >
              <a-input
                v-model:value="smsFormState.phone"
                size="large"
                placeholder="请输入手机号"
                aria-required="true"
                :maxlength="11"
              >
                <template #prefix>
                  <MobileOutlined aria-hidden="true" />
                </template>
              </a-input>
            </a-form-item>

            <a-form-item
              id="form-item-sms-code"
              name="smsCode"
            >
              <div class="captcha-container">
                <a-input
                  v-model:value="smsFormState.smsCode"
                  size="large"
                  placeholder="请输入短信验证码"
                  class="captcha-input"
                  aria-required="true"
                  :maxlength="6"
                >
                  <template #prefix>
                    <SafetyOutlined aria-hidden="true" />
                  </template>
                </a-input>
                <a-button
                  size="large"
                  class="sms-code-btn"
                  :disabled="smsCountdown > 0"
                  :loading="sendingCode"
                  @click="handleSendSmsCode"
                >
                  {{ smsCountdown > 0 ? `${smsCountdown}s 后重发` : '获取验证码' }}
                </a-button>
              </div>
            </a-form-item>

            <a-form-item>
              <a-button
                type="primary"
                html-type="submit"
                size="large"
                :loading="loading"
                :aria-busy="loading"
                block
                class="login-button"
              >
                {{ loading ? '登录中...' : '登 录' }}
              </a-button>
            </a-form-item>
          </a-form>

          <!-- 三方登录：按后端已配置的平台渲染，未配置则不显示（不做点了没反应的死按钮） -->
          <div
            v-if="socialProviders.length"
            v-show="loginTab === 'social'"
            class="social-login"
          >
            <div class="social-login-divider">
              <span>其他登录方式</span>
            </div>
            <div class="social-login-list">
              <button
                v-for="p in socialProviders"
                :key="p.platform"
                type="button"
                class="social-login-item"
                :title="`使用${p.name}登录`"
                @click="handleSocialLogin(p.platform)"
              >
                {{ p.name }}
              </button>
            </div>
          </div>

          <!-- 注册入口：不属于任一登录表单，故置于表单之外 -->
          <div class="login-footer">
            <span class="footer-text">还没有账号？</span>
            <a-button
              type="link"
              :loading="registerLoading"
              class="register-link"
              @click="handleRegister"
            >
              立即注册
            </a-button>
          </div>
          <div
            class="login-footer"
            style="margin-top: 4px;"
          >
            <span class="footer-text">企业用户？</span>
            <router-link
              to="/tenant-register"
              class="enterprise-link"
            >
              企业注册
            </router-link>
          </div>

          <!-- 多企业账号：登录第一步只验身份，此处选择本次要登录的企业 -->
          <a-modal
            v-model:open="showTenantPicker"
            title="选择要登录的企业"
            :footer="null"
            :closable="!selecting"
            :mask-closable="false"
            :keyboard="!selecting"
            width="420px"
            centered
          >
            <p class="tenant-picker-tip">
              该账号关联多个企业，请选择本次要登录的企业
            </p>
            <div class="tenant-picker-list">
              <button
                v-for="tenant in tenantOptions"
                :key="tenant.id"
                type="button"
                class="tenant-picker-item"
                :disabled="selecting"
                @click="handlePickTenant(tenant.id)"
              >
                <span class="tenant-picker-name">{{ tenant.tenantName }}</span>
                <span
                  v-if="tenant.id === lastLoginTenantId"
                  class="tenant-picker-badge"
                >上次登录</span>
              </button>
            </div>
          </a-modal>
        </div>
      </div>
    </div>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { computed, reactive, ref, onMounted, onUnmounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { message } from 'ant-design-vue'
import type { FormInstance } from 'ant-design-vue'
import { useI18n } from 'vue-i18n'
import {
  UserOutlined,
  MailOutlined,
  LockOutlined,
  SafetyOutlined,
  LoadingOutlined,
  MobileOutlined
} from '@ant-design/icons-vue'
import { useUserStore } from '@/stores/user'
import { userApi, type TenantInfo } from '@/api/user'
import { socialApi, type SocialProvider } from '@/api/social'
import { resetDynamicRoutesLoaded } from '@/router/guard'
import { useSubmitLock } from '@/composables'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'

const { t } = useI18n()
const router = useRouter()
const route = useRoute()
const userStore = useUserStore()

// 表单引用
const formRef = ref<FormInstance>()
const passwordInput = ref()
const captchaInput = ref()

// 状态管理
const loading = ref(false)
const { isSubmitting: registerLoading } = useSubmitLock()
const rememberMe = ref(false)
const captchaUrl = ref('')
const captchaKey = ref('')

// 多企业账号的「选择企业」弹窗
const showTenantPicker = ref(false)
const tenantOptions = ref<TenantInfo[]>([])
const lastLoginTenantId = ref<number | undefined>()
const selectToken = ref('')
const selecting = ref(false)

// 登录方式：password = 账号密码（**主入口**）；sms = 手机号验证码（可选）
// 用户口径（2026-10-17）：管理前端以账号密码为主，手机/邮箱/三方登录以后由用户可选；
// 并且「记住用户上次的登录方式作为优先登录方式，不硬编码」。
type LoginTab = 'password' | 'sms' | 'email' | 'social'

/** 上次使用的登录方式（按设备记住；与 rememberedUsername 同一种存储方式） */
const LOGIN_METHOD_KEY = 'lastLoginMethod'
const LOGIN_TABS: LoginTab[] = ['password', 'sms', 'email', 'social']

/**
 * 读上次的登录方式。
 *
 * **不硬编码**成"永远账号密码"：只要用户选过，下次就按他选的那个进来；
 * 只有在**从没选过**（或存档值非法/存储不可用）时才回落到主入口账号密码
 * （用户口径 2026-10-17：「默认开始都是账号密码登录」）。
 */
function readPreferredLoginTab(): LoginTab {
  try {
    const saved = localStorage.getItem(LOGIN_METHOD_KEY) as LoginTab | null
    if (saved && LOGIN_TABS.includes(saved)) {
      return saved
    }
  } catch {
    // 隐私模式/存储被禁用：读不到就用主入口，不影响登录
  }
  return 'password'
}

/** 记住本次选择（切 tab 即记，登录成功不必再记一次） */
function rememberLoginTab(tab: LoginTab): void {
  try {
    localStorage.setItem(LOGIN_METHOD_KEY, tab)
  } catch {
    // 存不进去不影响登录本身
  }
}

const loginTab = ref<LoginTab>(readPreferredLoginTab())
const smsFormRef = ref<FormInstance>()
const smsFormState = reactive({ phone: '', smsCode: '' })
const sendingCode = ref(false)
const smsCountdown = ref(0)
let smsTimer: ReturnType<typeof setInterval> | null = null

// 三方登录（钉钉/企业微信/飞书）：按后端已配置的平台渲染
const socialProviders = ref<SocialProvider[]>([])

const smsRules: any = {
  phone: [
    { required: true, message: '请输入手机号', trigger: 'blur' },
    { pattern: /^1[3-9]\d{9}$/, message: '请输入有效的手机号码', trigger: 'blur' }
  ],
  smsCode: [
    { required: true, message: '请输入短信验证码', trigger: 'blur' },
    { len: 6, message: '请输入 6 位验证码', trigger: 'blur' }
  ]
}

// 表单数据
const formState = reactive({
  username: '',
  password: '',
  captcha: ''
})

/**
 * 账号密码 / 邮箱登录**共用同一张表单**，只有"标识"的校验不同。
 * 用 computed 而不是复制两套表单：密码、验证码、记住我这些公共部分只维护一份。
 */
const rules = computed<any>(() => ({
  username: loginTab.value === 'email'
    ? [
        { required: true, message: '请输入邮箱', trigger: 'blur' },
        { type: 'email', message: '请输入有效的邮箱地址', trigger: 'blur' }
      ]
    : [
        { required: true, message: '请输入用户名', trigger: 'blur' },
        { min: 3, max: 20, message: '用户名长度在 3 到 20 个字符', trigger: 'blur' }
      ],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 6, message: '密码长度不能少于 6 个字符', trigger: 'blur' }
  ],
  captcha: [
    { required: true, message: '请输入验证码', trigger: 'blur' },
    { len: 4, message: '请输入 4 位验证码', trigger: 'blur' }
  ]
}))

// 获取验证码
const fetchCaptcha = async (retryCount = 0) => {
  try {
    const res = await userApi.getCaptcha() as any as { img: string; uuid: string }
    if (res && res.img) {
      captchaUrl.value = res.img
      captchaKey.value = res.uuid
    } else {
      // 响应存在但缺少 img 字段，视为失败
      throw new Error('验证码数据格式异常')
    }
  } catch (error) {
    console.warn('[登录] 获取验证码失败', error)
    // 首次加载时自动重试一次（延迟 500ms），避免后端未就绪导致空白
    if (retryCount === 0) {
      setTimeout(() => fetchCaptcha(1), 500)
    } else {
      message.warning('获取验证码失败，请点击图片刷新')
    }
  }
}

// 刷新验证码
const refreshCaptcha = () => {
  captchaUrl.value = ''
  formState.captcha = ''
  fetchCaptcha()
}

// 聚焦下一个输入框
const focusNextInput = (inputName: string) => {
  if (inputName === 'password' && passwordInput.value) {
    passwordInput.value.focus()
  } else if (inputName === 'captcha' && captchaInput.value) {
    captchaInput.value.focus()
  }
}

// 处理登录提交（第一步：只验身份，不再需要输入企业名称）
const handleSubmit = async () => {
  if (loading.value) return // 防止重复提交
  try {
    loading.value = true

    // 表单验证
    await formRef.value?.validate()

    const res: any = await userStore.login({
      username: formState.username,
      password: formState.password,
      captcha: formState.captcha,
      captchaKey: captchaKey.value
    })

    // 账号关联多个企业：先弹框选企业，选定后再真正完成登录
    if (res?.needSelectTenant) {
      tenantOptions.value = res.tenants || []
      lastLoginTenantId.value = res.lastLoginTenantId
      selectToken.value = res.selectToken
      showTenantPicker.value = true
      return
    }

    finishLogin()
  } catch (error: any) {
    console.warn('[登录] 登录失败', error)
    const errorMsg = error?.message || error?.response?.data?.message || '登录失败，请稍后重试'
    message.error(errorMsg)
    refreshCaptcha()
  } finally {
    loading.value = false
  }
}

// 选定企业，完成登录（第二步）
const handlePickTenant = async (tenantId: number) => {
  if (selecting.value) return
  selecting.value = true
  try {
    await userStore.selectTenant(selectToken.value, tenantId)
    showTenantPicker.value = false
    finishLogin()
  } catch (error: any) {
    console.warn('[登录] 选择企业失败', error)
    const errorMsg = error?.message || error?.response?.data?.message || '选择企业失败，请重新登录'
    message.error(errorMsg)
    // 票据可能已过期/被消费，退回登录表单重新来过
    showTenantPicker.value = false
    refreshCaptcha()
  } finally {
    selecting.value = false
  }
}

// 登录成功后的收尾：记住用户名、重置动态路由、跳转
const finishLogin = () => {
  message.success('登录成功，欢迎回来！')

  // 处理记住我功能
  if (rememberMe.value) {
    localStorage.setItem('rememberedUsername', formState.username)
  } else {
    localStorage.removeItem('rememberedUsername')
  }

  // 重置动态路由加载状态，让路由守卫重新加载
  resetDynamicRoutesLoaded()

  // 直接导航，由路由守卫负责加载用户信息和动态路由
  const redirect = (route.query.redirect as string) || '/dashboard'
  router.replace(redirect)
}

// 切换登录方式（清掉上一种方式的校验残留，避免切换后还挂着红字）
const switchTab = (tab: LoginTab) => {
  if (loginTab.value === tab) return
  loginTab.value = tab
  // 记住用户的选择 → 下次进登录页优先用这种登录方式
  rememberLoginTab(tab)
  // 账号密码与邮箱共用 formRef，两者的校验规则不同（用户名 vs 邮箱格式）
  if (tab === 'password' || tab === 'email') formRef.value?.clearValidate?.()
  else smsFormRef.value?.clearValidate?.()
}

// 发送短信验证码（只校验手机号，不要求验证码已填）
const handleSendSmsCode = async () => {
  if (smsCountdown.value > 0 || sendingCode.value) return
  try {
    await smsFormRef.value?.validateFields('phone')
  } catch {
    return
  }

  sendingCode.value = true
  try {
    await userApi.sendSmsCode(smsFormState.phone)
    message.success('验证码已发送')
    startSmsCountdown()
  } catch (error: any) {
    console.warn('[登录] 发送验证码失败', error)
    message.error(error?.message || error?.response?.data?.message || '验证码发送失败，请稍后重试')
  } finally {
    sendingCode.value = false
  }
}

// 60 秒重发倒计时（与后端重发间隔一致）
const startSmsCountdown = () => {
  smsCountdown.value = 60
  smsTimer = setInterval(() => {
    smsCountdown.value--
    if (smsCountdown.value <= 0 && smsTimer) {
      clearInterval(smsTimer)
      smsTimer = null
    }
  }, 1000)
}

// 手机号验证码登录
const handleSmsSubmit = async () => {
  if (loading.value) return
  try {
    loading.value = true
    await smsFormRef.value?.validate()

    const res: any = await userStore.loginBySms({
      phone: smsFormState.phone,
      smsCode: smsFormState.smsCode
    })

    if (res?.needSelectTenant) {
      tenantOptions.value = res.tenants || []
      lastLoginTenantId.value = res.lastLoginTenantId
      selectToken.value = res.selectToken
      showTenantPicker.value = true
      return
    }

    finishLogin()
  } catch (error: any) {
    console.warn('[登录] 短信登录失败', error)
    message.error(error?.message || error?.response?.data?.message || '登录失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

// 加载可用三方平台（未配置凭据的平台后端不返回，前端也就不显示）
const loadSocialProviders = async () => {
  try {
    const res: any = await socialApi.getProviders()
    socialProviders.value = res || []
  } catch {
    socialProviders.value = []
  }
  // 上次选的是第三方登录，但当前没有任何已配置的平台（或接口暂时不可用）
  // ⇒ 回落到账号密码主入口，避免停在一个空 tab 上。
  // ⚠️ 这里**不改写**已存偏好：平台恢复后，下次进来仍会优先第三方登录。
  if (loginTab.value === 'social' && socialProviders.value.length === 0) {
    loginTab.value = 'password'
  }
}

// 发起三方登录：整页跳转到三方授权页
const handleSocialLogin = async (platform: string) => {
  try {
    const url: any = await socialApi.getAuthorizeUrl(platform, 'login')
    if (!url) {
      message.error('未取得授权地址')
      return
    }
    window.location.href = url
  } catch (error: any) {
    message.error(error?.message || '暂时无法发起三方登录')
  }
}

// 清掉地址栏上的三方回调参数，避免刷新时重复处理
const clearSocialQuery = () => {
  router.replace({ path: route.path, query: {} })
}

/**
 * 处理三方授权回调带回的参数（后端 302 回本页时携带）：
 * socialTicket=票据 → 用票据换登录结果；socialError=原因 → 提示
 */
const handleSocialCallback = async () => {
  const errorCode = route.query.socialError as string
  if (errorCode) {
    const errorMap: Record<string, string> = {
      state_expired: '授权已超时，请重新发起',
      cancelled: '已取消授权',
      not_bound: '该账号尚未绑定系统账号，请先用账号密码登录，在「个人中心 → 账号绑定」中绑定后即可扫码登录',
      failed: '三方授权失败，请重试'
    }
    message.error(errorMap[errorCode] || '三方登录失败')
    clearSocialQuery()
    return
  }

  const ticket = route.query.socialTicket as string
  if (!ticket) return

  try {
    const res: any = await socialApi.exchange(ticket)
    if (res?.needSelectTenant) {
      tenantOptions.value = res.tenants || []
      lastLoginTenantId.value = res.lastLoginTenantId
      selectToken.value = res.selectToken
      showTenantPicker.value = true
      clearSocialQuery()
      return
    }
    userStore.applyLoginResult(res)
    clearSocialQuery()
    finishLogin()
  } catch (error: any) {
    message.error(error?.message || '三方登录失败，请重试')
    clearSocialQuery()
  }
}

// 忘记密码
const handleForgotPassword = () => {
  message.info('请联系管理员重置密码')
}

// 注册账号
const handleRegister = async () => {
  if (registerLoading.value) return
  registerLoading.value = true
  try {
    await router.push('/register')
  } finally {
    registerLoading.value = false
  }
}

// ── 键盘快捷键 ──────────────────────────────
function handleKeydown(e: KeyboardEvent) {
  if (e.key === 'F5' && !(e.target instanceof HTMLInputElement) && !(e.target instanceof HTMLTextAreaElement)) {
    e.preventDefault()
    fetchCaptcha()
  }
  if ((e.ctrlKey || e.metaKey) && e.key === 'n' && !(e.target instanceof HTMLInputElement) && !(e.target instanceof HTMLTextAreaElement)) {
    e.preventDefault()
    router.push('/register')
  }
}

// 初始化
onMounted(async () => {
  document.addEventListener('keydown', handleKeydown)

  // 检查是否有记住的用户名
  const rememberedUsername = localStorage.getItem('rememberedUsername')
  if (rememberedUsername) {
    formState.username = rememberedUsername
    rememberMe.value = true
  }

  // 获取验证码
  fetchCaptcha()

  // 可用的三方登录平台 + 处理三方授权回调带回的参数
  loadSocialProviders()
  handleSocialCallback()
})

onUnmounted(() => {
  document.removeEventListener('keydown', handleKeydown)
  if (smsTimer) {
    clearInterval(smsTimer)
    smsTimer = null
  }
})
</script>

<style scoped>
.login-container {
  position: relative;
  display: flex;
  justify-content: center;
  align-items: center;
  min-height: 100vh;
  overflow: hidden;
}

.login-background {
  position: fixed;
  top: 0;
  left: 0;
  width: 100%;
  height: 100%;
  background:
    radial-gradient(1100px 760px at 10% 6%, rgba(47, 107, 255, 0.26), transparent 62%),
    radial-gradient(960px 680px at 90% 16%, rgba(109, 94, 248, 0.22), transparent 58%),
    radial-gradient(900px 720px at 72% 94%, rgba(20, 184, 166, 0.18), transparent 62%),
    linear-gradient(160deg, #0b1220 0%, #101b33 55%, #0b1220 100%);
  z-index: 0;
}

.background-shapes {
  position: absolute;
  width: 100%;
  height: 100%;
  overflow: hidden;
}

.shape {
  position: absolute;
  border-radius: 50%;
  opacity: 0.1;
  animation: float 20s infinite ease-in-out;
}

.shape-1 {
  width: 400px;
  height: 400px;
  background: rgba(255, 255, 255, 0.1);
  top: -100px;
  left: -100px;
  animation-delay: 0s;
}

.shape-2 {
  width: 300px;
  height: 300px;
  background: rgba(255, 255, 255, 0.1);
  bottom: -50px;
  right: -50px;
  animation-delay: 5s;
}

.shape-3 {
  width: 200px;
  height: 200px;
  background: rgba(255, 255, 255, 0.1);
  top: 50%;
  left: 50%;
  transform: translate(-50%, -50%);
  animation-delay: 10s;
}

@keyframes float {
  0%, 100% {
    transform: translate(0, 0) rotate(0deg);
  }
  33% {
    transform: translate(30px, -30px) rotate(120deg);
  }
  66% {
    transform: translate(-20px, 20px) rotate(240deg);
  }
}

.login-wrapper {
  position: relative;
  z-index: 1;
  width: 100%;
  max-width: 420px;
  padding: 20px;
}

.login-box {
  background: var(--surface-raised);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-2xl);
  box-shadow: var(--shadow-float);
  padding: 44px 40px;
  color: var(--text-1);
  animation: slideUp 0.45s var(--ease-standard);
}

@keyframes slideUp {
  from {
    opacity: 0;
    transform: translateY(30px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

.login-header {
  text-align: center;
  margin-bottom: 36px;
}

.logo {
  margin-bottom: 16px;
}

.logo-icon {
  margin-bottom: 14px;
  display: flex;
  justify-content: center;
}

.logo-initials {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 50px;
  height: 50px;
  border-radius: var(--radius-lg);
  background: var(--brand-gradient);
  color: #fff;
  font-size: 20px;
  font-weight: 700;
  font-family: var(--font-mono);
  letter-spacing: 0.02em;
  box-shadow: 0 10px 24px rgba(47, 107, 255, 0.32);
}

@keyframes bounce {
  0%, 20%, 50%, 80%, 100% {
    transform: translateY(0);
  }
  40% {
    transform: translateY(-10px);
  }
  60% {
    transform: translateY(-5px);
  }
}

.login-header h1 {
  font-size: 26px;
  font-weight: 700;
  letter-spacing: var(--letter-spacing-tight);
  color: var(--text-1);
  margin: 0 0 8px 0;
  background: var(--brand-gradient);
  -webkit-background-clip: text;
  -webkit-text-fill-color: transparent;
  background-clip: text;
}

.login-header p {
  color: var(--text-3);
  font-size: 14px;
  margin: 0;
}

/* 验证码容器 */
.captcha-container {
  display: flex;
  gap: 12px;
  align-items: center;
}

.captcha-input {
  flex: 1;
}

.captcha-image {
  width: 120px;
  height: 40px;
  border: 1px solid var(--border-default);
  border-radius: var(--radius-control);
  cursor: pointer;
  overflow: hidden;
  display: flex;
  align-items: center;
  justify-content: center;
  background: transparent;
  transition: border-color var(--motion-fast) var(--ease-standard),
    box-shadow var(--motion-fast) var(--ease-standard);
}

.captcha-image:hover {
  border-color: var(--brand-500);
  box-shadow: var(--focus-ring);
}

.captcha-image img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  object-position: center;
  background: var(--surface);
}

.captcha-loading {
  color: var(--text-3);
  font-size: 20px;
}

/* 登录选项 */
.login-options {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 24px;
}

.remember-text {
  color: var(--text-2);
}

.forgot-password {
  color: var(--brand-500);
  font-weight: 500;
}

.forgot-password:hover {
  color: var(--brand-600);
}

/* 登录按钮 */
.login-button {
  height: 46px;
  font-size: 15px;
  font-weight: 600;
  border-radius: var(--radius-md);
  background: var(--brand-500);
  border: none;
  box-shadow: 0 10px 24px rgba(47, 107, 255, 0.26);
  transition: background var(--motion-fast) var(--ease-standard),
    transform var(--motion-fast) var(--ease-standard),
    box-shadow var(--motion-fast) var(--ease-standard);
}

.login-button:hover {
  background: var(--brand-400);
  transform: translateY(-1px);
  box-shadow: 0 12px 28px rgba(47, 107, 255, 0.3);
}

.login-button:active {
  transform: translateY(0);
}

/* 登录页脚 */
.login-footer {
  text-align: center;
  margin-top: 16px;
}

.footer-text {
  color: var(--text-3);
  font-size: 14px;
}

.register-link {
  color: var(--brand-500);
  font-weight: 500;
  margin-left: 4px;
  padding: 0;
  font-size: 14px;
}

.register-link:hover {
  color: var(--brand-600);
}

:deep(.register-link.ant-btn-link) {
  padding: 0 0 0 1px;
}

/* ── 登录方式切换：分段控件（Segmented Control） ─── */
.login-tabs {
  display: flex;
  flex-wrap: nowrap;
  gap: 4px;
  margin-bottom: 24px;
  padding: 4px;
  overflow-x: auto;
  background: var(--surface-sunken);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-pill);
  scrollbar-width: none;
}

.login-tabs::-webkit-scrollbar {
  display: none;
}

.login-tab {
  position: relative;
  flex: 1 0 auto;
  padding: 8px 12px;
  font-size: 13px;
  font-weight: 500;
  color: var(--text-3);
  white-space: nowrap;
  background: none;
  border: none;
  border-radius: var(--radius-pill);
  cursor: pointer;
  transition: color var(--motion-fast) var(--ease-standard),
    background var(--motion-fast) var(--ease-standard),
    box-shadow var(--motion-fast) var(--ease-standard);
}

.login-tab:hover {
  color: var(--text-1);
}

.login-tab.is-active {
  color: var(--brand-600);
  font-weight: 600;
  background: var(--surface);
  box-shadow: var(--shadow-xs);
}

.login-tab.is-active::after {
  display: none;
}

/* 获取验证码按钮：与验证码输入框同容器排布 */
.sms-code-btn {
  flex-shrink: 0;
  width: 116px;
}

/* ── 三方登录入口 ───────────────────── */
.social-login {
  margin-top: 8px;
}

.social-login-divider {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 16px 0 12px;
  font-size: 12px;
  color: var(--text-4);
}

.social-login-divider::before,
.social-login-divider::after {
  content: '';
  flex: 1;
  height: 1px;
  background: var(--border-subtle);
}

.social-login-list {
  display: flex;
  justify-content: center;
  gap: 12px;
}

.social-login-item {
  padding: 6px 18px;
  font-size: 14px;
  color: var(--text-2);
  background: var(--surface);
  border: 1px solid var(--border-default);
  border-radius: var(--radius-control);
  cursor: pointer;
  transition: all 0.2s;
}

.social-login-item:hover {
  color: var(--brand-500);
  border-color: var(--brand-500);
  background: var(--brand-50);
}

/* ── 选择企业弹窗 ───────────────────── */
.tenant-picker-tip {
  margin: 0 0 12px;
  font-size: 13px;
  color: var(--text-2);
}

.tenant-picker-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-height: 320px;
  overflow-y: auto;
}

.tenant-picker-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  padding: 12px 14px;
  font-size: 14px;
  color: var(--text-1);
  text-align: left;
  background: var(--surface);
  border: 1px solid var(--border-default);
  border-radius: var(--radius-control);
  cursor: pointer;
  transition: all 0.2s;
}

.tenant-picker-item:hover:not(:disabled) {
  border-color: var(--brand-500);
  background: var(--brand-50);
}

.tenant-picker-item:disabled {
  cursor: not-allowed;
  opacity: 0.6;
}

.tenant-picker-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tenant-picker-badge {
  flex-shrink: 0;
  margin-left: 8px;
  padding: 1px 6px;
  font-size: 12px;
  color: var(--brand-500);
  background: var(--brand-50);
  border-radius: var(--radius-xs);
}

/* 响应式设计 */
@media (max-width: 768px) {
  .login-wrapper {
    padding: 16px;
  }

  .login-box {
    padding: 32px 24px;
  }

  .login-header h1 {
    font-size: 24px;
  }

  .captcha-container {
    flex-direction: column;
    align-items: stretch;
  }

  .captcha-image {
    width: 100%;
    height: 48px;
  }
}

/* 输入框样式优化 */
:deep(.ant-input-affix-wrapper),
:deep(.ant-input) {
  border-radius: var(--radius-control);
  padding: 10px 12px;
}

:deep(.ant-input-affix-wrapper-focused),
:deep(.ant-input-affix-wrapper:focus-within),
:deep(.ant-input:focus) {
  border-color: var(--brand-500);
  box-shadow: var(--focus-ring);
}

:deep(.ant-form-item-explain-error) {
  font-size: 12px;
  padding-top: 4px;
}

/* ── 快捷键提示 ──────────────────────── */
.shortcut-hints {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--text-3);
  user-select: none;
}
.shortcut-hint {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 1px 4px;
  border-radius: var(--radius-xs);
  background: var(--surface-sunken);
}
.shortcut-hint kbd {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 3px;
  font-family: var(--font-mono);
  font-size: 11px;
  color: var(--text-2);
  background: var(--surface);
  border: 1px solid var(--border-default);
  border-radius: var(--radius-xs);
  box-shadow: var(--shadow-xs);
  line-height: 18px;
}

/* ── 紧凑尺寸覆盖：28px 输入框 ──────────────────────── */
:deep(.ant-input-sm),
:deep(.ant-input-number-sm),
:deep(.ant-select-single.ant-select-sm .ant-select-selector),
:deep(.ant-picker-small),
:deep(.ant-btn-sm) {
  height: 28px;
  line-height: 28px;
}
:deep(.ant-select-single.ant-select-sm .ant-select-selector) {
  line-height: 26px;
}
:deep(.ant-input-number-sm input) {
  height: 26px;
}

</style>