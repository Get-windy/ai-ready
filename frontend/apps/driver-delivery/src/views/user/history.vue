<script setup lang="ts">
/**
 * 配送历史 —— 真实读取已完结的 DMS 任务（`/dms/task/page`，status 5/6/7/8）。
 *
 * 2026-11-15：删除 `/api/v1/delivery/history` 假接口与内置假数据；
 * 收入口径为任务配送费（`deliveryFee`），不再展示后端不存在的评分/用时。
 */
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { NavBar, List, PullRefresh, Card, Tag, Empty, showLoadingToast, closeToast, showToast } from 'vant'
import { fetchMyTasks, taskStatusOf, type DmsTaskRow } from '@/api/dms'

const router = useRouter()

const historyList = ref<DmsTaskRow[]>([])
const loading = ref(false)
const refreshing = ref(false)
const finished = ref(false)
const page = ref(1)
const pageSize = 20

onMounted(() => loadHistory())

const loadHistory = async () => {
  if (loading.value) return
  loading.value = true
  showLoadingToast({ message: '加载中...', forbidClick: true, duration: 0 })
  try {
    const { records } = await fetchMyTasks({
      statusList: '5,6,7,8',
      current: page.value,
      size: pageSize,
    })
    historyList.value = page.value === 1 ? records : [...historyList.value, ...records]
    if (records.length < pageSize) {
      finished.value = true
    } else {
      page.value++
    }
  } catch (e: any) {
    historyList.value = []
    finished.value = true
    showToast(e?.message || '加载配送历史失败')
  } finally {
    loading.value = false
    closeToast()
  }
}

const onRefresh = async () => {
  refreshing.value = true
  page.value = 1
  finished.value = false
  await loadHistory()
  refreshing.value = false
}

const handleViewDetail = (item: DmsTaskRow) => {
  router.push(`/delivery/${item.id}`)
}

const formatDistance = (distance: any) => {
  const d = Number(distance)
  if (!Number.isFinite(d) || d <= 0) return '-'
  return d < 1 ? `${Math.round(d * 1000)}m` : `${d.toFixed(1)}km`
}

const income = (item: DmsTaskRow) => Number(item.deliveryFee || 0).toFixed(2)
const timeText = (item: DmsTaskRow) => item.completedTime || item.deliveryTime || '-'

const goBack = () => {
  router.back()
}
</script>

<template>
  <div class="history-page">
    <NavBar 
      title="配送历史"
      left-arrow
      @click-left="goBack"
    />
    
    <PullRefresh v-model="refreshing" @refresh="onRefresh">
      <List
        v-model:loading="loading"
        :finished="finished"
        finished-text="没有更多了"
        @load="loadHistory"
      >
        <div v-if="historyList.length > 0" class="history-list">
          <Card 
            v-for="item in historyList"
            :key="item.id"
            class="history-card"
            @click="handleViewDetail(item)"
          >
            <template #title>
              <div class="card-header">
                <span class="order-no">{{ item.taskNo }}</span>
                <Tag :color="taskStatusOf(item.status).color">
                  {{ taskStatusOf(item.status).label }}
                </Tag>
              </div>
            </template>

            <template #desc>
              <div class="card-info">
                <div class="info-row">
                  <span class="label">客户:</span>
                  <span class="value">{{ item.customerName || '-' }}</span>
                </div>
                <div class="info-row">
                  <span class="label">地址:</span>
                  <span class="value">{{ item.customerAddress || '-' }}</span>
                </div>
                <div class="info-row">
                  <span class="label">时间:</span>
                  <span class="value">{{ timeText(item) }}</span>
                </div>
                <div class="info-row">
                  <span class="label">里程:</span>
                  <span class="value">{{ formatDistance(item.estimatedDistance) }}</span>
                </div>
                <div v-if="Number(item.deliveryFee) > 0" class="info-row">
                  <span class="label">收入:</span>
                  <span class="value income">¥{{ income(item) }}</span>
                </div>
                <div v-if="item.remark" class="info-row">
                  <span class="label">备注:</span>
                  <span class="value remark">{{ item.remark }}</span>
                </div>
              </div>
            </template>
          </Card>
        </div>
        
        <Empty 
          v-else-if="!loading"
          description="暂无配送历史"
        />
      </List>
    </PullRefresh>
  </div>
</template>

<style lang="scss" scoped>
.history-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
}

.history-list {
  padding: 12px;
}

.history-card {
  margin-bottom: 12px;
  
  .card-header {
    display: flex;
    align-items: center;
    gap: 8px;
    
    .order-no {
      font-size: 14px;
      font-weight: 600;
    }
  }
  
  .card-info {
    .info-row {
      display: flex;
      margin-top: 4px;
      
      .label {
        width: 50px;
        color: var(--text-3, #64748b);
      }
      
      .value {
        color: var(--text-1, #0f172a);
        
        &.income {
          color: var(--danger-500, #e5484d);
          font-weight: 600;
        }
        
        &.rating {
          color: var(--warning-500, #f59e0b);
        }
        
        &.remark {
          color: var(--text-3, #64748b);
        }
      }
    }
  }
}
</style>