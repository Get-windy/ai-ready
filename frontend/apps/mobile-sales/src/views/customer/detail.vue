<template>
  <div class="page">
    <van-nav-bar title="客户详情" left-arrow @click-left="router.back()" />

    <div v-if="loading && !customer" class="loading-box">
      <van-loading size="24">加载中...</van-loading>
    </div>

    <van-empty v-else-if="!customer" description="客户不存在或无权查看" />

    <div v-else class="body">
      <div class="header">
        <div class="name-row">
          <h2>{{ customer.partnerName || '—' }}</h2>
          <van-tag v-if="customer.gradeName" type="warning">{{ customer.gradeName }}</van-tag>
          <van-tag :type="customer.statusDesc === '停用' ? 'default' : 'success'">
            {{ customer.statusDesc || '正常' }}
          </van-tag>
        </div>
        <p class="code">客户编码：{{ customer.partnerCode || '—' }}</p>
      </div>

      <van-cell-group inset title="基本信息">
        <van-cell title="客户名称" :value="dash(customer.partnerName)" />
        <van-cell title="客户编码" :value="dash(customer.partnerCode)" />
        <van-cell title="所属分类" :value="dash(customer.categoryName)" />
        <van-cell title="客户等级" :value="dash(customer.gradeName)" />
        <van-cell title="负责人" :value="dash(customer.defaultHandlerName)" />
        <van-cell title="联系人" :value="dash(customer.contactPerson)" />
        <van-cell title="联系电话" :value="dash(customer.contactPhone || customer.phone)" />
        <van-cell title="电子邮箱" :value="dash(customer.email)" />
        <van-cell title="客户地址" :value="dash(customer.address)" />
      </van-cell-group>

      <van-cell-group inset title="业务数据">
        <van-grid :column-num="2" :border="false" class="stat-grid">
          <van-grid-item>
            <div class="stat-value debt">{{ money(customer.currentDebt) }}</div>
            <div class="stat-label">当前欠款</div>
          </van-grid-item>
          <van-grid-item>
            <div class="stat-value">{{ money(customer.creditLimit) }}</div>
            <div class="stat-label">信用额度</div>
          </van-grid-item>
          <van-grid-item>
            <div class="stat-value">{{ money(customer.availableCredit) }}</div>
            <div class="stat-label">可用信用</div>
          </van-grid-item>
          <van-grid-item>
            <div class="stat-value">{{ settleText(customer.settleType) }}</div>
            <div class="stat-label">结算方式</div>
          </van-grid-item>
        </van-grid>
      </van-cell-group>

      <div class="actions">
        <van-button
          v-if="customer.phone || customer.contactPhone"
          type="primary"
          icon="phone-o"
          round
          @click="callCustomer"
        >
          拨打电话
        </van-button>
        <van-button plain type="primary" icon="orders-o" round @click="goOrders">
          订单记录
        </van-button>
      </div>

      <div class="section-head">
        <h3>最近订单</h3>
        <span class="link" @click="goOrderList">全部</span>
      </div>
      <van-cell-group inset>
        <van-cell
          v-for="o in orders"
          :key="o.id"
          :title="o.orderNo || '—'"
          :label="`${fmtDate(o.orderDate)} · ${o.statusName || '—'}`"
          is-link
          @click="router.push(`/order/${o.id}`)"
        >
          <template #value>
            <span class="amount">¥{{ money(o.billAmount) }}</span>
          </template>
        </van-cell>
        <van-cell v-if="!orders.length" title="暂无订单记录" />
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
import { onActivated, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showToast } from 'vant'
import { api, pageRecords, unwrap } from '@/api'

const route = useRoute()
const router = useRouter()
const id = String(route.params.id ?? '')

const customer = ref<any>(null)
const orders = ref<any[]>([])
const loading = ref(false)

const dash = (v: any) => (v === null || v === undefined || v === '' ? '—' : String(v))
const money = (v: any) => {
  if (v === null || v === undefined || v === '') return '0.00'
  const n = Number(v)
  return Number.isFinite(n)
    ? n.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
    : '0.00'
}
const fmtDate = (v: any) => (v ? String(v).slice(0, 10) : '—')
/** biz_party.settle_type: 1 挂账 / 0 现结（后端 resolveSettleType 注释） */
const settleText = (v: any) => (Number(v) === 1 ? '挂账' : Number(v) === 0 ? '现结' : '—')

const load = async () => {
  if (!id) return
  loading.value = true
  try {
    const res = await api.mdCustomer.detail(id)
    customer.value = unwrap(res) || null
  } catch (e: any) {
    customer.value = null
    showToast(e?.response?.data?.message || '客户加载失败')
  } finally {
    loading.value = false
  }
  try {
    const res = await api.order.page({ customerId: id, pageNum: 1, pageSize: 5 })
    orders.value = pageRecords(res)
  } catch {
    orders.value = []
  }
}

const callCustomer = () => {
  const phone = customer.value?.phone || customer.value?.contactPhone
  if (phone) window.location.href = `tel:${phone}`
}

const goOrders = () => router.push('/order')
const goOrderList = () => router.push('/order')

onActivated(load)
</script>

<style scoped lang="scss">
.page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
  padding-bottom: 24px;
}

.loading-box {
  padding: 80px 0;
  text-align: center;
}

.header {
  background: #fff;
  padding: 18px 16px 16px;
  border-bottom: 1px solid var(--border-subtle, #eef2f7);

  .name-row {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;

    h2 {
      margin: 0;
      font-size: 20px;
      color: var(--text-1, #0f172a);
    }
  }

  .code {
    margin: 8px 0 0;
    font-size: 13px;
    color: var(--text-2, #475569);
  }
}

.stat-grid {
  .stat-value {
    font-size: 17px;
    font-weight: 600;
    color: var(--text-1, #0f172a);

    &.debt {
      color: #ee0a24;
    }
  }

  .stat-label {
    margin-top: 2px;
    font-size: 12px;
    color: var(--text-2, #475569);
  }
}

.actions {
  display: flex;
  gap: 10px;
  padding: 16px 12px 0;

  :deep(.van-button) {
    flex: 1;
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
    color: var(--text-1, #0f172a);
  }

  .link {
    font-size: 13px;
    color: var(--brand-500, #2f6bff);
  }
}

.amount {
  color: #ee0a24;
  font-weight: 600;
}

.remark {
  padding: 8px 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--text-2, #475569);
}
</style>
