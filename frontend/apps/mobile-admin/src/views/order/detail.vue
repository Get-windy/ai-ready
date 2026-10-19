<template>
  <div class="order-detail-page">
    <van-nav-bar
      title="订单详情"
      left-arrow
      @click-left="goBack"
    />

    <van-empty v-if="!loading && !orderDetail" description="订单不存在或无权查看" />

    <div class="detail-content" v-if="orderDetail">
      <div class="status-card">
        <div class="status-icon">
          <van-icon :name="getStatusIcon(orderDetail.status)" size="32" />
        </div>
        <div class="status-text">{{ orderDetail.statusName }}</div>
        <div class="status-desc">{{ getStatusDesc(orderDetail.status) }}</div>
      </div>

      <van-cell-group inset title="订单信息">
        <van-cell title="订单编号" :value="orderDetail.orderNo" />
        <van-cell title="订单日期" :value="orderDetail.orderDate" />
        <van-cell title="业务员" :value="orderDetail.salesmanName" />
        <van-cell title="制单人" :value="orderDetail.creatorName" />
        <van-cell title="备注" :value="orderDetail.remark" />
      </van-cell-group>

      <van-cell-group inset title="客户信息">
        <van-cell
          :title="orderDetail.customerName"
          :label="orderDetail.contactPhone"
          is-link
          @click="goCustomer"
        />
        <van-cell title="收货人" :value="orderDetail.receiverName" />
        <van-cell title="收货地址" :value="orderDetail.shippingAddress" is-link @click="openMap" />
      </van-cell-group>

      <van-cell-group inset title="商品明细">
        <div class="product-list">
          <div
            v-for="item in orderDetail.items"
            :key="item.id"
            class="product-item"
          >
            <van-image
              width="60"
              height="60"
              radius="4"
              :src="item.image || defaultProductImage"
            />
            <div class="product-info">
              <div class="product-name">{{ item.productName }}</div>
              <div class="product-spec">{{ item.specification }}</div>
              <div class="product-price">
                <span class="price">¥{{ item.unitPrice }}</span>
                <span class="quantity">x{{ item.quantity }}{{ item.unit }}</span>
              </div>
            </div>
            <div class="product-subtotal">¥{{ item.amount }}</div>
          </div>
          <van-cell v-if="!orderDetail.items.length" title="无明细" />
        </div>
      </van-cell-group>

      <van-cell-group inset title="费用明细">
        <van-cell title="商品金额" :value="orderDetail.productAmount" />
        <van-cell title="优惠金额" :value="orderDetail.discountAmount" />
        <van-cell title="其他费用" :value="orderDetail.otherFee" />
        <van-cell title="订单总额" :value="orderDetail.billAmount" value-class="total-amount" />
        <van-cell title="已收金额" :value="orderDetail.receivedAmount" />
      </van-cell-group>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { showDialog, showToast } from 'vant'
import { api, unwrap } from '@/api'

const router = useRouter()
const route = useRoute()

const defaultProductImage = 'https://fastly.jsdelivr.net/npm/@vant/assets/ipad.jpeg'
const orderDetail = ref<any>(null)
const loading = ref(false)

/**
 * 2026-10-02 T5 接线：本页原先 `loadDetail()` 是**一整坨写死的假订单**
 * （SO20240115001 / 北京科技有限公司 / 三条假明细 / 假物流 / 假操作记录），
 * 且底部四个"操作"全是假的：取消/确认/收货只在本地弹个成功提示，
 * 发货指向不存在的 `/order/:id/ship`，右上角菜单的编辑/复制/打印/导出要么是死路由
 * 要么只有弹窗文案。现改为**只读真实详情** `GET /api/erp/sale/order/{id}`
 * （SaleOrderController:79，返回单头 + `items` 明细）。
 *
 * 单据动作（提交/审核/发货/收货）一律去掉：移动端走「审批中心」，
 * 不在此处伪造一个只有提示没有落库的按钮。
 */
const dash = (v: any) => (v === null || v === undefined || v === '' ? '—' : String(v))

const money = (v: any) => {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v)
  return Number.isFinite(n) ? n.toLocaleString() : '—'
}

/** 销售订单状态值域：0草稿 1待审核 2待发货 3部分发货 4发货完成 5交易完成 6已取消 */
const STATUS_ICON: Record<number, string> = {
  0: 'edit',
  1: 'clock-o',
  2: 'todo-list-o',
  3: 'logistics',
  4: 'logistics',
  5: 'passed',
  6: 'close'
}
const STATUS_DESC: Record<number, string> = {
  0: '订单草稿，尚未提交',
  1: '等待审核',
  2: '已审核，等待发货',
  3: '部分商品已发货',
  4: '商品已全部发出',
  5: '交易完成',
  6: '订单已取消'
}

const loadDetail = async () => {
  loading.value = true
  try {
    const o: any = unwrap(await api.order.getDetail(String(route.params.id)))
    if (!o) {
      orderDetail.value = null
      return
    }
    const items = Array.isArray(o.items) ? o.items : []
    orderDetail.value = {
      id: o.id,
      orderNo: dash(o.orderNo),
      status: o.status ?? null,
      statusName: dash(o.statusName),
      orderDate: dash(o.orderDate),
      salesmanName: dash(o.salesmanName),
      creatorName: dash(o.creatorName),
      remark: o.remark ? String(o.remark) : '无',
      customerId: o.customerId ?? null,
      customerName: dash(o.customerName),
      contactPhone: o.contactPhone ? String(o.contactPhone) : '',
      receiverName: dash(o.receiverName),
      shippingAddress: dash(o.shippingAddress),
      productAmount: money(o.productAmount),
      discountAmount: money(o.discountAmount),
      otherFee: money(o.otherFee),
      billAmount: money(o.billAmount),
      receivedAmount: money(o.receivedAmount),
      items: items.map((it: any) => ({
        id: it.id,
        productName: dash(it.productName),
        specification: dash(it.specification),
        unit: it.unit ? String(it.unit) : '',
        // 数量可能是小数（换算单位），用原值不四舍五入
        quantity: it.quantity ?? 0,
        unitPrice: money(it.unitPrice),
        amount: money(it.amount),
        image: it.image || ''
      }))
    }
  } catch (e) {
    console.warn('[移动端订单详情] 加载失败', e)
    orderDetail.value = null
  } finally {
    loading.value = false
  }
}

onMounted(loadDetail)

const getStatusIcon = (status: number) => STATUS_ICON[status] || 'todo-list-o'
const getStatusDesc = (status: number) => STATUS_DESC[status] || ''

const goBack = () => router.back()

const goCustomer = () => {
  if (!orderDetail.value?.customerId) {
    showToast('该订单没有关联客户')
    return
  }
  router.push(`/customer/${orderDetail.value.customerId}`)
}

const openMap = () => {
  const address = orderDetail.value?.shippingAddress
  if (!address || address === '—') {
    showToast('该订单没有收货地址')
    return
  }
  showDialog({
    title: '收货地址',
    message: address,
    confirmButtonText: '打开地图',
    showCancelButton: true
  }).then(() => {
    // 用关键词检索而不是 marker：`position=` 为空时 marker 链接是坏的（原先就写坏在这里）
    window.open(`https://uri.amap.com/search?keyword=${encodeURIComponent(address)}`, '_blank')
  }).catch(() => {})
}
</script>

<style scoped lang="scss">
.order-detail-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
  padding-bottom: 20px;
}

.status-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 24px;
  background: linear-gradient(135deg, var(--brand-500, #2f6bff) 0%, var(--brand-600, #1f55e0) 100%);
  color: #fff;

  .status-text {
    font-size: 18px;
    font-weight: 500;
    margin-top: 8px;
  }

  .status-desc {
    font-size: 12px;
    opacity: 0.85;
    margin-top: 4px;
  }
}

.product-list {
  .product-item {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 12px;

    .product-info {
      flex: 1;
      min-width: 0;

      .product-name {
        font-size: 14px;
        color: var(--text-1, #0f172a);
      }

      .product-spec {
        font-size: 12px;
        color: var(--text-3, #64748b);
        margin-top: 2px;
      }

      .product-price {
        margin-top: 4px;
        font-size: 12px;

        .price {
          color: #ee0a24;
        }

        .quantity {
          color: var(--text-3, #64748b);
          margin-left: 8px;
        }
      }
    }

    .product-subtotal {
      font-size: 14px;
      font-weight: 500;
      color: var(--text-1, #0f172a);
    }
  }
}

:deep(.total-amount) {
  color: #ee0a24;
  font-weight: 600;
}
</style>
