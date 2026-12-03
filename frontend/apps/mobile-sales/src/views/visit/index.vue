<template>
  <div class="page">
    <van-nav-bar title="拜访签到" />

    <div class="toolbar">
      <van-button size="small" type="primary" icon="plus" aria-label="新建拜访计划" @click="openPlanForm">新建计划</van-button>
      <van-button size="small" plain type="primary" icon="location-o" aria-label="现场签到" @click="openCheckIn()">
        现场签到
      </van-button>
    </div>

    <van-tabs v-model:active="activeTab" @change="onTabChange">
      <van-tab title="拜访计划">
        <van-pull-refresh v-model="planRefreshing" @refresh="reloadPlans">
          <van-list
            v-model:loading="planLoading"
            :finished="planFinished"
            :finished-text="plans.length ? '没有更多了' : ''"
            @load="loadPlans"
          >
            <div class="card-list">
              <div v-for="plan in plans" :key="plan.id" class="card">
                <div class="card-head">
                  <span class="name">{{ plan.customerName || '—' }}</span>
                  <van-tag :type="planStatusType(plan.status)">{{ planStatusText(plan.status) }}</van-tag>
                </div>
                <p class="meta">
                  <van-icon name="calendar-o" />
                  {{ plan.planDate || '—' }} {{ plan.planTime || '' }}
                </p>
                <p class="meta">
                  <van-icon name="aim" />
                  目的：{{ plan.purpose || '—' }}
                </p>
                <p class="meta">
                  <van-icon name="location-o" />
                  {{ plan.address || '—' }}
                </p>
                <div class="card-actions">
                  <van-button
                    size="small"
                    type="primary"
                    :disabled="!canCheckIn(plan)"
                    @click="openCheckIn(plan)"
                  >
                    签到
                  </van-button>
                  <van-button
                    size="small"
                    plain
                    type="primary"
                    :disabled="plan.status !== 0"
                    @click="onCancelPlan(plan)"
                  >
                    取消
                  </van-button>
                </div>
              </div>
            </div>
            <van-empty v-if="!planLoading && !plans.length" description="今天起暂无拜访计划" />
          </van-list>
        </van-pull-refresh>
      </van-tab>

      <van-tab title="拜访记录">
        <van-pull-refresh v-model="recordRefreshing" @refresh="reloadRecords">
          <van-list
            v-model:loading="recordLoading"
            :finished="recordFinished"
            :finished-text="records.length ? '没有更多了' : ''"
            @load="loadRecords"
          >
            <div class="card-list">
              <div v-for="r in records" :key="r.id" class="card">
                <div class="card-head">
                  <span class="name">{{ r.customerName || '—' }}</span>
                  <van-tag :type="resultType(r.result)">{{ resultText(r.result) }}</van-tag>
                </div>
                <p class="meta">
                  <van-icon name="clock-o" />
                  {{ fmtDateTime(r.visitTime) }}
                </p>
                <p class="meta">
                  <van-icon name="location-o" />
                  {{ r.location || '—' }}
                </p>
                <p class="content">{{ r.content || '—' }}</p>
                <p v-if="r.nextAction" class="meta">下一步：{{ r.nextAction }}</p>
              </div>
            </div>
            <van-empty v-if="!recordLoading && !records.length" description="暂无拜访记录" />
          </van-list>
        </van-pull-refresh>
      </van-tab>
    </van-tabs>

    <!-- 新建计划 -->
    <van-popup v-model:show="showPlanForm" position="bottom" round :style="{ maxHeight: '92vh' }">
      <div class="sheet" @click.stop>
        <h3 class="sheet-title">新建拜访计划</h3>
        <van-cell-group inset>
          <van-field
            :model-value="planForm.customerName"
            label="客户"
            readonly
            is-link
            placeholder="请选择客户"
            @click="openCustomerPicker('plan')"
          />
          <van-field
            :model-value="planForm.planDate"
            label="计划日期"
            readonly
            is-link
            placeholder="请选择计划日期"
            @click="openPlanDate"
          />
          <van-field v-model="planForm.planTime" label="计划时间" placeholder="如 09:30（选填）" />
          <van-field v-model="planForm.purpose" label="拜访目的" placeholder="请输入拜访目的（必填）" />
          <van-field v-model="planForm.address" label="拜访地址" placeholder="选填" />
        </van-cell-group>
        <div class="sheet-actions">
          <van-button block type="primary" round :loading="planSubmitting" @click="submitPlan">
            创建计划
          </van-button>
        </div>
      </div>
    </van-popup>

    <!-- 签到 -->
    <van-popup v-model:show="showCheckIn" position="bottom" round :style="{ maxHeight: '92vh' }">
      <div class="sheet" @click.stop>
        <h3 class="sheet-title">{{ visitForm.planId ? '拜访签到' : '现场签到' }}</h3>
        <van-cell-group inset>
          <van-field
            :model-value="visitForm.customerName"
            label="客户"
            readonly
            is-link
            placeholder="请选择客户"
            @click="openCustomerPicker('visit')"
          />
          <van-field :model-value="fmtDateTime(visitForm.visitTime)" label="拜访时间" readonly>
            <template #button>
              <van-button size="mini" plain type="primary" @click="visitForm.visitTime = nowIso()">
                当前
              </van-button>
            </template>
          </van-field>
          <van-field label="拜访方式">
            <template #input>
              <van-radio-group v-model="visitForm.visitType" direction="horizontal" class="radio-row">
                <van-radio :name="1">上门</van-radio>
                <van-radio :name="2">电话</van-radio>
                <van-radio :name="3">其他</van-radio>
              </van-radio-group>
            </template>
          </van-field>
          <van-field label="拜访结果">
            <template #input>
              <van-radio-group v-model="visitForm.result" direction="horizontal" class="radio-row">
                <van-radio :name="1">有意向</van-radio>
                <van-radio :name="2">一般</van-radio>
                <van-radio :name="3">无意向</van-radio>
              </van-radio-group>
            </template>
          </van-field>
          <van-field label="定位">
            <template #input>
              <div class="geo-row">
                <span class="geo-text">{{ geoText }}</span>
                <van-button
                  size="mini"
                  plain
                  type="primary"
                  :loading="geoStatus === 'loading'"
                  @click="locate"
                >
                  获取定位
                </van-button>
              </div>
            </template>
          </van-field>
          <van-field v-model="visitForm.location" label="拜访地点" placeholder="定位失败时可手动填写" />
          <van-field
            v-model="visitForm.content"
            label="拜访内容"
            type="textarea"
            rows="3"
            autosize
            maxlength="500"
            show-word-limit
            placeholder="请填写本次拜访内容（必填）"
          />
          <van-field v-model="visitForm.nextAction" label="下一步计划" placeholder="选填" />
          <van-field
            :model-value="visitForm.nextVisitDate"
            label="下次拜访"
            readonly
            is-link
            placeholder="选填"
            @click="openNextVisitDate"
          >
            <template #button>
              <span v-if="visitForm.nextVisitDate" class="clear-btn" @click.stop="visitForm.nextVisitDate = ''">
                清除
              </span>
            </template>
          </van-field>
        </van-cell-group>
        <div class="sheet-actions">
          <van-button block type="primary" round :loading="visitSubmitting" @click="submitVisit">
            提交签到
          </van-button>
        </div>
      </div>
    </van-popup>

    <!-- 选择客户（新建计划 / 签到共用） -->
    <van-popup v-model:show="showCustomerPicker" position="bottom" round :style="{ height: '72%' }">
      <div class="picker-sheet">
        <van-nav-bar title="选择客户" @click-left="showCustomerPicker = false">
          <template #left><van-icon name="cross" /></template>
        </van-nav-bar>
        <van-search
          v-model="customerKeyword"
          placeholder="搜索客户名称"
          show-action
          @search="searchCustomers"
          @cancel="cancelCustomerSearch"
        />
        <div class="picker-list">
          <van-loading v-if="customerLoading" size="20" class="picker-loading">加载中...</van-loading>
          <van-cell
            v-for="c in customerOptions"
            :key="String(c.id)"
            :title="c.customerName || '—'"
            :label="c.phone || c.address || c.customerCode || ''"
            is-link
            @click="pickCustomer(c)"
          />
          <van-empty
            v-if="!customerLoading && !customerOptions.length"
            image-size="60"
            description="未找到客户"
          />
        </div>
      </div>
    </van-popup>

    <!-- 日期选择 -->
    <van-popup v-model:show="showPlanDate" position="bottom" round>
      <van-date-picker
        v-model="planDateValues"
        title="选择计划日期"
        :min-date="todayDate"
        @confirm="onPlanDateConfirm"
        @cancel="showPlanDate = false"
      />
    </van-popup>
    <van-popup v-model:show="showNextVisitDate" position="bottom" round>
      <van-date-picker
        v-model="nextVisitDateValues"
        title="选择下次拜访日期"
        :min-date="todayDate"
        @confirm="onNextVisitDateConfirm"
        @cancel="showNextVisitDate = false"
      />
    </van-popup>
  </div>
</template>

<script setup lang="ts">
import { computed, onActivated, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import dayjs from 'dayjs'
import { showDialog, showToast } from 'vant'
import { api, pageRecords, pageTotal } from '@/api'
import { useUserStore } from '@/stores/user'

const route = useRoute()
const userStore = useUserStore()

const PAGE_SIZE = 10
const todayStr = () => dayjs().format('YYYY-MM-DD')
const nowIso = () => dayjs().format('YYYY-MM-DDTHH:mm:ss')
const todayDate = new Date()

const activeTab = ref(0)

const plans = ref<any[]>([])
const planPageNum = ref(1)
const planLoading = ref(false)
const planFinished = ref(false)
const planRefreshing = ref(false)
let planFetching = false

const records = ref<any[]>([])
const recordPageNum = ref(1)
const recordLoading = ref(false)
const recordFinished = ref(false)
const recordRefreshing = ref(false)
let recordFetching = false

const fmtDateTime = (v: any) =>
  v ? String(v).replace('T', ' ').slice(0, 16) : '—'

const PLAN_STATUS_TEXT: Record<number, string> = {
  0: '待执行',
  1: '执行中',
  2: '已完成',
  3: '已取消'
}
const PLAN_STATUS_TYPE: Record<number, any> = {
  0: 'warning',
  1: 'primary',
  2: 'success',
  3: 'default'
}
const RESULT_TEXT: Record<number, string> = { 1: '有意向', 2: '一般', 3: '无意向' }
const RESULT_TYPE: Record<number, any> = { 1: 'success', 2: 'primary', 3: 'danger' }

const planStatusText = (s: number) => PLAN_STATUS_TEXT[Number(s)] ?? '—'
const planStatusType = (s: number) => PLAN_STATUS_TYPE[Number(s)] || 'default'
const resultText = (r: number) => RESULT_TEXT[Number(r)] || '—'
const resultType = (r: number) => RESULT_TYPE[Number(r)] || 'default'
const canCheckIn = (plan: any) => Number(plan.status) === 0 || Number(plan.status) === 1

/* ═══ 拜访计划列表 ═══ */
const loadPlans = async () => {
  if (planFetching) return
  const sid = userStore.salesPersonId
  if (!sid) {
    planLoading.value = false
    planRefreshing.value = false
    planFinished.value = true
    return
  }
  planFetching = true
  planLoading.value = true
  try {
    const res = await api.visit.planPage({
      salesPersonId: sid,
      planDateStart: todayStr(),
      pageNum: planPageNum.value,
      pageSize: PAGE_SIZE
    })
    const rows = pageRecords(res)
    plans.value = planPageNum.value === 1 ? rows : plans.value.concat(rows)
    planFinished.value = rows.length === 0 || plans.value.length >= pageTotal(res)
    if (!planFinished.value) planPageNum.value += 1
  } catch (e: any) {
    showToast(e?.response?.data?.message || '拜访计划加载失败')
    planFinished.value = true
  } finally {
    planFetching = false
    planLoading.value = false
    planRefreshing.value = false
  }
}

const reloadPlans = () => {
  planPageNum.value = 1
  planFinished.value = false
  plans.value = []
  loadPlans()
}

const onCancelPlan = async (plan: any) => {
  const ok = await showDialog({
    title: '取消计划',
    message: `确定取消「${plan.customerName || '该客户'}」的拜访计划吗？`,
    confirmButtonText: '取消计划',
    cancelButtonText: '再想想'
  })
    .then(() => true)
    .catch(() => false)
  if (!ok) return
  try {
    await api.visit.cancelPlan(String(plan.id))
    showToast({ type: 'success', message: '计划已取消' })
    reloadPlans()
  } catch (e: any) {
    showToast(e?.response?.data?.message || '取消失败，请稍后重试')
  }
}

/* ═══ 拜访记录列表 ═══ */
const loadRecords = async () => {
  if (recordFetching) return
  const sid = userStore.salesPersonId
  if (!sid) {
    recordLoading.value = false
    recordRefreshing.value = false
    recordFinished.value = true
    return
  }
  recordFetching = true
  recordLoading.value = true
  try {
    const res = await api.visit.recordPage({
      salesPersonId: sid,
      pageNum: recordPageNum.value,
      pageSize: PAGE_SIZE
    })
    const rows = pageRecords(res)
    records.value = recordPageNum.value === 1 ? rows : records.value.concat(rows)
    recordFinished.value = rows.length === 0 || records.value.length >= pageTotal(res)
    if (!recordFinished.value) recordPageNum.value += 1
  } catch (e: any) {
    showToast(e?.response?.data?.message || '拜访记录加载失败')
    recordFinished.value = true
  } finally {
    recordFetching = false
    recordLoading.value = false
    recordRefreshing.value = false
  }
}

const reloadRecords = () => {
  recordPageNum.value = 1
  recordFinished.value = false
  records.value = []
  loadRecords()
}

const onTabChange = (name: any) => {
  if (Number(name) === 1 && !records.value.length && !recordFetching) {
    recordPageNum.value = 1
    recordFinished.value = false
    loadRecords()
  }
}

/* ═══ 新建计划 ═══ */
const emptyPlanForm = () => ({
  // 雪花 ID 全程字符串，禁止 Number()
  customerId: '',
  customerName: '',
  planDate: todayStr(),
  planTime: '',
  purpose: '',
  address: ''
})
const planForm = ref(emptyPlanForm())
const showPlanForm = ref(false)
const planSubmitting = ref(false)
const showPlanDate = ref(false)
const planDateValues = ref<any[]>(todayStr().split('-'))

const openPlanForm = () => {
  planForm.value = emptyPlanForm()
  planDateValues.value = todayStr().split('-')
  showPlanForm.value = true
}

const openPlanDate = () => {
  planDateValues.value = (planForm.value.planDate || todayStr()).split('-')
  showPlanDate.value = true
}
const onPlanDateConfirm = (payload: any) => {
  const values = payload?.selectedValues || planDateValues.value
  planForm.value.planDate = Array.isArray(values) ? values.join('-') : String(values)
  showPlanDate.value = false
}

const submitPlan = async () => {
  if (!planForm.value.customerId) {
    showToast('请选择客户')
    return
  }
  if (!planForm.value.planDate) {
    showToast('请选择计划日期')
    return
  }
  if (!planForm.value.purpose.trim()) {
    showToast('请填写拜访目的')
    return
  }
  if (!userStore.salesPersonId) {
    showToast('用户信息加载中，请稍后重试')
    return
  }
  planSubmitting.value = true
  try {
    await api.visit.createPlan({
      customerId: planForm.value.customerId,
      customerName: planForm.value.customerName,
      salesPersonId: userStore.salesPersonId,
      salesPersonName: userStore.user?.nickname || undefined,
      planDate: planForm.value.planDate,
      planTime: planForm.value.planTime.trim() || undefined,
      purpose: planForm.value.purpose.trim(),
      address: planForm.value.address.trim() || undefined,
      status: 0
    })
    showToast({ type: 'success', message: '拜访计划已创建' })
    showPlanForm.value = false
    reloadPlans()
  } catch (e: any) {
    showToast(e?.response?.data?.message || '创建失败，请稍后重试')
  } finally {
    planSubmitting.value = false
  }
}

/* ═══ 签到 ═══ */
const emptyVisitForm = () => ({
  planId: '',
  customerId: '',
  customerName: '',
  visitTime: nowIso(),
  visitType: 1,
  result: 1,
  location: '',
  longitude: null as number | null,
  latitude: null as number | null,
  content: '',
  nextAction: '',
  nextVisitDate: ''
})
const visitForm = ref(emptyVisitForm())
const showCheckIn = ref(false)
const visitSubmitting = ref(false)
const showNextVisitDate = ref(false)
const nextVisitDateValues = ref<any[]>(todayStr().split('-'))
const geoStatus = ref<'idle' | 'loading' | 'ok' | 'fail'>('idle')

const geoText = computed(() => {
  if (geoStatus.value === 'loading') return '定位中…'
  if (visitForm.value.longitude != null && visitForm.value.latitude != null) {
    return `${visitForm.value.longitude}, ${visitForm.value.latitude}`
  }
  return '未获取（可手动填写地点）'
})

const locate = () => {
  if (!('geolocation' in navigator)) {
    geoStatus.value = 'fail'
    showToast('定位失败，可手动填写地点')
    return
  }
  geoStatus.value = 'loading'
  navigator.geolocation.getCurrentPosition(
    (pos) => {
      const lng = Number(pos.coords.longitude.toFixed(6))
      const lat = Number(pos.coords.latitude.toFixed(6))
      visitForm.value.longitude = lng
      visitForm.value.latitude = lat
      if (!visitForm.value.location) visitForm.value.location = `${lng}, ${lat}`
      geoStatus.value = 'ok'
    },
    () => {
      // 定位失败只提示，不阻塞签到提交
      geoStatus.value = 'fail'
      showToast('定位失败，可手动填写地点')
    },
    { enableHighAccuracy: true, timeout: 8000, maximumAge: 60000 }
  )
}

const openCheckIn = (plan?: any) => {
  if (plan) {
    visitForm.value = {
      ...emptyVisitForm(),
      planId: plan.id != null ? String(plan.id) : '',
      customerId: plan.customerId != null ? String(plan.customerId) : '',
      customerName: plan.customerName || '',
      location: plan.address || ''
    }
  } else {
    visitForm.value = emptyVisitForm()
  }
  geoStatus.value = 'idle'
  showCheckIn.value = true
  locate()
}

const openNextVisitDate = () => {
  nextVisitDateValues.value = (visitForm.value.nextVisitDate || todayStr()).split('-')
  showNextVisitDate.value = true
}
const onNextVisitDateConfirm = (payload: any) => {
  const values = payload?.selectedValues || nextVisitDateValues.value
  visitForm.value.nextVisitDate = Array.isArray(values) ? values.join('-') : String(values)
  showNextVisitDate.value = false
}

const submitVisit = async () => {
  if (!visitForm.value.customerId) {
    showToast('请选择客户')
    return
  }
  if (!visitForm.value.content.trim()) {
    showToast('请填写拜访内容')
    return
  }
  if (!userStore.salesPersonId) {
    showToast('用户信息加载中，请稍后重试')
    return
  }
  visitSubmitting.value = true
  try {
    await api.visit.createRecord({
      planId: visitForm.value.planId || undefined,
      customerId: visitForm.value.customerId,
      customerName: visitForm.value.customerName,
      salesPersonId: userStore.salesPersonId,
      salesPersonName: userStore.user?.nickname || undefined,
      visitTime: visitForm.value.visitTime,
      visitType: visitForm.value.visitType,
      location: visitForm.value.location.trim() || undefined,
      longitude: visitForm.value.longitude ?? undefined,
      latitude: visitForm.value.latitude ?? undefined,
      content: visitForm.value.content.trim(),
      result: visitForm.value.result,
      nextAction: visitForm.value.nextAction.trim() || undefined,
      nextVisitDate: visitForm.value.nextVisitDate || undefined
    })
    showToast({ type: 'success', message: '签到成功' })
    showCheckIn.value = false
    reloadPlans()
    recordPageNum.value = 1
    recordFinished.value = false
    records.value = []
    loadRecords()
  } catch (e: any) {
    showToast(e?.response?.data?.message || '签到失败，请稍后重试')
  } finally {
    visitSubmitting.value = false
  }
}

/* ═══ 客户选择 ═══ */
const showCustomerPicker = ref(false)
const customerKeyword = ref('')
const customerOptions = ref<any[]>([])
const customerLoading = ref(false)
const customerPickerTarget = ref<'plan' | 'visit'>('plan')

const searchCustomers = async () => {
  customerLoading.value = true
  try {
    // 拜访挂 CRM 客户：默认查客户池（含公海/未分配），不按 salesPersonId 收窄
    const res = await api.customer.page({
      keyword: customerKeyword.value.trim() || undefined,
      pageNum: 1,
      pageSize: 20
    })
    customerOptions.value = pageRecords(res)
  } catch (e: any) {
    customerOptions.value = []
    if (e?.response?.status === 403) {
      showToast('没有 CRM 客户查看权限')
    } else {
      showToast(e?.response?.data?.message || '客户加载失败')
    }
  } finally {
    customerLoading.value = false
  }
}

const cancelCustomerSearch = () => {
  customerKeyword.value = ''
  searchCustomers()
}

const openCustomerPicker = (target: 'plan' | 'visit') => {
  customerPickerTarget.value = target
  customerKeyword.value = ''
  customerOptions.value = []
  showCustomerPicker.value = true
  searchCustomers()
}

const pickCustomer = (c: any) => {
  const id = c?.id != null ? String(c.id) : ''
  if (!id) return
  const name = c.customerName || ''
  if (customerPickerTarget.value === 'plan') {
    planForm.value.customerId = id
    planForm.value.customerName = name
    if (!planForm.value.address && c.address) planForm.value.address = c.address
  } else {
    visitForm.value.customerId = id
    visitForm.value.customerName = name
    if (!visitForm.value.location && c.address) visitForm.value.location = c.address
  }
  showCustomerPicker.value = false
}

/* ═══ 从客户详情带入（/visit?customerId=&customerName=） ═══ */
const handledQuery = ref('')
const openFromQuery = () => {
  const cid = typeof route.query.customerId === 'string' ? route.query.customerId : ''
  if (!cid) return
  const name = typeof route.query.customerName === 'string' ? route.query.customerName : ''
  const key = `${cid}|${name}`
  if (handledQuery.value === key) return
  handledQuery.value = key
  visitForm.value = {
    ...emptyVisitForm(),
    customerId: cid,
    customerName: name
  }
  geoStatus.value = 'idle'
  showCheckIn.value = true
  locate()
}

onMounted(() => {
  if (userStore.salesPersonId) reloadPlans()
  openFromQuery()
})

onActivated(() => {
  openFromQuery()
})

watch(
  () => userStore.salesPersonId,
  (sid) => {
    if (!sid) return
    reloadPlans()
    if (activeTab.value === 1) reloadRecords()
  }
)
</script>

<style scoped lang="scss">
.page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 16px;
}

.toolbar {
  display: flex;
  gap: 10px;
  padding: 10px 12px;
  background: var(--surface);
  border-bottom: 1px solid var(--border-subtle);
}

.card-list {
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.card {
  background: var(--surface);
  border-radius: var(--radius-lg);
  padding: 14px;
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.04);

  .card-head {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 8px;
  }

  .name {
    flex: 1;
    min-width: 0;
    font-size: 15px;
    font-weight: 600;
    color: var(--text-1);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .meta {
    display: flex;
    align-items: center;
    gap: 4px;
    margin: 8px 0 0;
    font-size: 13px;
    color: var(--text-2);
    word-break: break-all;
  }

  .content {
    margin: 10px 0 0;
    padding-top: 8px;
    border-top: 1px solid var(--border-subtle);
    font-size: 14px;
    line-height: 1.6;
    color: var(--text-1);
    white-space: pre-wrap;
    word-break: break-word;
  }

  .card-actions {
    display: flex;
    justify-content: flex-end;
    gap: 10px;
    margin-top: 12px;
  }
}

.sheet {
  max-height: 92vh;
  overflow-y: auto;
  padding: 18px 0 calc(18px + env(safe-area-inset-bottom, 0px));

  .sheet-title {
    margin: 0 16px 14px;
    font-size: 17px;
    font-weight: 600;
    color: var(--text-1);
    text-align: center;
  }

  .sheet-actions {
    margin: 18px 16px 0;
  }
}

.radio-row {
  flex-wrap: wrap;
  gap: 8px 14px;
}

.geo-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  width: 100%;

  .geo-text {
    flex: 1;
    min-width: 0;
    font-size: 13px;
    color: var(--text-2);
    word-break: break-all;
  }
}

.clear-btn {
  font-size: 13px;
  color: var(--brand-500);
}

.picker-sheet {
  height: 100%;
  display: flex;
  flex-direction: column;
}

.picker-list {
  flex: 1;
  overflow-y: auto;
}

.picker-loading {
  display: flex;
  justify-content: center;
  padding: 24px 0;
}
</style>
