<template>
  <ErrorBoundary @error="handleError">
    <PageContainer title="商城订阅" full-height>
      <template #headerExtra>
        <a-button size="small" :loading="loading" @click="loadAll">
          <template #icon><ReloadOutlined /></template>
          刷新
        </a-button>
      </template>

      <a-spin :spinning="loading">
        <a-alert
          v-if="status?.expired"
          type="error"
          show-icon
          class="mb"
          message="商城订阅已到期"
          description="商城管理端与 C 端访问已暂停。请在下方免费续订或购买后恢复使用。"
        />
        <a-alert
          v-else-if="expiringSoon"
          type="warning"
          show-icon
          class="mb"
          :message="`商城订阅将在 ${status?.daysToExpire} 天后到期`"
          description="到期后商城将暂停使用，请提前续订或购买。"
        />

        <a-row :gutter="16">
          <a-col :xs="24" :md="8">
            <a-card title="当前套餐" size="small">
              <a-descriptions :column="1" size="small">
                <a-descriptions-item label="套餐">
                  <a-tag :color="planColor">{{ planLabel }}</a-tag>
                </a-descriptions-item>
                <a-descriptions-item label="状态">
                  <a-tag :color="status?.expired ? 'red' : 'green'">
                    {{ status?.expired ? '已到期' : '生效中' }}
                  </a-tag>
                </a-descriptions-item>
                <a-descriptions-item label="到期时间">
                  {{ status?.expireTime ? formatDateTime(status.expireTime) : '永久' }}
                </a-descriptions-item>
                <a-descriptions-item label="免费年限">
                  {{ status?.freeYearsUsed || 0 }} / {{ status?.maxFreeYears || 3 }} 年
                </a-descriptions-item>
                <a-descriptions-item label="年费">
                  {{ status?.annualPrice ? `¥${yuan(status.annualPrice)}` : '免费' }}
                </a-descriptions-item>
              </a-descriptions>
              <a-space class="mt-sm">
                <a-button
                  v-if="status?.canFreeRenew"
                  type="primary"
                  size="small"
                  @click="handleFreeRenew"
                >
                  免费续订
                </a-button>
                <a-button
                  v-if="!status?.enterprise"
                  size="small"
                  @click="openPurchase"
                >
                  购买 / 续费
                </a-button>
              </a-space>
            </a-card>
          </a-col>

          <a-col :xs="24" :md="8">
            <a-card title="SKU 使用" size="small">
              <a-statistic
                :value="status?.skuCount || 0"
                :suffix="limitText"
                :value-style="{ fontSize: '24px' }"
              />
              <a-progress
                class="mt-sm"
                :percent="skuPercent"
                :status="skuPercent >= 100 ? 'exception' : 'normal'"
                :show-info="false"
              />
              <div class="hint">SKU 口径：商城已上架商品（ON_SHELF）</div>
            </a-card>
          </a-col>

          <a-col :xs="24" :md="8">
            <a-card title="价格" size="small">
              <div class="price-row">
                <span>≤1000 SKU</span>
                <b>¥{{ yuan(status?.priceLe1000 || 0) }} / 年</b>
              </div>
              <div class="price-row">
                <span>&gt;1000 SKU</span>
                <b>¥{{ yuan(status?.priceGt1000 || 0) }} / 年</b>
              </div>
              <div class="price-row">
                <span>企业版</span>
                <b>无限量免费</b>
              </div>
            </a-card>
          </a-col>
        </a-row>

        <a-card title="订阅订单" size="small" class="mt">
          <a-table
            :data-source="orders"
            :columns="orderColumns"
            row-key="id"
            size="small"
            :pagination="false"
            :scroll="{ x: 900 }"
          >
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'annualPrice'">
                ¥{{ yuan(record.annualPrice) }}
              </template>
              <template v-else-if="column.key === 'status'">
                <a-tag :color="orderStatusColor(record.status)">
                  {{ orderStatusText(record.status) }}
                </a-tag>
              </template>
              <template v-else-if="column.key === 'createTime'">
                {{ formatDateTime(record.createTime) }}
              </template>
            </template>
          </a-table>
        </a-card>

        <a-card
          v-if="canConfirm"
          title="平台待确认订单"
          size="small"
          class="mt"
        >
          <a-table
            :data-source="pendingOrders"
            :columns="pendingColumns"
            row-key="id"
            size="small"
            :pagination="false"
            :scroll="{ x: 1000 }"
          >
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'annualPrice'">
                ¥{{ yuan(record.annualPrice) }}
              </template>
              <template v-else-if="column.key === 'action'">
                <a-space>
                  <a-button
                    type="link"
                    size="small"
                    @click="handleConfirm(record as MallPurchaseOrder)"
                  >
                    确认
                  </a-button>
                  <a-button
                    type="link"
                    danger
                    size="small"
                    @click="handleReject(record as MallPurchaseOrder)"
                  >
                    拒绝
                  </a-button>
                  <a-button
                    type="link"
                    danger
                    size="small"
                    @click="handleRefund(record as MallPurchaseOrder)"
                  >
                    退款
                  </a-button>
                </a-space>
              </template>
            </template>
          </a-table>
        </a-card>
      </a-spin>

      <a-modal
        v-model:open="purchaseOpen"
        title="购买 / 续费商城订阅"
        :confirm-loading="purchasing"
        @ok="submitPurchase"
      >
        <a-form layout="vertical">
          <a-form-item label="购买方式">
            <a-radio-group v-model:value="purchaseForm.payMode">
              <a-radio value="OFFLINE">线下购买（平台确认收款后开通）</a-radio>
              <a-radio value="ONLINE">在线支付</a-radio>
            </a-radio-group>
          </a-form-item>
          <a-form-item
            v-if="purchaseForm.payMode === 'ONLINE'"
            label="支付渠道"
          >
            <a-select v-model:value="purchaseForm.channel" class="full">
              <a-select-option value="WECHAT">微信支付</a-select-option>
              <a-select-option value="ALIPAY">支付宝</a-select-option>
            </a-select>
          </a-form-item>
          <a-alert
            type="info"
            show-icon
            :message="`本次额度：${purchaseLimitText}，年费：¥${yuan(purchasePrice)}`"
          />
        </a-form>
      </a-modal>
    </PageContainer>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { ReloadOutlined } from '@ant-design/icons-vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import { mallSubscriptionApi, type MallPurchaseOrder, type MallSubscriptionStatus } from '@/api/mall-subscription'
import { useUserStore } from '@/stores/user'

const userStore = useUserStore()

const loading = ref(false)
const purchasing = ref(false)
const status = ref<MallSubscriptionStatus | null>(null)
const orders = ref<MallPurchaseOrder[]>([])
const pendingOrders = ref<MallPurchaseOrder[]>([])
const purchaseOpen = ref(false)
const purchaseForm = ref<{ payMode: 'OFFLINE' | 'ONLINE'; channel?: string }>({
  payMode: 'OFFLINE',
  channel: 'WECHAT'
})

const canConfirm = computed(() => userStore.hasPermission('trade:subscription:confirm'))

const planLabel = computed(() => {
  switch (status.value?.planType) {
    case 'ENTERPRISE': return '企业版'
    case 'PAID': return '付费版'
    default: return '免费版'
  }
})
const planColor = computed(() => {
  switch (status.value?.planType) {
    case 'ENTERPRISE': return 'gold'
    case 'PAID': return 'blue'
    default: return 'green'
  }
})
const limitText = computed(() => {
  const limit = status.value?.skuLimit
  if (!limit || limit >= 2147483647) return ' / 不限'
  return ` / ${limit}`
})
const skuPercent = computed(() => {
  const limit = status.value?.skuLimit || 0
  const count = status.value?.skuCount || 0
  if (limit <= 0 || limit >= 2147483647) return 0
  return Math.min(100, Math.round((count / limit) * 100))
})
const expiringSoon = computed(() => {
  const days = status.value?.daysToExpire
  return !status.value?.enterprise && !status.value?.expired && days !== undefined && days !== null && days <= 30
})

const purchasePrice = computed(() =>
  (status.value?.skuCount || 0) > 1000
    ? (status.value?.priceGt1000 || 100000)
    : (status.value?.priceLe1000 || 50000)
)
const purchaseLimitText = computed(() =>
  (status.value?.skuCount || 0) > 1000 ? '1000 SKU 以上（不限）' : '1000 SKU'
)

const orderColumns = [
  { title: '订单号', dataIndex: 'orderNo', key: 'orderNo', width: 220 },
  { title: '额度', dataIndex: 'skuLimit', key: 'skuLimit', width: 120, customRender: ({ record }: any) => record.skuLimit >= 2147483647 ? '不限' : record.skuLimit },
  { title: '年费', dataIndex: 'annualPrice', key: 'annualPrice', width: 100 },
  { title: '购买方式', dataIndex: 'payMode', key: 'payMode', width: 100, customRender: ({ record }: any) => record.payMode === 'ONLINE' ? `在线(${record.channel || '-'})` : '线下' },
  { title: '状态', dataIndex: 'status', key: 'status', width: 100 },
  { title: '创建时间', dataIndex: 'createTime', key: 'createTime', width: 180 }
]

const pendingColumns = [
  { title: '租户', dataIndex: 'tenantId', key: 'tenantId', width: 200 },
  { title: '订单号', dataIndex: 'orderNo', key: 'orderNo', width: 220 },
  { title: '额度', dataIndex: 'skuLimit', key: 'skuLimit', width: 100, customRender: ({ record }: any) => record.skuLimit >= 2147483647 ? '不限' : record.skuLimit },
  { title: '年费', dataIndex: 'annualPrice', key: 'annualPrice', width: 100 },
  { title: '购买方式', dataIndex: 'payMode', key: 'payMode', width: 100, customRender: ({ record }: any) => record.payMode === 'ONLINE' ? `在线(${record.channel || '-'})` : '线下' },
  { title: '操作', key: 'action', width: 180 }
]

function yuan(cents: number) {
  return (Number(cents || 0) / 100).toFixed(2)
}

function formatDateTime(value?: string) {
  if (!value) return '-'
  return String(value).replace('T', ' ').slice(0, 19)
}

function orderStatusText(value: number) {
  return ({ 0: '待支付', 1: '已支付', 2: '已取消', 3: '已拒绝', 4: '退款中', 5: '已退款' } as Record<number, string>)[value] || '未知'
}

function orderStatusColor(value: number) {
  return ({ 0: 'orange', 1: 'green', 2: 'default', 3: 'red', 4: 'purple', 5: 'default' } as Record<number, string>)[value] || 'default'
}

async function loadAll() {
  loading.value = true
  try {
    status.value = await mallSubscriptionApi.status()
    orders.value = await mallSubscriptionApi.orders()
    if (canConfirm.value) {
      pendingOrders.value = await mallSubscriptionApi.pendingOrders()
    }
  } catch (e: any) {
    message.error(e?.message || '加载商城订阅失败')
  } finally {
    loading.value = false
  }
}

function handleFreeRenew() {
  Modal.confirm({
    title: '确认免费续订',
    content: `免费期已用 ${status.value?.freeYearsUsed || 0} / ${status.value?.maxFreeYears || 3} 年，续订后顺延 1 年。`,
    onOk: async () => {
      try {
        await mallSubscriptionApi.freeRenew()
        message.success('免费续订成功')
        await loadAll()
      } catch (e: any) {
        message.error(e?.message || '续订失败')
      }
    }
  })
}

function openPurchase() {
  purchaseForm.value = { payMode: 'OFFLINE', channel: 'WECHAT' }
  purchaseOpen.value = true
}

async function submitPurchase() {
  if (purchaseForm.value.payMode === 'ONLINE' && !purchaseForm.value.channel) {
    message.warning('请选择支付渠道')
    return
  }
  purchasing.value = true
  try {
    const order = await mallSubscriptionApi.purchase(purchaseForm.value)
    if (order.payUrl) {
      window.open(order.payUrl, '_blank', 'noopener')
    }
    message.success(order.payUrl ? '支付单已创建，请在新窗口完成支付' : '购买申请已提交，等待平台确认')
    purchaseOpen.value = false
    await loadAll()
  } catch (e: any) {
    message.error(e?.message || '购买失败')
  } finally {
    purchasing.value = false
  }
}

function handleConfirm(record: MallPurchaseOrder) {
  Modal.confirm({
    title: '确认订单',
    content: `确认租户 ${record.tenantId} 的订单 ${record.orderNo} 已收款并开通？`,
    onOk: async () => {
      try {
        await mallSubscriptionApi.confirm(record.id)
        message.success('已确认开通')
        await loadAll()
      } catch (e: any) {
        message.error(e?.message || '确认失败')
      }
    }
  })
}

function handleReject(record: MallPurchaseOrder) {
  Modal.confirm({
    title: '拒绝订单',
    content: `确认拒绝订单 ${record.orderNo}？`,
    okType: 'danger',
    onOk: async () => {
      try {
        await mallSubscriptionApi.reject(record.id, '平台拒绝')
        message.success('已拒绝')
        await loadAll()
      } catch (e: any) {
        message.error(e?.message || '操作失败')
      }
    }
  })
}

function handleRefund(record: MallPurchaseOrder) {
  Modal.confirm({
    title: '申请退款',
    content: `订单 ${record.orderNo} 将提交到 core-payment 退款审批，确认继续？`,
    okType: 'danger',
    onOk: async () => {
      try {
        await mallSubscriptionApi.refund(record.id, '商城订阅退款')
        message.success('退款申请已提交')
        await loadAll()
      } catch (e: any) {
        message.error(e?.message || '退款失败')
      }
    }
  })
}

function handleError(err: unknown) {
  console.error('商城订阅页面异常', err)
}

onMounted(loadAll)
</script>

<style scoped>
.mb {
  margin-bottom: 16px;
}
.mt {
  margin-top: 16px;
}
.mt-sm {
  margin-top: 12px;
}
.hint {
  margin-top: 8px;
  color: var(--text-3);
  font-size: 12px;
}
.price-row {
  display: flex;
  justify-content: space-between;
  padding: 6px 0;
  border-bottom: 1px dashed var(--border-default);
}
.price-row:last-child {
  border-bottom: none;
}
.full {
  width: 100%;
}
</style>
