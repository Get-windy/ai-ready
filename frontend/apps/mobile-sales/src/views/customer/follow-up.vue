<template>
  <div class="page">
    <van-nav-bar title="新增跟进" left-arrow @click-left="router.back()" />

    <div class="banner">
      <div class="banner-name">{{ customerName || '客户跟进' }}</div>
      <div class="banner-sub">{{ customerCode ? `客户编码：${customerCode}` : '记录本次客户跟进情况' }}</div>
    </div>

    <div class="section-title">新增跟进</div>
    <van-form @submit="submit">
      <van-cell-group inset>
        <van-field
          :model-value="typeText"
          label="跟进类型"
          readonly
          is-link
          placeholder="请选择跟进类型"
          @click="showTypeSheet = true"
        />
        <van-field
          :model-value="resultText"
          label="跟进结果"
          readonly
          is-link
          placeholder="请选择跟进结果"
          @click="showResultSheet = true"
        />
        <van-field
          v-model="form.content"
          label="跟进内容"
          type="textarea"
          rows="4"
          autosize
          maxlength="500"
          show-word-limit
          placeholder="请填写本次跟进内容（必填）"
        />
        <van-field v-model="form.nextAction" label="下一步计划" placeholder="选填" />
        <van-field
          :model-value="form.nextFollowUpDate"
          label="下次跟进"
          readonly
          is-link
          placeholder="选填"
          @click="openNextDate"
        >
          <template #button>
            <span v-if="form.nextFollowUpDate" class="clear-btn" @click.stop="form.nextFollowUpDate = ''">
              清除
            </span>
          </template>
        </van-field>
      </van-cell-group>

      <p class="hint">跟进记录保存在 CRM 客户档案下，可在客户详情查看历史跟进。</p>

      <div class="submit">
        <van-button block type="primary" round native-type="submit" :loading="submitting">
          保存跟进
        </van-button>
      </div>
    </van-form>

    <van-action-sheet
      v-model:show="showTypeSheet"
      :actions="typeActions"
      title="选择跟进类型"
      cancel-text="取消"
      @select="onSelectType"
    />
    <van-action-sheet
      v-model:show="showResultSheet"
      :actions="resultActions"
      title="选择跟进结果"
      cancel-text="取消"
      @select="onSelectResult"
    />

    <van-popup v-model:show="showNextDate" position="bottom" round>
      <van-date-picker
        v-model="nextDateValues"
        title="选择下次跟进日期"
        :min-date="todayDate"
        @confirm="onNextDateConfirm"
        @cancel="showNextDate = false"
      />
    </van-popup>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import dayjs from 'dayjs'
import { showToast } from 'vant'
import { api, unwrap } from '@/api'
import { useUserStore } from '@/stores/user'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

/** 客户 ID 来自 CRM crm_customer（雪花 ID），全程字符串 */
const customerId = computed(() => String(route.params.id || ''))
const customerName = ref('')
const customerCode = ref('')
const submitting = ref(false)

/** 与 CustomerFollowUp 的 followUpType / followUpResult 口径保持一致 */
const FOLLOW_TYPES = [
  { text: '电话', value: 1 },
  { text: '拜访', value: 2 },
  { text: '邮件', value: 3 },
  { text: '微信', value: 4 },
  { text: '其他', value: 5 }
]
const FOLLOW_RESULTS = [
  { text: '有意向', value: 1 },
  { text: '无意向', value: 2 },
  { text: '待跟进', value: 3 }
]

const typeActions = FOLLOW_TYPES.map((t) => ({ name: t.text, value: t.value }))
const resultActions = FOLLOW_RESULTS.map((r) => ({ name: r.text, value: r.value }))

const typeName = (v: number) => FOLLOW_TYPES.find((t) => t.value === Number(v))?.text || '—'
const resultName = (v: number) => FOLLOW_RESULTS.find((r) => r.value === Number(v))?.text || '—'

const emptyForm = () => ({
  followUpType: 1,
  followUpResult: 1,
  content: '',
  nextAction: '',
  nextFollowUpDate: ''
})

const form = ref(emptyForm())
const showTypeSheet = ref(false)
const showResultSheet = ref(false)
const todayDate = new Date()
const showNextDate = ref(false)
const nextDateValues = ref<any[]>(dayjs().format('YYYY-MM-DD').split('-'))

const typeText = computed(() => typeName(form.value.followUpType))
const resultText = computed(() => resultName(form.value.followUpResult))

const onSelectType = (action: any) => {
  form.value.followUpType = Number(action.value)
  showTypeSheet.value = false
}
const onSelectResult = (action: any) => {
  form.value.followUpResult = Number(action.value)
  showResultSheet.value = false
}

const openNextDate = () => {
  nextDateValues.value = (form.value.nextFollowUpDate || dayjs().format('YYYY-MM-DD')).split('-')
  showNextDate.value = true
}
const onNextDateConfirm = (payload: any) => {
  const values = payload?.selectedValues || nextDateValues.value
  form.value.nextFollowUpDate = Array.isArray(values) ? values.join('-') : String(values)
  showNextDate.value = false
}

/** 客户信息走 CRM 客户档案（crm_customer），与列表/详情同一 ID 域 */
const loadCustomer = async () => {
  if (!customerId.value) return
  try {
    const c: any = unwrap(await api.customer.getDetail(customerId.value))
    customerName.value = c?.customerName || ''
    customerCode.value = c?.customerCode || ''
  } catch (e: any) {
    // 客户名只是展示信息，取不到不阻塞填写跟进；403 要说清楚
    if (e?.response?.status === 403) showToast('没有 CRM 客户查看权限')
  }
}

watch(customerId, loadCustomer, { immediate: true })

const submit = async () => {
  if (!customerId.value) {
    showToast('缺少客户信息')
    return
  }
  if (!form.value.content.trim()) {
    showToast('请填写跟进内容')
    return
  }
  const sid = userStore.salesPersonId
  if (!sid) {
    showToast('用户信息未就绪，请稍后重试')
    return
  }
  submitting.value = true
  try {
    await api.customer.addFollowUp(customerId.value, {
      followUpType: form.value.followUpType,
      followUpResult: form.value.followUpResult,
      content: form.value.content.trim(),
      nextAction: form.value.nextAction.trim() || undefined,
      nextFollowUpDate: form.value.nextFollowUpDate || undefined,
      // 雪花 ID 按字符串透传
      salesPersonId: sid
    })
    showToast({ type: 'success', message: '跟进已保存' })
    form.value = emptyForm()
  } catch (e: any) {
    if (e?.response?.status === 403) {
      showToast('没有 CRM 客户跟进权限')
    } else {
      showToast(e?.response?.data?.message || '保存失败，请稍后重试')
    }
  } finally {
    submitting.value = false
  }
}
</script>

<style scoped lang="scss">
.page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 24px;
}

.banner {
  background: linear-gradient(135deg, #2f6bff 0%, #4b7dff 60%, #6d5ef8 100%);
  color: #fff;
  padding: 16px 20px 18px;

  .banner-name {
    font-size: 17px;
    font-weight: 600;
  }

  .banner-sub {
    margin-top: 4px;
    font-size: 12px;
    opacity: 0.85;
  }
}

.section-title {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 16px 20px 8px;
  font-size: 15px;
  font-weight: 600;
  color: var(--text-1);
}

.hint {
  margin: 12px 20px 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-3);
}

.submit {
  margin: 20px 16px;
}

.clear-btn {
  font-size: 13px;
  color: var(--brand-500);
}
</style>
