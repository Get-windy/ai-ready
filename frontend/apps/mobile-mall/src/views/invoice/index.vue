<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { NavBar, Button, Tag, Empty, Loading } from 'vant'
import { invoiceApi, readRecords, readErrorMessage, type InvoiceItem } from '@/api/afterSale'
import { useUserStore } from '@/stores/user'

const router = useRouter()
const userStore = useUserStore()

const items = ref<InvoiceItem[]>([])
const loading = ref(false)
const loadError = ref('')

/** 状态标签只做展示；状态码原文同时显示，避免把后端未定义的新状态"翻译"错 */
const statusMap: Record<string, { label: string; color: string }> = {
  PENDING: { label: '待开票', color: 'var(--warning-500)' },
  ISSUED: { label: '已开票', color: 'var(--success-500)' },
  REJECTED: { label: '已驳回', color: 'var(--danger-500)' }
}

const typeMap: Record<string, string> = {
  NORMAL: '普通发票',
  SPECIAL: '专用发票'
}

function statusOf(status?: string) {
  return statusMap[status || ''] || { label: '未知状态', color: 'var(--text-3)' }
}

function typeLabel(type?: string) {
  return typeMap[type || ''] || type || '-'
}

function formatTime(value?: string) {
  if (!value) return ''
  return value.replace('T', ' ').slice(0, 16)
}

function formatAmount(value?: number) {
  return Number(value || 0).toFixed(2)
}

const load = async () => {
  if (!userStore.isLoggedIn) return
  loading.value = true
  loadError.value = ''
  try {
    const res: any = await invoiceApi.list({ pageNum: 1, pageSize: 50 })
    items.value = readRecords<InvoiceItem>(res)
  } catch (err: any) {
    loadError.value = readErrorMessage(err, '加载失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

const goCreate = () => {
  router.push('/invoice/create')
}

const goLogin = () => {
  router.push('/login?redirect=/invoice')
}

onMounted(() => {
  if (!userStore.isLoggedIn) return
  load()
})
</script>

<template>
  <div class="apply-page">
    <NavBar title="发票申请" left-arrow @click-left="router.back()" />

    <div class="page-body">
      <div v-if="!userStore.isLoggedIn" class="state">
        <Empty description="登录后可查看发票申请">
          <Button type="primary" size="small" @click="goLogin">去登录</Button>
        </Empty>
      </div>

      <div v-else-if="loading" class="state">
        <Loading size="24px" vertical>加载中...</Loading>
      </div>

      <div v-else-if="loadError" class="state">
        <Empty :description="loadError">
          <Button size="small" @click="load">重新加载</Button>
        </Empty>
      </div>

      <div v-else-if="items.length === 0" class="state">
        <Empty description="暂无发票申请">
          <Button type="primary" size="small" @click="goCreate">申请开票</Button>
        </Empty>
      </div>

      <div v-else class="list">
        <div v-for="item in items" :key="item.id" class="card">
          <div class="card-head">
            <span class="order-no">{{ item.orderNo || `订单 #${item.orderId}` }}</span>
            <Tag :color="statusOf(item.status).color">{{ statusOf(item.status).label }}</Tag>
          </div>

          <div class="row">
            <span class="label">类型</span>
            <span class="value">{{ typeLabel(item.invoiceType) }}</span>
          </div>
          <div class="row">
            <span class="label">抬头</span>
            <span class="value">{{ item.title }}</span>
          </div>
          <div v-if="item.taxNo" class="row">
            <span class="label">税号</span>
            <span class="value">{{ item.taxNo }}</span>
          </div>
          <div class="row">
            <span class="label">金额</span>
            <span class="value amount">¥{{ formatAmount(item.amount) }}</span>
          </div>
          <div class="row">
            <span class="label">邮箱</span>
            <span class="value">{{ item.email }}</span>
          </div>

          <div class="card-foot">
            <span>{{ formatTime(item.createdAt) }}</span>
            <span class="status-code">状态码 {{ item.status }}</span>
          </div>
        </div>
      </div>
    </div>

    <div v-if="userStore.isLoggedIn && !loading && !loadError" class="bottom-bar">
      <Button block type="primary" round @click="goCreate">申请开票</Button>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.apply-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: calc(80px + env(safe-area-inset-bottom, 0px));
}

.page-body {
  padding: 12px;
}

.state {
  padding: 60px 20px;
  text-align: center;
}

.list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.card {
  background: var(--surface);
  border-radius: var(--radius-md);
  padding: 14px;

  .card-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-bottom: 10px;

    .order-no {
      font-size: 14px;
      font-weight: 600;
      color: var(--text-1);
      word-break: break-all;
    }
  }

  .row {
    display: flex;
    font-size: 13px;
    line-height: 20px;
    margin-top: 6px;

    .label {
      width: 44px;
      flex: none;
      color: var(--text-3);
    }

    .value {
      flex: 1;
      color: var(--text-1);
      word-break: break-all;
    }

    .amount {
      color: var(--danger-500);
      font-weight: 600;
    }
  }

  .card-foot {
    display: flex;
    justify-content: space-between;
    margin-top: 12px;
    padding-top: 10px;
    border-top: 1px solid var(--border-subtle);
    font-size: 12px;
    color: var(--text-3);

    .status-code {
      font-family: monospace;
    }
  }
}

.bottom-bar {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  padding: 10px 16px calc(10px + env(safe-area-inset-bottom, 0px));
  background: var(--surface);
  box-shadow: 0 -2px 10px rgba(15, 23, 42, 0.06);
}
</style>
