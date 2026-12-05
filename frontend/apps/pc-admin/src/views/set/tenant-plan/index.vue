<template>
  <ErrorBoundary @error="handleError">
    <PageContainer title="套餐与续费" full-height>
      <template #headerExtra>
        <a-button size="small" :loading="loading" @click="loadAll">
          <template #icon><ReloadOutlined /></template>
          刷新
        </a-button>
      </template>

      <a-spin :spinning="loading">
        <a-row :gutter="16">
          <a-col :xs="24" :md="10">
            <a-card title="当前档位" size="small">
              <div class="plan-head">
                <a-tag :color="levelColor" class="plan-tag">{{ levelLabel }}</a-tag>
                <span v-if="overview?.remainingDays !== null && overview?.remainingDays !== undefined" class="plan-expire">
                  剩余 {{ overview.remainingDays }} 天
                </span>
                <span v-else class="plan-expire">永久有效</span>
              </div>
              <a-descriptions :column="1" size="small">
                <a-descriptions-item label="到期时间">
                  {{ overview?.expireTime ? formatDateTime(overview.expireTime) : '永久' }}
                </a-descriptions-item>
                <a-descriptions-item label="租户名称">
                  {{ overview?.tenantName || '-' }}
                </a-descriptions-item>
              </a-descriptions>
              <a-alert
                v-if="expiringSoon"
                type="warning"
                show-icon
                class="mt-sm"
                :message="`档位将在 ${overview?.remainingDays} 天后到期，请及时续费`"
              />
            </a-card>
          </a-col>

          <a-col :xs="24" :md="14">
            <a-card title="当前用量" size="small">
              <div class="usage-row">
                <span>用户数</span>
                <span>{{ quota?.usedUsers || 0 }} / {{ quota?.maxUsers ?? '不限' }}</span>
              </div>
              <a-progress
                :percent="percent(quota?.usedUsers, quota?.maxUsers)"
                :show-info="false"
                size="small"
              />
              <div class="usage-row mt-sm">
                <span>存储空间</span>
                <span>{{ quota?.usedStorage || '0GB' }} / {{ quota?.maxStorage || '不限' }}</span>
              </div>
              <div class="usage-row mt-sm">
                <span>API 调用（月）</span>
                <span>{{ quota?.usedApiCalls || 0 }} / {{ quota?.maxApiCalls ?? '不限' }}</span>
              </div>
              <a-progress
                :percent="percent(quota?.usedApiCalls, quota?.maxApiCalls)"
                :show-info="false"
                size="small"
              />
            </a-card>
          </a-col>
        </a-row>

        <a-card title="档位介绍与购买" size="small" class="mt">
          <a-row :gutter="16">
            <a-col
              v-for="pkg in overview?.packages || []"
              :key="pkg.id"
              :xs="24"
              :md="8"
            >
              <a-card :bordered="true" size="small" class="plan-card">
                <div class="plan-card-head">
                  <span class="plan-card-name">{{ pkg.packageName }}</span>
                  <a-tag v-if="pkg.packageCode === overview?.level" color="green">当前</a-tag>
                </div>
                <div class="plan-card-price">
                  ¥{{ yuan(pkg.price) }}
                  <span class="plan-card-unit">{{ priceUnit(pkg.purchaseType) }}</span>
                </div>
                <div class="plan-card-desc">{{ pkg.description || '-' }}</div>
                <ul class="plan-card-features">
                  <li v-for="f in features(pkg.packageCode)" :key="f">{{ f }}</li>
                </ul>
                <a-button
                  type="primary"
                  block
                  :disabled="!canPurchase"
                  @click="openPurchase(pkg)"
                >
                  {{ pkg.packageCode === overview?.level ? '续费' : '购买 / 换挡' }}
                </a-button>
              </a-card>
            </a-col>
          </a-row>
          <a-empty v-if="!overview?.packages?.length" description="暂无可购买套餐" />
        </a-card>

        <a-card title="我的套餐订单" size="small" class="mt">
          <a-table
            :data-source="orders"
            :columns="orderColumns"
            row-key="id"
            size="small"
            :pagination="false"
            :scroll="{ x: 900 }"
          >
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'price'">¥{{ yuan(record.price) }}</template>
              <template v-else-if="column.key === 'fromTo'">
                {{ levelText(record.fromLevel) }} → {{ levelText(record.toLevel) }}
              </template>
              <template v-else-if="column.key === 'payMode'">
                {{ record.payMode === 'ONLINE' ? `在线(${record.channel || '-'})` : '线下' }}
              </template>
              <template v-else-if="column.key === 'status'">
                <a-tag :color="orderStatusColor(record.status)">{{ orderStatusText(record.status) }}</a-tag>
              </template>
              <template v-else-if="column.key === 'createTime'">
                {{ formatDateTime(record.createTime) }}
              </template>
            </template>
          </a-table>
        </a-card>

        <a-card v-if="canConfirm" title="平台待确认套餐订单" size="small" class="mt">
          <a-table
            :data-source="pendingOrders"
            :columns="pendingColumns"
            row-key="id"
            size="small"
            :pagination="false"
            :scroll="{ x: 1000 }"
          >
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'price'">¥{{ yuan(record.price) }}</template>
              <template v-else-if="column.key === 'fromTo'">
                {{ levelText(record.fromLevel) }} → {{ levelText(record.toLevel) }}
              </template>
              <template v-else-if="column.key === 'action'">
                <a-space>
                  <a-button type="link" size="small" @click="handleConfirm(record)">确认</a-button>
                  <a-button type="link" danger size="small" @click="handleReject(record)">拒绝</a-button>
                  <a-button type="link" danger size="small" @click="handleRefund(record)">退款</a-button>
                </a-space>
              </template>
            </template>
          </a-table>
        </a-card>
      </a-spin>

      <a-modal
        v-model:open="purchaseOpen"
        :title="`购买 / 换挡 · ${selectedPackage?.packageName || ''}`"
        :confirm-loading="purchasing"
        @ok="submitPurchase"
      >
        <a-form layout="vertical">
          <a-form-item label="购买方式">
            <a-radio-group v-model:value="purchaseForm.payMode">
              <a-radio value="OFFLINE">线下购买（平台确认后生效）</a-radio>
              <a-radio value="ONLINE">在线支付</a-radio>
            </a-radio-group>
          </a-form-item>
          <a-form-item v-if="purchaseForm.payMode === 'ONLINE'" label="支付渠道">
            <a-select v-model:value="purchaseForm.channel" class="full">
              <a-select-option value="WECHAT">微信支付</a-select-option>
              <a-select-option value="ALIPAY">支付宝</a-select-option>
            </a-select>
          </a-form-item>
          <a-alert
            type="info"
            show-icon
            :message="`档位：${selectedPackage?.packageName || ''}，价格：¥${yuan(selectedPackage?.price)} ${priceUnit(selectedPackage?.purchaseType)}`"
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
import {
  tenantPlanApi,
  type TenantPackage,
  type TenantPlanOrder,
  type TenantPlanOverview
} from '@/api/tenant-plan'
import { useUserStore } from '@/stores/user'

const userStore = useUserStore()

const loading = ref(false)
const purchasing = ref(false)
const overview = ref<TenantPlanOverview | null>(null)
const orders = ref<TenantPlanOrder[]>([])
const pendingOrders = ref<TenantPlanOrder[]>([])
const purchaseOpen = ref(false)
const selectedPackage = ref<TenantPackage | null>(null)
const purchaseForm = ref<{ payMode: 'OFFLINE' | 'ONLINE'; channel?: string }>({
  payMode: 'OFFLINE',
  channel: 'WECHAT'
})

const quota = computed(() => overview.value?.quota || null)
const canPurchase = computed(() =>
  !!overview.value?.level && userStore.hasPermission('set:tenant-plan:purchase')
)
const canConfirm = computed(() => userStore.hasPermission('set:tenant-plan:confirm'))
const expiringSoon = computed(() => {
  const d = overview.value?.remainingDays
  return d !== null && d !== undefined && d >= 0 && d <= 30
})

const levelLabel = computed(() => levelText(overview.value?.level))
const levelColor = computed(() => levelColorOf(overview.value?.level))

const orderColumns = [
  { title: '订单号', dataIndex: 'orderNo', key: 'orderNo', width: 220 },
  { title: '档位', key: 'fromTo', width: 180 },
  { title: '价格', key: 'price', width: 100 },
  { title: '购买方式', key: 'payMode', width: 120 },
  { title: '状态', key: 'status', width: 100 },
  { title: '创建时间', key: 'createTime', width: 180 }
]

const pendingColumns = [
  { title: '租户', dataIndex: 'tenantId', key: 'tenantId', width: 200 },
  { title: '订单号', dataIndex: 'orderNo', key: 'orderNo', width: 220 },
  { title: '档位', key: 'fromTo', width: 180 },
  { title: '价格', key: 'price', width: 100 },
  { title: '操作', key: 'action', width: 180 }
]

function levelText(level?: string) {
  switch ((level || '').toLowerCase()) {
    case 'basic': return '基础版'
    case 'professional': return '专业版'
    case 'enterprise': return '企业版'
    default: return '平台版'
  }
}
function levelColorOf(level?: string) {
  switch ((level || '').toLowerCase()) {
    case 'basic': return 'blue'
    case 'professional': return 'purple'
    case 'enterprise': return 'gold'
    default: return 'default'
  }
}
function features(code?: string) {
  switch ((code || '').toLowerCase()) {
    case 'basic':
      return ['销售 / 采购 / 仓储 / 财务 / 资料 / 设置', '商城可用（按商城订阅 SKU 额度）']
    case 'professional':
      return ['基础版全部能力', '配送 / 客户服务 / 库内库位（WMS） / 外链同步', '不含 AI 能力']
    case 'enterprise':
      return ['全部业务模块', 'AI 员工与 AI 能力', '商城无限量免费']
    default:
      return []
  }
}
function priceUnit(type?: string) {
  if (type === 'perpetual') return '永久'
  if (type === 'monthly') return '/ 月'
  return '/ 年'
}
function yuan(cents?: number) {
  return (Number(cents || 0) / 100).toFixed(2)
}
function percent(used?: number, max?: number | null) {
  if (!max || max <= 0) return 0
  return Math.min(100, Math.round(((used || 0) / max) * 100))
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
    overview.value = await tenantPlanApi.overview()
    orders.value = await tenantPlanApi.orders()
    if (canConfirm.value) {
      pendingOrders.value = await tenantPlanApi.pendingOrders()
    }
  } catch (e: any) {
    message.error(e?.message || '加载套餐信息失败')
  } finally {
    loading.value = false
  }
}

function openPurchase(pkg: TenantPackage) {
  selectedPackage.value = pkg
  purchaseForm.value = { payMode: 'OFFLINE', channel: 'WECHAT' }
  purchaseOpen.value = true
}

async function submitPurchase() {
  if (!selectedPackage.value) return
  if (purchaseForm.value.payMode === 'ONLINE' && !purchaseForm.value.channel) {
    message.warning('请选择支付渠道')
    return
  }
  purchasing.value = true
  try {
    const order = await tenantPlanApi.purchase({
      packageCode: selectedPackage.value.packageCode,
      payMode: purchaseForm.value.payMode,
      channel: purchaseForm.value.channel
    })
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

function handleConfirm(record: TenantPlanOrder) {
  Modal.confirm({
    title: '确认套餐订单',
    content: `确认租户 ${record.tenantId} 的订单 ${record.orderNo} 已收款并切换档位？`,
    onOk: async () => {
      try {
        await tenantPlanApi.confirm(record.id)
        message.success('已确认并切换档位')
        await loadAll()
      } catch (e: any) {
        message.error(e?.message || '确认失败')
      }
    }
  })
}

function handleReject(record: TenantPlanOrder) {
  Modal.confirm({
    title: '拒绝套餐订单',
    content: `确认拒绝订单 ${record.orderNo}？`,
    okType: 'danger',
    onOk: async () => {
      try {
        await tenantPlanApi.reject(record.id, '平台拒绝')
        message.success('已拒绝')
        await loadAll()
      } catch (e: any) {
        message.error(e?.message || '操作失败')
      }
    }
  })
}

function handleRefund(record: TenantPlanOrder) {
  Modal.confirm({
    title: '申请退款',
    content: `订单 ${record.orderNo} 将提交到 core-payment 退款审批，确认继续？`,
    okType: 'danger',
    onOk: async () => {
      try {
        await tenantPlanApi.refund(record.id, '租户套餐退款')
        message.success('退款申请已提交')
        await loadAll()
      } catch (e: any) {
        message.error(e?.message || '退款失败')
      }
    }
  })
}

function handleError(err: unknown) {
  console.error('套餐与续费页面异常', err)
}

onMounted(loadAll)
</script>

<style scoped>
.mt {
  margin-top: 16px;
}
.mt-sm {
  margin-top: 12px;
}
.plan-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}
.plan-tag {
  font-size: 14px;
  padding: 2px 12px;
  border-radius: 12px;
}
.plan-expire {
  color: var(--text-3);
  font-size: 12px;
}
.usage-row {
  display: flex;
  justify-content: space-between;
  font-size: 13px;
  color: var(--text-2);
}
.plan-card {
  height: 100%;
}
.plan-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.plan-card-name {
  font-size: 16px;
  font-weight: 600;
}
.plan-card-price {
  margin: 10px 0 6px;
  font-size: 24px;
  font-weight: 700;
  color: var(--brand-500);
}
.plan-card-unit {
  font-size: 12px;
  font-weight: 400;
  color: var(--text-3);
  margin-left: 2px;
}
.plan-card-desc {
  min-height: 38px;
  color: var(--text-3);
  font-size: 12px;
  margin-bottom: 8px;
}
.plan-card-features {
  padding-left: 18px;
  margin: 0 0 14px;
  color: var(--text-2);
  font-size: 12px;
  line-height: 1.8;
}
.full {
  width: 100%;
}
</style>
