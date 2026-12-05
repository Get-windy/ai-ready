<template>
  <div class="register-container">
    <div
      class="register-background"
      aria-hidden="true"
    >
      <div class="background-shapes">
        <div class="shape shape-1" />
        <div class="shape shape-2" />
        <div class="shape shape-3" />
      </div>
    </div>

    <div class="register-wrapper">
      <a-card
        class="register-card"
        :bordered="false"
      >
        <template #title>
          <div class="register-header">
            <h2>企业租户注册</h2>
            <p>创建您的企业账号，开通专属管理系统</p>
          </div>
        </template>

        <a-steps
          :current="currentStep"
          size="small"
          class="steps"
        >
          <a-step title="企业信息" />
          <a-step title="管理员账号" />
          <a-step title="提交审核" />
        </a-steps>

        <!-- 步骤 1：企业信息 -->
        <div
          v-show="currentStep === 0"
          class="step-content"
        >
          <a-form
            ref="formRef1"
            :model="formState"
            :rules="rules1"
            layout="vertical"
          >
            <a-form-item
              label="企业名称"
              name="tenantName"
            >
              <a-input
                v-model:value="formState.tenantName"
                placeholder="请输入企业名称"
                size="large"
              />
            </a-form-item>

            <a-form-item
              label="企业编码"
              name="tenantCode"
            >
              <a-input
                v-model:value="formState.tenantCode"
                placeholder="英文/数字，用于唯一标识"
                size="large"
              >
                <template #suffix>
                  <a
                    style="cursor: pointer; color: var(--brand-500); font-size: 12px"
                    @click="formState.tenantCode = genTenantCode()"
                  >重新生成</a>
                </template>
              </a-input>
            </a-form-item>

            <a-form-item
              label="联系人"
              name="contactPerson"
            >
              <a-input
                v-model:value="formState.contactPerson"
                placeholder="请输入联系人姓名"
                size="large"
              />
            </a-form-item>

            <a-form-item
              label="联系电话"
              name="contactPhone"
            >
              <a-input
                v-model:value="formState.contactPhone"
                placeholder="请输入手机号码"
                size="large"
              />
            </a-form-item>

            <a-form-item
              label="联系邮箱（选填）"
              name="contactEmail"
            >
              <a-input
                v-model:value="formState.contactEmail"
                placeholder="选填，用于接收通知"
                size="large"
              />
            </a-form-item>

            <a-form-item
              label="推广码（选填）"
              name="referralCode"
            >
              <a-input
                v-model:value="formState.referralCode"
                placeholder="推广伙伴提供的专属码，可留空"
                size="large"
              />
            </a-form-item>
          </a-form>
        </div>

        <!-- 步骤 2：管理员账号 -->
        <div
          v-show="currentStep === 1"
          class="step-content"
        >
          <a-form
            ref="formRef2"
            :model="formState"
            :rules="rules2"
            layout="vertical"
          >
            <a-form-item
              label="管理员手机号"
              name="adminPhone"
            >
              <a-input
                v-model:value="formState.adminPhone"
                placeholder="用于登录和接收通知"
                size="large"
              />
            </a-form-item>

            <a-form-item
              label="管理员用户名"
              name="adminUsername"
            >
              <a-input
                v-model:value="formState.adminUsername"
                placeholder="3-20 位字母/数字"
                size="large"
              />
            </a-form-item>

            <a-form-item
              label="管理员邮箱（选填）"
              name="adminEmail"
            >
              <a-input
                v-model:value="formState.adminEmail"
                placeholder="选填，绑定后可用于找回密码"
                size="large"
              />
            </a-form-item>

            <a-form-item
              label="登录密码"
              name="adminPassword"
            >
              <a-input-password
                v-model:value="formState.adminPassword"
                placeholder="至少 6 位"
                size="large"
              />
            </a-form-item>

            <a-form-item
              label="确认密码"
              name="confirmPassword"
            >
              <a-input-password
                v-model:value="formState.confirmPassword"
                placeholder="请再次输入密码"
                size="large"
              />
            </a-form-item>
          </a-form>
        </div>

        <!-- 步骤 3：提交审核 -->
        <div
          v-show="currentStep === 2"
          class="step-content"
        >
          <a-result
            status="info"
            title="确认注册信息"
          >
            <template #subTitle>
              <p>请确认以下信息无误后提交，我们将尽快审核</p>
            </template>
            <template #extra>
              <a-descriptions
                :column="1"
                bordered
                size="small"
              >
                <a-descriptions-item label="企业名称">
                  {{ formState.tenantName }}
                </a-descriptions-item>
                <a-descriptions-item label="企业编码">
                  {{ formState.tenantCode }}
                </a-descriptions-item>
                <a-descriptions-item label="联系人">
                  {{ formState.contactPerson }}
                </a-descriptions-item>
                <a-descriptions-item label="联系电话">
                  {{ formState.contactPhone }}
                </a-descriptions-item>
                <a-descriptions-item label="联系邮箱">
                  {{ formState.contactEmail }}
                </a-descriptions-item>
                <a-descriptions-item label="管理员手机号">
                  {{ formState.adminPhone }}
                </a-descriptions-item>
                <a-descriptions-item label="管理员">
                  {{ formState.adminUsername }}
                </a-descriptions-item>
                <a-descriptions-item label="管理员邮箱">
                  {{ formState.adminEmail }}
                </a-descriptions-item>
              </a-descriptions>
            </template>
          </a-result>
        </div>

        <!-- 按钮组 -->
        <div class="step-actions">
          <a-button
            v-if="currentStep > 0 && !submitted"
            @click="prevStep"
          >
            上一步
          </a-button>
          <div style="flex: 1" />
          <a-button
            v-if="currentStep < 2 && !submitted"
            type="primary"
            @click="nextStep"
          >
            下一步
          </a-button>
          <a-button
            v-if="currentStep === 2 && !submitted"
            type="primary"
            :loading="submitting"
            @click="handleSubmit"
          >
            提交审核
          </a-button>
        </div>

        <!-- 提交成功 -->
        <div
          v-if="submitted"
          class="step-content"
        >
          <a-result
            status="success"
            title="注册申请已提交"
            :sub-title="`${formState.tenantName} 的注册申请已成功提交，请等待管理员审核。审核结果将发送至 ${formState.contactEmail}`"
          >
            <template #extra>
              <a-button
                type="primary"
                @click="goToLogin"
              >
                返回登录
              </a-button>
            </template>
          </a-result>
        </div>

        <div class="register-footer">
          已有账号？
          <router-link to="/login">
            立即登录
          </router-link>
        </div>
      </a-card>
    </div>
  </div>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import type { Rule } from 'ant-design-vue/es/form'
import { tenantApprovalApi } from '@/api/tenant'

const router = useRouter()
const route = useRoute()
const currentStep = ref(0)
const submitting = ref(false)
const submitted = ref(false)
const formRef1 = ref()
const formRef2 = ref()

interface FormState {
  tenantName: string
  tenantCode: string
  contactPerson: string
  contactPhone: string
  contactEmail: string
  adminPhone: string
  adminUsername: string
  adminEmail: string
  adminPassword: string
  confirmPassword: string
  referralCode: string
}

/** 自动生成企业编码：t + 时间戳 base36 + 3 位随机，符合 2-30 位字母/数字/下划线规则。
 *  注册页默认预填、用户可改（降低注册门槛）；后端仍会做唯一性校验兜底。 */
function genTenantCode(): string {
  return `t${Date.now().toString(36)}${Math.random().toString(36).slice(2, 5)}`
}

const formState = reactive<FormState>({
  tenantName: '',
  tenantCode: genTenantCode(),
  contactPerson: '',
  contactPhone: '',
  contactEmail: '',
  adminPhone: '',
  adminUsername: '',
  adminEmail: '',
  adminPassword: '',
  confirmPassword: '',
  // 伙伴专属链接形如 /tenant-register?ref=XXXX，注册时自动带入
  referralCode: typeof route.query.ref === 'string' ? route.query.ref : ''
})

// 步骤 1 校验规则
const rules1: Record<string, Rule[]> = {
  tenantName: [
    { required: true, message: '请输入企业名称', trigger: 'blur' },
    { min: 2, max: 50, message: '企业名称长度 2-50 个字符', trigger: 'blur' }
  ],
  tenantCode: [
    { required: true, message: '请输入企业编码', trigger: 'blur' },
    { pattern: /^[a-zA-Z0-9_-]{2,30}$/, message: '限 2-30 位字母/数字/下划线/中划线', trigger: 'blur' }
  ],
  contactPerson: [
    { required: true, message: '请输入联系人', trigger: 'blur' },
    { max: 20, message: '联系人姓名最长 20 个字符', trigger: 'blur' }
  ],
  contactPhone: [
    { required: true, message: '请输入联系电话', trigger: 'blur' },
    { pattern: /^1[3-9]\d{9}$/, message: '请输入有效的手机号码', trigger: 'blur' }
  ],
  // 邮箱选填（国内以手机号为主要联系方式）：留空放行，填了才校验格式
  contactEmail: [
    { type: 'email', message: '请输入有效的邮箱地址', trigger: 'blur' }
  ]
}

// 步骤 2 校验规则
const validatePassword = async (_rule: Rule, value: string) => {
  if (value === '') return Promise.reject('请输入密码')
  if (value.length < 6) return Promise.reject('密码长度不能少于 6 位')
  return Promise.resolve()
}

const validateConfirmPassword = async (_rule: Rule, value: string) => {
  if (value === '') return Promise.reject('请再次输入密码')
  if (value !== formState.adminPassword) return Promise.reject('两次输入的密码不一致')
  return Promise.resolve()
}

const rules2: Record<string, Rule[]> = {
  // 手机号是国内登录的首选标识，故为必填
  adminPhone: [
    { required: true, message: '请输入管理员手机号', trigger: 'blur' },
    { pattern: /^1[3-9]\d{9}$/, message: '请输入有效的手机号码', trigger: 'blur' }
  ],
  adminUsername: [
    { required: true, message: '请输入管理员用户名', trigger: 'blur' },
    { min: 3, max: 20, message: '用户名长度 3-20 个字符', trigger: 'blur' }
  ],
  // 邮箱选填：留空放行，填了才校验格式
  adminEmail: [
    { type: 'email', message: '请输入有效的邮箱地址', trigger: 'blur' }
  ],
  adminPassword: [
    { required: true, validator: validatePassword, trigger: 'blur' }
  ],
  confirmPassword: [
    { required: true, validator: validateConfirmPassword, trigger: 'blur' }
  ]
}

const nextStep = async () => {
  try {
    if (currentStep.value === 0) {
      await formRef1.value?.validate()
    } else if (currentStep.value === 1) {
      await formRef2.value?.validate()
    }
    currentStep.value++
  } catch {
    // 表单验证失败，停留在当前步骤
  }
}

const prevStep = () => {
  if (currentStep.value > 0) currentStep.value--
}

const handleSubmit = async () => {
  submitting.value = true
  try {
    await tenantApprovalApi.register({
      tenantName: formState.tenantName,
      tenantCode: formState.tenantCode,
      contactPerson: formState.contactPerson,
      contactPhone: formState.contactPhone,
      // 邮箱选填：空串会被后端 @Email 判为非法，故留空时传 undefined
      contactEmail: formState.contactEmail || undefined,
      adminPhone: formState.adminPhone,
      adminUsername: formState.adminUsername,
      adminPassword: formState.adminPassword,
      adminEmail: formState.adminEmail || undefined,
      referralCode: formState.referralCode || undefined
    })
    submitted.value = true
    message.success('注册申请已提交，请等待审核')
  } catch (error: any) {
    const msg = error?.response?.data?.message || error?.message || '注册失败，请重试'
    message.error(msg)
  } finally {
    submitting.value = false
  }
}

const goToLogin = () => {
  router.push('/login')
}
</script>

<style scoped>
.register-container {
  position: relative;
  display: flex;
  justify-content: center;
  align-items: flex-start;
  min-height: 100vh;
  padding: 40px 20px;
  overflow: hidden;
}

.register-background {
  position: fixed;
  top: 0;
  left: 0;
  width: 100%;
  height: 100%;
  background: var(--brand-gradient);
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
  top: -100px;
  left: -100px;
  animation-delay: 0s;
}

.shape-2 {
  width: 300px;
  height: 300px;
  bottom: -50px;
  right: -50px;
  animation-delay: 5s;
}

.shape-3 {
  width: 200px;
  height: 200px;
  top: 50%;
  left: 50%;
  animation-delay: 10s;
}

@keyframes float {
  0%, 100% { transform: translate(0, 0) rotate(0deg); }
  33% { transform: translate(30px, -30px) rotate(120deg); }
  66% { transform: translate(-20px, 20px) rotate(240deg); }
}

.register-wrapper {
  position: relative;
  z-index: 1;
  width: 100%;
  max-width: 560px;
}

.register-card {
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-float);
}

.register-header {
  text-align: center;
  padding: 8px 0;
}

.register-header h2 {
  margin: 0 0 4px;
  font-size: 24px;
  background: var(--brand-gradient);
  -webkit-background-clip: text;
  -webkit-text-fill-color: transparent;
  background-clip: text;
}

.register-header p {
  margin: 0;
  color: var(--text-2);
  font-size: 14px;
}

.steps {
  margin: 24px 0;
}

.step-content {
  padding: 16px 0;
  min-height: 280px;
}

.step-actions {
  display: flex;
  margin-top: 24px;
  gap: 12px;
}

.register-footer {
  text-align: center;
  margin-top: 16px;
  color: var(--text-2);
}

.register-footer a {
  color: var(--brand-500);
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
