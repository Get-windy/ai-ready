<template>
  <div class="page">
    <van-nav-bar title="跟进记录" left-arrow @click-left="router.back()" />

    <div class="banner">
      <div class="banner-name">{{ customerName || '客户跟进' }}</div>
      <div class="banner-sub">共 {{ records.length }} 条跟进记录</div>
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
          :model-value="form.followUpDate"
          label="跟进日期"
          readonly
          is-link
          placeholder="请选择跟进日期"
          @click="openFollowDate"
        />
        <van-field
          v-model="form.content"
          label="跟进内容"
          type="textarea"
          rows="3"
          autosize
          maxlength="500"
          show-word-limit
          placeholder="请填写本次跟进内容（必填）"
        />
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
        <van-field v-model="form.contactName" label="联系人" placeholder="选填" />
        <van-field v-model="form.contactPhone" label="联系电话" type="tel" placeholder="选填" />
      </van-cell-group>

      <div class="submit">
        <van-button block type="primary" round native-type="submit" :loading="submitting">
          保存跟进
        </van-button>
      </div>
    </van-form>

    <div class="section-title">
      历史跟进
      <van-loading v-if="recordsLoading" size="14" class="inline-loading" />
    </div>

    <div class="record-list">
      <div v-for="r in records" :key="r.id" class="record">
        <div class="record-head">
          <div class="record-tags">
            <van-tag plain type="primary">
              {{ r.followUpTypeDesc || typeName(r.followUpType) }}
            </van-tag>
            <van-tag :type="resultType(r.followUpResult)">
              {{ r.followUpResultDesc || resultName(r.followUpResult) }}
            </van-tag>
          </div>
          <span class="record-date">{{ fmtDate(r.followUpDate) }}</span>
        </div>
        <p class="record-content">{{ r.content || '—' }}</p>
        <p class="record-meta">
          下次跟进：{{ fmtDate(r.nextFollowUpDate) }}
          <span v-if="r.salesPersonName"> · 跟进人：{{ r.salesPersonName }}</span>
        </p>
      </div>
      <van-empty v-if="!recordsLoading && !records.length" description="暂无跟进记录" />
    </div>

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

    <van-popup v-model:show="showFollowDate" position="bottom" round>
      <van-date-picker
        v-model="followDateValues"
        title="选择跟进日期"
        :min-date="minDate"
        @confirm="onFollowDateConfirm"
        @cancel="showFollowDate = false"
      />
    </van-popup>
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
import { api, pageRecords, unwrap } from '@/api'
import { useUserStore } from '@/stores/user'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

const customerId = computed(() => String(route.params.id || ''))
const customerName = ref('')
const records = ref<any[]>([])
const recordsLoading = ref(false)
const submitting = ref(false)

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
const RESULT_TYPE: Record<number, any> = { 1: 'success', 2: 'danger', 3: 'warning' }

const typeActions = FOLLOW_TYPES.map((t) => ({ name: t.text, value: t.value }))
const resultActions = FOLLOW_RESULTS.map((r) => ({ name: r.text, value: r.value }))

const typeName = (v: number) => FOLLOW_TYPES.find((t) => t.value === Number(v))?.text || '—'
const resultName = (v: number) => FOLLOW_RESULTS.find((r) => r.value === Number(v))?.text || '—'
const resultType = (v: number) => RESULT_TYPE[Number(v)] || 'default'
const fmtDate = (v: any) => (v ? String(v).slice(0, 10) : '—')

const todayStr = () => dayjs().format('YYYY-MM-DD')
const todayDate = new Date()

const emptyForm = () => ({
  followUpType: 1,
  followUpResult: 3,
  followUpDate: todayStr(),
  content: '',
  nextFollowUpDate: '',
  contactName: '',
  contactPhone: ''
})

const form = ref(emptyForm())
const showTypeSheet = ref(false)
const showResultSheet = ref(false)
const showFollowDate = ref(false)
const showNextDate = ref(false)
const minDate = new Date(2000, 0, 1)
const followDateValues = ref<any[]>(form.value.followUpDate.split('-'))
const nextDateValues = ref<any[]>(todayStr().split('-'))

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

const openFollowDate = () => {
  followDateValues.value = (form.value.followUpDate || todayStr()).split('-')
  showFollowDate.value = true
}
const openNextDate = () => {
  nextDateValues.value = (form.value.nextFollowUpDate || todayStr()).split('-')
  showNextDate.value = true
}
const onFollowDateConfirm = (payload: any) => {
  const values = payload?.selectedValues || followDateValues.value
  form.value.followUpDate = Array.isArray(values) ? values.join('-') : String(values)
  showFollowDate.value = false
}
const onNextDateConfirm = (payload: any) => {
  const values = payload?.selectedValues || nextDateValues.value
  form.value.nextFollowUpDate = Array.isArray(values) ? values.join('-') : String(values)
  showNextDate.value = false
}

const sortRows = (rows: any[]) =>
  [...rows].sort((a, b) => {
    const da = String(a.followUpDate || a.createdAt || '')
    const db = String(b.followUpDate || b.createdAt || '')
    if (da === db) return String(b.id).localeCompare(String(a.id))
    return db.localeCompare(da)
  })

const loadCustomer = async () => {
  if (!customerId.value) return
  try {
    const c: any = unwrap(await api.customer.detail(customerId.value))
    customerName.value = c?.customerName || ''
  } catch {
    // 客户名只是展示信息，取不到不影响跟进记录的读写
  }
}

const loadRecords = async () => {
  if (!customerId.value) return
  recordsLoading.value = true
  try {
    const res = await api.customer.follows(customerId.value)
    const data = unwrap(res)
    const rows = Array.isArray(data) ? data : pageRecords(res)
    records.value = sortRows(rows)
  } catch (e: any) {
    showToast(e?.response?.data?.message || '跟进记录加载失败')
  } finally {
    recordsLoading.value = false
  }
}

const loadAll = () => {
  loadCustomer()
  loadRecords()
}

const resetForm = () => {
  form.value = emptyForm()
  followDateValues.value = form.value.followUpDate.split('-')
}

const submit = async () => {
  if (!form.value.content.trim()) {
    showToast('请填写跟进内容')
    return
  }
  if (!userStore.salesPersonId) {
    showToast('用户信息加载中，请稍后重试')
    return
  }
  submitting.value = true
  try {
    const payload: Record<string, unknown> = {
      customerId: Number(customerId.value),
      followUpType: form.value.followUpType,
      followUpResult: form.value.followUpResult,
      followUpDate: form.value.followUpDate || undefined,
      content: form.value.content.trim(),
      nextFollowUpDate: form.value.nextFollowUpDate || undefined,
      contactName: form.value.contactName.trim() || undefined,
      contactPhone: form.value.contactPhone.trim() || undefined,
      salesPersonId: Number(userStore.salesPersonId),
      salesPersonName: userStore.user?.nickname || undefined
    }
    await api.customer.addFollow(customerId.value, payload)
    showToast({ type: 'success', message: '跟进已保存' })
    resetForm()
    await loadRecords()
  } catch (e: any) {
    showToast(e?.response?.data?.message || '保存失败，请稍后重试')
  } finally {
    submitting.value = false
  }
}

watch(customerId, () => loadAll(), { immediate: true })
</script>

<style scoped lang="scss">
.page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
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
  color: var(--text-1, #0f172a);
}

.inline-loading {
  display: inline-flex;
}

.submit {
  margin: 16px;
}

.clear-btn {
  font-size: 13px;
  color: var(--brand-500, #2f6bff);
}

.record-list {
  padding: 0 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.record {
  background: #fff;
  border-radius: 12px;
  padding: 14px;
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.04);

  .record-head {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 8px;
  }

  .record-tags {
    display: flex;
    gap: 6px;
    flex-wrap: wrap;
  }

  .record-date {
    font-size: 12px;
    color: var(--text-2, #475569);
    flex-shrink: 0;
  }

  .record-content {
    margin: 10px 0 0;
    font-size: 14px;
    line-height: 1.6;
    color: var(--text-1, #0f172a);
    word-break: break-word;
    white-space: pre-wrap;
  }

  .record-meta {
    margin: 8px 0 0;
    font-size: 12px;
    color: var(--text-2, #475569);
  }
}
</style>
