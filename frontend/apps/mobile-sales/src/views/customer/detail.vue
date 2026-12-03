<template>
  <div class="page">
    <van-nav-bar title="客户详情" left-arrow @click-left="router.back()" />

    <div v-if="loading && !customer" class="loading-box">
      <van-loading size="24">加载中...</van-loading>
    </div>

    <van-empty v-else-if="!customer" :description="errorText || '客户不存在或无权查看'" />

    <div v-else class="body">
      <div class="header">
        <div class="name-row">
          <h2>{{ customer.customerName || '—' }}</h2>
          <van-tag v-if="customer.customerLevelDesc" type="warning">
            {{ customer.customerLevelDesc }}
          </van-tag>
          <van-tag :type="Number(customer.status) === 1 ? 'success' : 'default'">
            {{ customer.statusDesc || (Number(customer.status) === 1 ? '正常' : '停用') }}
          </van-tag>
        </div>
        <p class="code">客户编码：{{ customer.customerCode || '—' }}</p>
      </div>

      <van-cell-group inset title="基本信息">
        <van-cell title="客户名称" :value="dash(customer.customerName)" />
        <van-cell title="客户编码" :value="dash(customer.customerCode)" />
        <van-cell title="客户等级" :value="dash(customer.customerLevelDesc)" />
        <van-cell title="客户状态" :value="dash(customer.statusDesc)" />
        <van-cell title="负责人" :value="customer.salesPersonName || '公海客户'" />
        <van-cell
          title="客户来源"
          :value="Number(customer.acquisitionType) === 2 ? '公海回捞' : '新客'"
        />
        <van-cell
          v-if="Number(customer.reclaimCount) > 0"
          title="回捞次数"
          :value="String(customer.reclaimCount)"
        />
        <van-cell title="联系电话" :value="dash(customer.phone)" />
        <van-cell title="客户地址" :value="dash(customer.address)" />
      </van-cell-group>

      <van-cell-group inset title="交易概况">
        <van-grid :column-num="3" :border="false" class="stat-grid">
          <van-grid-item>
            <div class="stat-value">{{ customer.tradeCount ?? 0 }}</div>
            <div class="stat-label">成交笔数</div>
          </van-grid-item>
          <van-grid-item>
            <div class="stat-value">{{ money(customer.tradeAmount) }}</div>
            <div class="stat-label">成交金额</div>
          </van-grid-item>
          <van-grid-item>
            <div class="stat-value debt">{{ money(customer.currentDebt) }}</div>
            <div class="stat-label">当前欠款</div>
          </van-grid-item>
        </van-grid>
      </van-cell-group>

      <div class="actions">
        <van-button
          v-if="customer.phone"
          type="primary"
          icon="phone-o"
          round
          aria-label="拨打电话"
          @click="callCustomer"
        >
          拨打电话
        </van-button>
        <van-button plain type="primary" icon="location-o" round aria-label="拜访签到" @click="goVisit">
          拜访签到
        </van-button>
        <van-button plain type="primary" icon="edit" round aria-label="新增跟进" @click="goFollowUp">
          新增跟进
        </van-button>
        <van-button
          v-if="mdPartnerId"
          plain
          type="primary"
          icon="orders-o"
          round
          aria-label="订单记录"
          @click="goOrders"
        >
          订单记录
        </van-button>
      </div>

      <div class="section-head">
        <h3>最近订单</h3>
        <span v-if="mdPartnerId" class="link" @click="goOrderList">全部</span>
      </div>
      <van-cell-group inset>
        <van-cell
          v-for="o in orders"
          :key="String(o.id)"
          :title="o.orderNo || '—'"
          :label="`${fmtDate(o.orderDate)} · ${o.statusName || '—'}`"
          is-link
          @click="router.push(`/order/${o.id}`)"
        >
          <template #value>
            <span class="amount">¥{{ money(o.billAmount) }}</span>
          </template>
        </van-cell>
        <van-cell
          v-if="!orders.length"
          :title="mdPartnerId ? '暂无订单记录' : '该客户尚未关联交易档案'"
        />
      </van-cell-group>

      <div class="section-head">
        <h3>跟进历史</h3>
      </div>
      <van-cell-group inset>
        <div v-for="f in followUps" :key="String(f.id)" class="follow-item">
          <div class="follow-head">
            <div class="follow-tags">
              <van-tag type="primary">{{ f.followUpTypeDesc || typeText(f.followUpType) }}</van-tag>
              <van-tag :type="resultType(f.followUpResult)">
                {{ f.followUpResultDesc || resultText(f.followUpResult) }}
              </van-tag>
            </div>
            <span class="follow-date">{{ fmtDate(f.followUpDate || f.createdAt) }}</span>
          </div>
          <p class="follow-content">{{ f.content || '—' }}</p>
          <p v-if="f.nextAction" class="follow-meta">下一步：{{ f.nextAction }}</p>
          <p v-if="f.nextFollowUpDate" class="follow-meta">
            下次跟进：{{ fmtDate(f.nextFollowUpDate) }}
          </p>
          <p v-if="f.salesPersonName" class="follow-meta">跟进人：{{ f.salesPersonName }}</p>
        </div>
        <van-cell v-if="!followUps.length" title="暂无跟进记录" />
      </van-cell-group>

      <van-cell-group v-if="customer.remark" inset title="备注">
        <van-cell>
          <div class="remark">{{ customer.remark }}</div>
        </van-cell>
      </van-cell-group>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onActivated, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showToast } from 'vant'
import { api, pageRecords, unwrap } from '@/api'

const route = useRoute()
const router = useRouter()
/** 雪花 ID 全程字符串；keep-alive 下切换客户也要跟着 route 变 */
const id = computed(() => String(route.params.id ?? ''))

const customer = ref<any>(null)
const orders = ref<any[]>([])
const followUps = ref<any[]>([])
const loading = ref(false)
const errorText = ref('')

/** CRM 客户 → ERP 往来单位（biz_party）的关联字段；有值才查 ERP 订单 */
const mdPartnerId = computed(() => {
  const v = customer.value?.mdPartnerId
  return v != null && v !== '' ? String(v) : ''
})

const dash = (v: any) => (v === null || v === undefined || v === '' ? '—' : String(v))
const money = (v: any) => {
  if (v === null || v === undefined || v === '') return '0.00'
  const n = Number(v)
  return Number.isFinite(n)
    ? n.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
    : '0.00'
}
const fmtDate = (v: any) => (v ? String(v).replace('T', ' ').slice(0, 10) : '—')

const TYPE_TEXT: Record<number, string> = { 1: '电话', 2: '拜访', 3: '邮件', 4: '微信', 5: '其他' }
const RESULT_TEXT: Record<number, string> = { 1: '有意向', 2: '无意向', 3: '待跟进' }
const typeText = (v: any) => TYPE_TEXT[Number(v)] || '—'
const resultText = (v: any) => RESULT_TEXT[Number(v)] || '—'
const resultType = (v: any): any => {
  const n = Number(v)
  return n === 1 ? 'success' : n === 2 ? 'danger' : 'warning'
}

const load = async () => {
  if (!id.value) return
  loading.value = true
  errorText.value = ''
  try {
    const res = await api.customer.getDetail(id.value)
    customer.value = unwrap(res) || null
  } catch (e: any) {
    customer.value = null
    if (e?.response?.status === 403) {
      errorText.value = '没有 CRM 客户查看权限'
      showToast(errorText.value)
    } else {
      showToast(e?.response?.status === 404 ? '客户不存在' : e?.response?.data?.message || '客户加载失败')
    }
    loading.value = false
    return
  }
  loading.value = false

  if (!customer.value) return

  // 订单属于 ERP：必须用 mdPartnerId 关联，未关联就明确提示，不拿 CRM id 查
  if (mdPartnerId.value) {
    try {
      const res = await api.order.page({
        customerId: mdPartnerId.value,
        pageNum: 1,
        pageSize: 5
      })
      orders.value = pageRecords(res)
    } catch {
      orders.value = []
    }
  } else {
    orders.value = []
  }

  try {
    const res = await api.customer.getFollowUps(id.value)
    followUps.value = Array.isArray(unwrap(res)) ? unwrap(res) : []
  } catch (e: any) {
    followUps.value = []
    if (e?.response?.status === 403) showToast('没有 CRM 客户查看权限')
  }
}

const callCustomer = () => {
  const phone = customer.value?.phone
  if (phone) window.location.href = `tel:${phone}`
}

/** 拜访挂 CRM 客户：带上 CRM id 与名称预填签到表单 */
const goVisit = () => {
  if (!id.value) return
  router.push({
    path: '/visit',
    query: {
      customerId: id.value,
      customerName: customer.value?.customerName || ''
    }
  })
}

const goFollowUp = () => {
  if (!id.value) return
  router.push(`/customer/${id.value}/follow-up`)
}

const goOrders = () => router.push('/order')
const goOrderList = () => router.push('/order')

onActivated(load)
</script>

<style scoped lang="scss">
.page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 24px;
}

.loading-box {
  padding: 80px 0;
  text-align: center;
}

.header {
  background: var(--surface);
  padding: 18px 16px 16px;
  border-bottom: 1px solid var(--border-subtle);

  .name-row {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;

    h2 {
      margin: 0;
      font-size: 20px;
      color: var(--text-1);
    }
  }

  .code {
    margin: 8px 0 0;
    font-size: 13px;
    color: var(--text-2);
  }
}

.stat-grid {
  .stat-value {
    font-size: 16px;
    font-weight: 600;
    color: var(--text-1);

    &.debt {
      color: var(--danger-500);
    }
  }

  .stat-label {
    margin-top: 2px;
    font-size: 12px;
    color: var(--text-2);
  }
}

.actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  padding: 16px 12px 0;

  :deep(.van-button) {
    flex: 1 1 calc(50% - 5px);
  }
}

.section-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 18px 16px 8px;

  h3 {
    margin: 0;
    font-size: 15px;
    color: var(--text-1);
  }

  .link {
    font-size: 13px;
    color: var(--brand-500);
  }
}

.amount {
  color: var(--danger-500);
  font-weight: 600;
}

.follow-item {
  padding: 12px 16px;
  border-bottom: 1px solid var(--border-subtle);

  &:last-child {
    border-bottom: none;
  }

  .follow-head {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 8px;
  }

  .follow-tags {
    display: flex;
    gap: 6px;
  }

  .follow-date {
    flex-shrink: 0;
    font-size: 12px;
    color: var(--text-4);
  }

  .follow-content {
    margin: 8px 0 0;
    font-size: 14px;
    line-height: 1.6;
    color: var(--text-1);
    white-space: pre-wrap;
    word-break: break-word;
  }

  .follow-meta {
    margin: 6px 0 0;
    font-size: 12px;
    color: var(--text-2);
  }
}

.remark {
  padding: 8px 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--text-2);
}
</style>
