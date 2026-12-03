<script setup lang="ts">
import { ref, onMounted, computed } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { NavBar, Form, Field, Button, CellGroup, Popup, showLoadingToast, closeToast, showToast, Dialog } from 'vant'
import { api, unwrap } from '@/api'

const router = useRouter()
const route = useRoute()

const customerId = computed(() => route.params.id as string)

const form = ref({
  followUpType: undefined as number | undefined,
  content: '',
  nextAction: '',
  nextFollowUpDate: '',
  followUpResult: undefined as number | undefined
})

const showDatePicker = ref(false)
const showTypePicker = ref(false)
const showResultPicker = ref(false)
const loading = ref(false)

/**
 * 值域必须是**后端 Integer 口径**（`CustomerFollowUp.followUpType/followUpResult` 是 Integer）。
 * 原先这里是自造的字符串枚举（phone/visit/…、interested/…），提交必被类型转换拒绝 ——
 * 现对齐 pc-admin `views/crm/customer-follow/index.vue` 的真值域：
 *   followUpType：1=电话 2=拜访 3=邮件 4=微信 5=其他
 *   followUpResult：1=有意向 2=无意向 3=待跟进
 */
const followUpTypes = [
  { text: '电话', value: 1 },
  { text: '拜访', value: 2 },
  { text: '邮件', value: 3 },
  { text: '微信', value: 4 },
  { text: '其他', value: 5 }
]

const followUpResults = [
  { text: '有意向', value: 1 },
  { text: '无意向', value: 2 },
  { text: '待跟进', value: 3 }
]

/** 只读字段要显示中文，不能直接绑 Integer（否则框里是 "1"） */
const typeText = computed(() => followUpTypes.find(t => t.value === form.value.followUpType)?.text || '')
const resultText = computed(() => followUpResults.find(r => r.value === form.value.followUpResult)?.text || '')

const customerInfo = ref<any>(null)

onMounted(async () => {
  loadCustomerInfo()
})

const loadCustomerInfo = async () => {
  showLoadingToast({ message: '加载中...', forbidClick: true })
  
  try {
    // 取载荷统一走 `unwrap`：本模块拦截器返回的是信封（`{code,message,data}`），
    // 与 pc-admin 已解包的约定相反 —— 硬写 `.data` 或硬不写，改天都会静默拿到 undefined。
    // 移动端客户来自 ERP 客户档案（biz_party），不是 crm_customer
    customerInfo.value = unwrap(await api.mdCustomer.detail(customerId.value))
  } finally {
    closeToast()
  }
}

const handleDateConfirm = ({ selectedValues }: { selectedValues: string[] }) => {
  form.value.nextFollowUpDate = selectedValues.join('-')
  showDatePicker.value = false
}

const handleSubmit = async () => {
  if (!form.value.followUpType) {
    Dialog.alert({ message: '请选择跟进方式' })
    return
  }
  
  if (!form.value.content) {
    Dialog.alert({ message: '请填写跟进内容' })
    return
  }
  
  loading.value = true
  showLoadingToast({ message: '保存中...', forbidClick: true })
  
  try {
    // CustomerController:239 POST /api/crm/customer/{customerId}/follow
    // 只提交**确有值**的字段：空串打进 `LocalDate nextFollowUpDate` 之类会被类型转换拒，
    // 而未填的可选项本就该缺席（后端字段可空）。
    // ERP 客户跟进接口字段：followType / content / result（MdCustomerController:563）
    const payload: Record<string, unknown> = {
      followType: form.value.followUpType,
      content: form.value.content
    }
    if (form.value.followUpResult !== undefined) payload.result = form.value.followUpResult

    await api.mdCustomer.addFollow(customerId.value, payload)
    showToast({ type: 'success', message: '跟进记录已保存' })
    router.back()
  } catch (e: any) {
    // 失败不得伪装成成功（原实现 catch 里也弹「已保存」并返回，属于假成功）
    showToast({ type: 'fail', message: e?.message || '保存失败，请稍后重试' })
  } finally {
    loading.value = false
    closeToast()
  }
}

const goBack = () => {
  router.back()
}
</script>

<template>
  <div class="follow-up-page">
    <NavBar 
      title="添加跟进记录"
      left-arrow
      @click-left="goBack"
    />
    
    <div v-if="customerInfo" class="customer-info">
      <CellGroup inset>
        <div class="info-header">
          <span class="customer-name">{{ customerInfo.partnerName || customerInfo.customerName }}</span>
          <span class="customer-level">{{ customerInfo.gradeName || customerInfo.customerLevel }}</span>
        </div>
      </CellGroup>
    </div>
    
    <div class="follow-up-form">
      <Form @submit="handleSubmit">
        <CellGroup inset>
          <Field
            :model-value="typeText"
            label="跟进方式"
            placeholder="请选择跟进方式"
            readonly
            is-link
            @click="showTypePicker = true"
          />
          
          <Field
            v-model="form.content"
            label="跟进内容"
            placeholder="请填写跟进内容"
            type="textarea"
            rows="3"
            autosize
            :rules="[{ required: true, message: '请填写跟进内容' }]"
          />
          
          <Field
            :model-value="resultText"
            label="跟进结果"
            placeholder="请选择跟进结果"
            readonly
            is-link
            @click="showResultPicker = true"
          />
          
          <Field
            v-model="form.nextAction"
            label="下次行动"
            placeholder="请填写下次行动计划"
            type="textarea"
            rows="2"
            autosize
          />
          
          <Field
            v-model="form.nextFollowUpDate"
            label="下次跟进"
            placeholder="请选择下次跟进日期"
            readonly
            is-link
            @click="showDatePicker = true"
          />
        </CellGroup>
        
        <div class="submit-section">
          <Button 
            block 
            type="primary" 
            native-type="submit"
            :loading="loading"
          >
            保存跟进记录
          </Button>
        </div>
      </Form>
    </div>
    
    <Popup 
      v-model:show="showTypePicker" 
      position="bottom" 
      round
    >
      <div class="picker-content">
        <div class="picker-header">
          <span>选择跟进方式</span>
          <Button size="small" @click="showTypePicker = false">确定</Button>
        </div>
        <div class="picker-options">
          <div 
            v-for="type in followUpTypes"
            :key="type.value"
            class="picker-option"
            :class="{ active: form.followUpType === type.value }"
            @click="form.followUpType = type.value; showTypePicker = false"
          >
            {{ type.text }}
          </div>
        </div>
      </div>
    </Popup>
    
    <Popup
      v-model:show="showResultPicker"
      position="bottom"
      round
    >
      <div class="picker-content">
        <div class="picker-header">
          <span>选择跟进结果</span>
          <Button size="small" @click="showResultPicker = false">确定</Button>
        </div>
        <div class="picker-options">
          <div
            v-for="result in followUpResults"
            :key="result.value"
            class="picker-option"
            :class="{ active: form.followUpResult === result.value }"
            @click="form.followUpResult = result.value; showResultPicker = false"
          >
            {{ result.text }}
          </div>
        </div>
      </div>
    </Popup>

    <Popup
      v-model:show="showDatePicker"
      position="bottom"
      round
    >
      <DatetimePicker
        type="date"
        title="选择下次跟进日期"
        :min-date="new Date()"
        @confirm="handleDateConfirm"
        @cancel="showDatePicker = false"
      />
    </Popup>
  </div>
</template>

<style lang="scss" scoped>
.follow-up-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
}

.customer-info {
  padding: 12px;
  
  .info-header {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 12px;
    
    .customer-name {
      font-size: 16px;
      font-weight: 600;
      color: var(--text-1);
    }
    
    .customer-level {
      font-size: 12px;
      padding: 2px 8px;
      background: var(--brand-500);
      color: #fff;
      border-radius: var(--radius-xs);
    }
  }
}

.follow-up-form {
  padding: 12px;
}

.submit-section {
  margin: 16px;
}

.picker-content {
  .picker-header {
    display: flex;
    justify-content: space-between;
    align-items: center;
    padding: 16px;
    font-size: 16px;
    font-weight: 600;
  }
  
  .picker-options {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    padding: 16px;
    
    .picker-option {
      padding: 8px 16px;
      background: var(--surface-sunken);
      border-radius: var(--radius-xs);
      font-size: 14px;
      
      &.active {
        background: var(--brand-500);
        color: #fff;
      }
    }
  }
}
</style>