<template>
  <ErrorBoundary>
    <PageContainer title="编辑供应商">
      <template #headerExtra>
        <a-button @click="handleCancel">
          返回
        </a-button>

        <span class="shortcut-hints">
          <span class="shortcut-hint"><kbd>Ctrl+R</kbd> 刷新</span>
          <span class="shortcut-hint"><kbd>Ctrl+Enter</kbd> 保存</span>
          <span class="shortcut-hint"><kbd>F5</kbd> 刷新</span>
        </span>
      </template>

      <a-spin :spinning="loading">
        <a-form
          ref="formRef"
          :model="form"
          :rules="formRules"
          layout="vertical"
          hide-required-mark
          :scroll-to-first-error="true"
        >
          <a-card
            title="基本信息"
            style="margin-bottom: 16px"
          >
            <a-row :gutter="24">
              <a-col :span="8">
                <a-form-item
                  label="供应商编码"
                  name="supplierCode"
                >
                  <a-input
                    v-model:value="form.supplierCode"
                    size="small"
                    disabled
                  />
                </a-form-item>
              </a-col>
              <a-col :span="8">
                <a-form-item
                  label="供应商名称"
                  name="supplierName"
                >
                  <a-input
                    v-model:value="form.supplierName"
                    size="small"
                    placeholder="请输入供应商名称"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="8">
                <a-form-item
                  label="简称"
                  name="shortName"
                >
                  <a-input
                    v-model:value="form.shortName"
                    size="small"
                    placeholder="请输入简称"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="8">
                <a-form-item
                  label="供应商类型"
                  name="supplierType"
                >
                  <a-select
                    v-model:value="form.supplierType"
                    size="small"
                  >
                    <a-select-option
                      v-for="item in typeOptions"
                      :key="item.value"
                      :value="item.value"
                    >
                      {{ item.label }}
                    </a-select-option>
                  </a-select>
                </a-form-item>
              </a-col>
              <a-col :span="8">
                <a-form-item
                  label="供应商等级"
                  name="supplierLevel"
                >
                  <a-select
                    v-model:value="form.supplierLevel"
                    size="small"
                  >
                    <a-select-option
                      v-for="level in levelOptions"
                      :key="level"
                      :value="level"
                    >
                      {{ level }}级
                    </a-select-option>
                  </a-select>
                </a-form-item>
              </a-col>
              <a-col :span="8">
                <a-form-item
                  label="合作状态"
                  name="cooperationStatus"
                >
                  <a-select
                    v-model:value="form.cooperationStatus"
                    size="small"
                  >
                    <a-select-option
                      v-for="item in statusOptions"
                      :key="item.value"
                      :value="item.value"
                    >
                      {{ item.label }}
                    </a-select-option>
                  </a-select>
                </a-form-item>
              </a-col>
            </a-row>
          </a-card>

          <a-card
            title="联系信息"
            style="margin-bottom: 16px"
          >
            <a-row :gutter="24">
              <a-col :span="8">
                <a-form-item
                  label="联系人"
                  name="contactPerson"
                >
                  <a-input
                    v-model:value="form.contactPerson"
                    size="small"
                    placeholder="请输入联系人姓名"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="8">
                <a-form-item
                  label="联系电话"
                  name="contactPhone"
                >
                  <a-input
                    v-model:value="form.contactPhone"
                    size="small"
                    placeholder="请输入联系电话"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="8">
                <a-form-item
                  label="邮箱"
                  name="email"
                >
                  <a-input
                    v-model:value="form.email"
                    size="small"
                    placeholder="请输入邮箱"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="8">
                <a-form-item
                  label="省份"
                  name="province"
                >
                  <a-input
                    v-model:value="form.province"
                    size="small"
                    placeholder="请输入省份"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="8">
                <a-form-item
                  label="城市"
                  name="city"
                >
                  <a-input
                    v-model:value="form.city"
                    size="small"
                    placeholder="请输入城市"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="8">
                <a-form-item
                  label="详细地址"
                  name="address"
                >
                  <a-input
                    v-model:value="form.address"
                    size="small"
                    placeholder="请输入详细地址"
                  />
                </a-form-item>
              </a-col>
            </a-row>
          </a-card>

          <a-card
            title="财务信息"
            style="margin-bottom: 16px"
          >
            <a-row :gutter="24">
              <a-col :span="8">
                <a-form-item
                  label="开户银行"
                  name="bankName"
                >
                  <a-input
                    v-model:value="form.bankName"
                    size="small"
                    placeholder="请输入开户银行"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="8">
                <a-form-item
                  label="银行账号"
                  name="bankAccount"
                >
                  <a-input
                    v-model:value="form.bankAccount"
                    size="small"
                    placeholder="请输入银行账号"
                  />
                </a-form-item>
              </a-col>
              <a-col :span="8">
                <a-form-item
                  label="税号"
                  name="taxNumber"
                >
                  <a-input
                    v-model:value="form.taxNumber"
                    size="small"
                    placeholder="请输入纳税人识别号"
                  />
                </a-form-item>
              </a-col>
            </a-row>
          </a-card>

          <a-card title="其他信息">
            <a-form-item
              label="备注"
              name="remark"
            >
              <a-textarea
                v-model:value="form.remark"
                size="small"
                placeholder="请输入备注信息"
                :rows="3"
              />
            </a-form-item>
          </a-card>

          <div class="form-footer">
            <a-space>
              <a-button
                :disabled="!formDirty"
                @click="handleReset"
              >
                重置
              </a-button>
              <a-button @click="handleCancel">
                取消
              </a-button>
              <a-button
                v-permission.disabled="'supplier:update'"
                type="primary"
                :loading="saving"
                @click="handleSubmit"
              >
                <template #icon>
                  <SaveOutlined />
                </template>
                保存
              </a-button>
              <span class="submit-hint">Ctrl + Enter</span>
            </a-space>
          </div>
        </a-form>
      </a-spin>
    </PageContainer>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { ref, reactive, watch, nextTick, onMounted, onUnmounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { onBeforeRouteLeave } from 'vue-router'
import { message, Modal } from 'ant-design-vue'
import { SaveOutlined } from '@ant-design/icons-vue'
import type { FormInstance } from 'ant-design-vue'
import { supplierApi } from '@/api/supplier'
import { requiredRule, phoneRule, emailRule } from '@/utils/formRules'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'

// ── 防抖工具 ────────────────────────────────────────────
const clickLocks = new Map<string, boolean>()
function debounceClick(key: string, fn: (...args: any[]) => any) {
  return (...args: any[]) => {
    if (clickLocks.get(key)) return
    clickLocks.set(key, true)
    try { fn(...args) } finally { setTimeout(() => clickLocks.delete(key), 300) }
  }
}

const router = useRouter()
const route = useRoute()
// 雪花 id 超出 JS 安全整数，Number() 会丢精度；保持字符串原样透传
const supplierId = (route.params.id as string) || null

interface SupplierForm {
  supplierCode: string
  supplierName: string
  shortName: string
  supplierType: number
  supplierLevel: string
  cooperationStatus: number
  contactPerson: string
  contactPhone: string
  email: string
  province: string
  city: string
  address: string
  bankName: string
  bankAccount: string
  taxNumber: string
  remark: string
}

const EMPTY_FORM: SupplierForm = {
  supplierCode: '',
  supplierName: '',
  shortName: '',
  supplierType: 1,
  supplierLevel: 'C',
  cooperationStatus: 4,
  contactPerson: '',
  contactPhone: '',
  email: '',
  province: '',
  city: '',
  address: '',
  bankName: '',
  bankAccount: '',
  taxNumber: '',
  remark: ''
}

const formRef = ref<FormInstance>()
const loading = ref(false)
const saving = ref(false)
const formDirty = ref(false)
const loadedSnapshot = ref('')
let watchReady = false

const form = reactive<SupplierForm>({ ...EMPTY_FORM })

watch(form, () => {
  if (watchReady) formDirty.value = JSON.stringify(form) !== loadedSnapshot.value
}, { deep: true })

const formRules: Record<string, any> = {
  supplierName: [requiredRule('供应商名称')],
  contactPerson: [requiredRule('联系人')],
  contactPhone: [
    requiredRule('联系电话'),
    phoneRule
  ],
  email: [emailRule],
  bankAccount: [{ pattern: /^\d{16,19}$/, message: '请输入正确的银行账号（16-19位数字）', trigger: 'blur' }]
}

const levelOptions = ['A', 'B', 'C', 'D', 'E']
const typeOptions = [
  { value: 1, label: '生产型' },
  { value: 2, label: '贸易型' }
]
const statusOptions = [
  { value: 1, label: '正常合作' },
  { value: 2, label: '暂停合作' },
  { value: 3, label: '终止合作' },
  { value: 4, label: '潜在供应商' }
]

const loadSupplier = async () => {
  loading.value = true
  try {
    const data = await supplierApi.getById(supplierId!)
    Object.assign(form, data)
    loadedSnapshot.value = JSON.stringify(form)
    formDirty.value = false
  } catch (err: any) {
    console.warn('[供应商] 加载供应商信息失败', err)
    message.error(err?.message || '加载供应商信息失败')
  } finally {
    loading.value = false
  }
}

const handleReset = () => {
  Object.assign(form, JSON.parse(loadedSnapshot.value))
  formRef.value?.clearValidate()
  formDirty.value = false
}

const handleSubmit = async () => {
  try {
    await formRef.value?.validate()
  } catch (err) {
    console.warn('[供应商] 表单验证失败', err)
    return
  }

  saving.value = true
  try {
    await supplierApi.update(supplierId!, { ...form })
    formDirty.value = false
    console.warn('[供应商] 操作成功: 供应商更新成功')
    message.success('供应商更新成功')
    router.push(`/supplier/detail/${supplierId}`)
  } catch (err: any) {
    console.warn('[供应商] 更新供应商失败', err)
    message.error(err?.response?.data?.message || err?.message || '更新失败，请稍后重试')
  } finally {
    saving.value = false
  }
}

const handleCancel = () => {
  router.push(`/supplier/detail/${supplierId}`)
}

function handleKeydown(e: KeyboardEvent) {
  if (e.key === 'F5' || (e.ctrlKey && e.key === 'r')) { e.preventDefault(); /* no-op: form page */ }
  if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') { e.preventDefault(); handleSubmit() }
}

onBeforeRouteLeave((to, from, next) => {
  if (!formDirty.value) { next(); return }
  Modal.confirm({
    title: '确认离开',
    content: '您有未保存的修改，确定要离开吗？',
    okText: '离开',
    cancelText: '继续编辑',
    onOk: () => next(),
    onCancel: () => next(false)
  })
})

onMounted(() => {
  loadSupplier()
  document.addEventListener('keydown', handleKeydown)
  nextTick(() => { watchReady = true })
})

onUnmounted(() => {
  document.removeEventListener('keydown', handleKeydown)
})

defineExpose({ handleQuery: loadSupplier })
</script>

<style scoped>
.form-footer {
  text-align: right;
  margin-top: 24px;
  padding: 16px 0;
  border-top: 1px solid var(--border-subtle, #eef2f7);
}
.submit-hint {
  font-size: 12px;
  color: var(--text-4, #94a3b8);
  line-height: 32px;
  vertical-align: middle;
  user-select: none;
}
/* ── 紧凑尺寸覆盖：28px 输入框 ──────────────────────── */
:deep(.ant-input-sm),
:deep(.ant-input-number-sm),
:deep(.ant-select-single.ant-select-sm .ant-select-selector),
:deep(.ant-picker-small),
:deep(.ant-btn-sm) {
  height: 28px; line-height: 28px;
}
:deep(.ant-select-single.ant-select-sm .ant-select-selector) { line-height: 26px; }
:deep(.ant-input-number-sm input) { height: 26px; }


/* ── 快捷键提示 ──────────────────────── */
.shortcut-hints {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--text-3, #64748b);
  user-select: none;
}
.shortcut-hint {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 1px 4px;
  border-radius: 3px;
  background: var(--surface-sunken, #f5f7fb);
}
.shortcut-hint kbd {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 3px;
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 11px;
  color: #606266;
  background: var(--surface, #fff);
  border: 1px solid #d0d5dd;
  border-radius: 3px;
  box-shadow: 0 1px 0 #d0d5dd;
  line-height: 18px;
}

</style>
