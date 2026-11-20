<template>
  <div class="customer-detail-page">
    <van-nav-bar title="客户详情" left-arrow @click-left="goBack" />

    <van-loading v-if="loading && !customerDetail" class="loading-box" vertical>加载中...</van-loading>

    <van-empty v-else-if="!customerDetail" description="客户不存在或无权查看" />

    <div v-else class="detail-content">
      <div class="customer-header">
        <div class="customer-basic">
          <div class="customer-name">{{ customerDetail.name }}</div>
          <div class="tags">
            <van-tag v-if="customerDetail.gradeName" type="warning">{{ customerDetail.gradeName }}</van-tag>
            <van-tag :type="customerDetail.statusLabel === '停用' ? 'default' : 'success'">
              {{ customerDetail.statusLabel }}
            </van-tag>
          </div>
          <p class="code">客户编码：{{ customerDetail.code }}</p>
        </div>
        <van-icon
          v-if="customerDetail.phone !== '—'"
          name="phone-o"
          size="24"
          color="#2f6bff"
          @click="callCustomer"
        />
      </div>

      <van-cell-group inset title="基本信息">
        <van-cell title="客户名称" :value="customerDetail.name" />
        <van-cell title="客户编码" :value="customerDetail.code" />
        <van-cell title="所属分类" :value="customerDetail.categoryName" />
        <van-cell title="客户等级" :value="customerDetail.gradeName" />
        <van-cell title="负责人" :value="customerDetail.handlerName" />
      </van-cell-group>

      <van-cell-group inset title="联系信息">
        <van-cell title="联系人" :value="customerDetail.contact" />
        <van-cell title="联系电话" :value="customerDetail.phone" is-link @click="callCustomer" />
        <van-cell title="电子邮箱" :value="customerDetail.email" />
        <van-cell title="公司地址" :value="customerDetail.address" />
      </van-cell-group>

      <van-cell-group inset title="业务数据">
        <van-grid :column-num="3" :border="false">
          <van-grid-item>
            <div class="stat-value debt">{{ customerDetail.debt }}</div>
            <div class="stat-label">当前欠款</div>
          </van-grid-item>
          <van-grid-item>
            <div class="stat-value">{{ customerDetail.creditLimit }}</div>
            <div class="stat-label">信用额度</div>
          </van-grid-item>
          <van-grid-item>
            <div class="stat-value">{{ customerDetail.availableCredit }}</div>
            <div class="stat-label">可用信用</div>
          </van-grid-item>
        </van-grid>
      </van-cell-group>

      <van-cell-group inset title="最近订单">
        <van-cell
          v-for="order in recentOrders"
          :key="order.id"
          :title="order.orderNo"
          :label="`${order.orderDate} · ${order.statusName}`"
          is-link
          @click="goOrderDetail(order)"
        >
          <template #value>
            <div class="order-amount">{{ order.amount }}</div>
          </template>
        </van-cell>
        <van-cell v-if="!recentOrders.length" title="暂无订单" />
      </van-cell-group>
    </div>

    <van-action-bar v-if="customerDetail">
      <van-action-bar-button
        type="primary"
        :text="customerDetail.phone === '—' ? '暂无电话' : '拨打电话'"
        icon="phone-o"
        :disabled="customerDetail.phone === '—'"
        @click="callCustomer"
      />
      <van-action-bar-button type="warning" text="订单记录" icon="orders-o" @click="router.push('/order')" />
    </van-action-bar>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { showToast } from 'vant'
import { api, pageRecords, unwrap } from '@/api'

const router = useRouter()
const route = useRoute()

const customerDetail = ref<any>(null)
const recentOrders = ref<any[]>([])
const loading = ref(false)

/**
 * 2026-11-20：客户主数据改接 ERP 客户档案（biz_party）。
 * 外链同步平台写的是 biz_party，`/crm/customer/{id}` 与 `/crm/customer/{id}/orders`
 * 在同步数据下取不到记录，因此本页改为：
 *   · 客户主体 → `GET /api/erp/md/customer/{id}`
 *   · 最近订单 → `GET /api/erp/sale/order/page?customerId=`
 * 跟进记录（crm_customer_follow_up）当前无同步数据，且 CRM 客户 ID 与 ERP 客户 ID 不同域，
 * 故本页不再提供“添加跟进”，避免把 ERP 客户 ID 写进 CRM 跟进表产生孤儿记录。
 */

const dash = (v: any) => (v === null || v === undefined || v === '' ? '—' : String(v))

const formatMoney = (v: any) => {
  const n = Number(v)
  return Number.isFinite(n)
    ? `¥${n.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`
    : '¥0.00'
}

const loadDetail = async () => {
  const id = String(route.params.id)
  loading.value = true
  try {
    const res = await api.mdCustomer.detail(id)
    const c: any = unwrap(res)
    if (!c) {
      customerDetail.value = null
      return
    }
    customerDetail.value = {
      id: String(c.id ?? ''),
      name: dash(c.partnerName),
      code: dash(c.partnerCode),
      categoryName: dash(c.categoryName),
      gradeName: dash(c.gradeName),
      handlerName: dash(c.defaultHandlerName),
      contact: dash(c.contactPerson),
      phone: dash(c.phone || c.contactPhone),
      email: dash(c.email),
      address: dash(c.address),
      statusLabel: c.statusDesc || '正常',
      debt: formatMoney(c.currentDebt),
      creditLimit: formatMoney(c.creditLimit),
      availableCredit: formatMoney(c.availableCredit)
    }
  } catch (e: any) {
    console.warn('[移动端客户详情] 加载失败', e)
    showToast(e?.response?.data?.message || '客户加载失败')
    customerDetail.value = null
  } finally {
    loading.value = false
  }

  try {
    const res = await api.order.getList({ customerId: id, pageNum: 1, pageSize: 5 })
    recentOrders.value = pageRecords(res).map((o: any) => ({
      id: String(o.id ?? ''),
      orderNo: dash(o.orderNo),
      orderDate: dash(o.orderDate),
      statusName: dash(o.statusName),
      amount: formatMoney(o.billAmount ?? o.totalAmount ?? o.amount)
    }))
  } catch (e) {
    console.warn('[移动端客户详情] 订单加载失败', e)
    recentOrders.value = []
  }
}

onMounted(loadDetail)

const goBack = () => router.back()

const callCustomer = () => {
  const phone = customerDetail.value?.phone
  if (phone && phone !== '—') window.location.href = `tel:${phone}`
}

const goOrderDetail = (order: any) => {
  router.push(`/order/${order.id}`)
}
</script>

<style scoped lang="scss">
.customer-detail-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
  padding-bottom: calc(72px + env(safe-area-inset-bottom, 0px));
}

.loading-box {
  padding: 80px 0;
  text-align: center;
}

.customer-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  background: #fff;
  padding: 18px 16px;
  margin-bottom: 12px;

  .customer-basic {
    flex: 1;
    min-width: 0;
  }

  .customer-name {
    font-size: 20px;
    font-weight: 600;
    color: var(--text-1, #0f172a);
  }

  .tags {
    display: flex;
    gap: 6px;
    margin-top: 8px;
  }

  .code {
    margin: 8px 0 0;
    font-size: 13px;
    color: var(--text-3, #64748b);
  }
}

.stat-value {
  font-size: 16px;
  font-weight: 600;
  color: var(--text-1, #0f172a);

  &.debt {
    color: #ee0a24;
  }
}

.stat-label {
  margin-top: 2px;
  font-size: 12px;
  color: var(--text-3, #64748b);
}

.order-amount {
  font-weight: 600;
  color: #ee0a24;
}
</style>
