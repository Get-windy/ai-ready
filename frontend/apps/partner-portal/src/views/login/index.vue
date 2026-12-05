<template>
  <div class="login-page">
    <section class="brand-panel">
      <div class="brand-top">
        <div class="logo">AI</div>
        <span>企智连 · AI-Ready</span>
      </div>
      <div class="brand-main">
        <h1>推广伙伴门户</h1>
        <p class="lead">
          查看名下客户、佣金明细与结算进度，<br />
          所有数据围绕你的伙伴身份独立隔离。
        </p>
        <ul class="features">
          <li><CheckCircleFilled /> 首年 50%、续费 10% 佣金透明可查</li>
          <li><CheckCircleFilled /> 客户名称脱敏，只展示订阅与付款状态</li>
          <li><CheckCircleFilled /> 季度考核与专属推广码一站式管理</li>
        </ul>
      </div>
      <div class="brand-foot">Partner Portal · 渠道合作专用入口</div>
    </section>

    <section class="form-panel">
      <div class="form-card">
        <h2>伙伴登录</h2>
        <p class="sub">使用平台分配的伙伴账号登录</p>

        <a-form :model="form" layout="vertical" @finish="handleSubmit">
          <a-form-item
            label="账号"
            name="username"
            :rules="[{ required: true, message: '请输入伙伴账号' }]"
          >
            <a-input
              v-model:value="form.username"
              size="large"
              placeholder="伙伴账号"
              allow-clear
            >
              <template #prefix><UserOutlined class="input-icon" /></template>
            </a-input>
          </a-form-item>

          <a-form-item
            label="密码"
            name="password"
            :rules="[{ required: true, message: '请输入密码' }]"
          >
            <a-input-password
              v-model:value="form.password"
              size="large"
              placeholder="登录密码"
            >
              <template #prefix><LockOutlined class="input-icon" /></template>
            </a-input-password>
          </a-form-item>

          <a-button
            type="primary"
            html-type="submit"
            size="large"
            block
            class="submit"
            :loading="loading"
          >
            登录门户
          </a-button>
        </a-form>

        <div class="help">
          忘记账号或密码，请联系平台渠道经理重置。
        </div>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import { CheckCircleFilled, LockOutlined, UserOutlined } from '@ant-design/icons-vue'
import { useAuthStore } from '@/stores/auth'

defineOptions({ name: 'PartnerLogin' })

const router = useRouter()
const route = useRoute()
const auth = useAuthStore()

const loading = ref(false)
const form = reactive({ username: '', password: '' })

async function handleSubmit() {
  loading.value = true
  try {
    await auth.login(form.username.trim(), form.password)
    message.success('登录成功')
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/dashboard'
    router.replace(redirect)
  } catch {
    // 错误提示由请求拦截器统一给出
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.login-page {
  min-height: 100vh;
  display: grid;
  grid-template-columns: 1.05fr 0.95fr;
  background: var(--bg-page);
}

.brand-panel {
  position: relative;
  overflow: hidden;
  padding: 42px 54px;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  color: #fff;
  background: var(--brand-gradient);
}

.brand-panel::before,
.brand-panel::after {
  content: '';
  position: absolute;
  border-radius: 50%;
  filter: blur(2px);
  opacity: 0.18;
  background: #fff;
}

.brand-panel::before {
  width: 420px;
  height: 420px;
  right: -140px;
  top: -120px;
}

.brand-panel::after {
  width: 280px;
  height: 280px;
  left: -100px;
  bottom: -80px;
}

.brand-top {
  display: flex;
  align-items: center;
  gap: 12px;
  font-weight: 600;
  letter-spacing: 0.02em;
  position: relative;
  z-index: 1;
}

.logo {
  width: 34px;
  height: 34px;
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.2);
  border: 1px solid rgba(255, 255, 255, 0.35);
  display: flex;
  align-items: center;
  justify-content: center;
  font-weight: 800;
}

.brand-main {
  position: relative;
  z-index: 1;
  max-width: 460px;
}

.brand-main h1 {
  margin: 0 0 16px;
  font-size: 38px;
  letter-spacing: -0.02em;
}

.lead {
  margin: 0 0 26px;
  font-size: 15px;
  line-height: 1.8;
  color: rgba(255, 255, 255, 0.82);
}

.features {
  list-style: none;
  padding: 0;
  margin: 0;
  display: grid;
  gap: 12px;
  font-size: 14px;
  color: rgba(255, 255, 255, 0.9);
}

.features li {
  display: flex;
  align-items: center;
  gap: 10px;
}

.features :deep(.anticon) {
  color: #a7f3d0;
}

.brand-foot {
  position: relative;
  z-index: 1;
  font-size: 12px;
  color: rgba(255, 255, 255, 0.6);
  letter-spacing: 0.08em;
}

.form-panel {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 40px;
}

.form-card {
  width: 100%;
  max-width: 400px;
  background: #fff;
  border-radius: 20px;
  padding: 38px 36px 30px;
  box-shadow: var(--shadow-md);
  border: 1px solid var(--border);
}

.form-card h2 {
  margin: 0;
  font-size: 24px;
  letter-spacing: -0.01em;
}

.sub {
  margin: 8px 0 26px;
  color: var(--text-3);
  font-size: 13px;
}

.input-icon {
  color: var(--text-3);
}

.submit {
  height: 46px;
  border-radius: 10px;
  font-weight: 600;
  margin-top: 4px;
}

.help {
  margin-top: 22px;
  font-size: 12px;
  color: var(--text-3);
  line-height: 1.6;
}

@media (max-width: 960px) {
  .login-page {
    grid-template-columns: 1fr;
  }

  .brand-panel {
    display: none;
  }
}
</style>
