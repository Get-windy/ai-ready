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
        <!-- 可点击图标：补 role/tabindex/aria-label，键盘可操作 -->
        <van-icon
          v-if="customerDetail.phone !== '—'"
          name="phone-o"
          size="24"
          color="var(--brand-500)"
          role="button"
          tabindex="0"
          aria-label="拨打电话"
          @click="callCustomer"
          @keyup.enter="callCustomer"
        />
      </div>

      <van-cell-group inset title="基本信息">
        <van-cell title="客户名称" :value="customerDetail.name" />
        <van-cell title="客户编码" :value="customerDetail.code" />
        <van-cell title="所属分类" :value="customerDetail.categoryName" />
        <van-cell title="客户等级" :value="customerDetail.gradeName" />
        <van-cell title="负责人" :value="customerDetail.handlerName" />
        <van-cell title="备注" :value="customerDetail.remark" />
      </van-cell-group>

      <!--
        只展示「主联系人」字段（MdCustomerVO.contactPerson/contactPhone/address）。
        biz_party_contact 里还有多个网点/联系人，但移动端不拉全量列表冒充该客户联系人。
      -->
      <van-cell-group inset title="主联系人">
        <van-cell title="联系人" :value="customerDetail.contact" />
        <van-cell title="联系电话" :value="customerDetail.contactPhone" is-link @click="callCustomer" />
        <van-cell
          v-if="customerDetail.contactPhone === '—' && customerDetail.phone !== '—'"
          title="客户电话"
          :value="customerDetail.phone"
          is-link
          @click="callCustomer"
        />
        <van-cell title="电子邮箱" :value="customerDetail.email" />
        <van-cell title="联系地址" :value="customerDetail.address" />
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

      <!--
        ERP 客户跟进只有新增接口（POST /api/erp/md/customer/{id}/follow），
        没有历史查询接口；这里如实提示，不拼假列表。新增入口在底部 action bar。
      -->
      <van-cell-group inset title="跟进记录">
        <van-cell
          icon="notes-o"
          title="历史跟进请在 PC 端查看"
          label="移动端暂未开放跟进历史查询（后端仅提供新增跟进接口），完整记录请到 PC 管理端客户详情查看。"
        />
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
      <van-action-bar-button type="primary" text="新增跟进" icon="edit" @click="router.push(`/customer/${customerDetail.id}/follow-up`)" />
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
 *   · 客户主体 → `GET /api/erp/md/customer/{id}`（MdCustomerVO）
 *   · 最近订单 → `GET /api/erp/sale/order/page?customerId=`
 *   · 新增跟进 → `POST /api/erp/md/customer/{id}/follow`
 * 联系人只取 MdCustomerVO 的主联系人字段；跟进历史后端没有查询接口，
 * 页面只做明确提示，不伪造列表，也不引入 ID 域不同的 CRM 商机/跟进数据。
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
      // 「主联系人」区块用 contactPhone；拨号兜底到客户档案 phone
      contactPhone: dash(c.contactPhone),
      phone: dash(c.contactPhone || c.phone),
      email: dash(c.email),
      address: dash(c.address),
      remark: dash(c.remark),
      statusLabel: c.statusDesc || '正常',
      debt: formatMoney(c.currentDebt),
      creditLimit: formatMoney(c.creditLimit),
      availableCredit: formatMoney(c.availableCredit)
    }
  } catch (e: any) {
    console.warn('[移动端客户详情] 加载失败', e)
    showToast(e?.response?.status === 403 ? '没有客户查看权限' : (e?.response?.data?.message || '客户加载失败'))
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
  min-height: 100dvh;
  background: var(--surface-sunken);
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
  background: var(--surface);
  padding: 18px 16px;
  margin-bottom: 12px;

  .customer-basic {
    flex: 1;
    min-width: 0;
  }

  .customer-name {
    font-size: 20px;
    font-weight: 600;
    color: var(--text-1);
  }

  .tags {
    display: flex;
    gap: 6px;
    margin-top: 8px;
  }

  .code {
    margin: 8px 0 0;
    font-size: 13px;
    color: var(--text-3);
  }
}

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
  color: var(--text-3);
}

.order-amount {
  font-weight: 600;
  color: var(--danger-500);
}
</style>
