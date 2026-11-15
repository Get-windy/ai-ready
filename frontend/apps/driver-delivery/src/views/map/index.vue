<script setup lang="ts">
/**
 * 配送地图 —— 真实读取当前司机未完结任务（`/dms/task/page`）。
 *
 * 2026-11-15：删除 `api.delivery.getMapPoints()` 假接口与内置假坐标；
 * 坐标来自 `DmsTask.customerLat/customerLng`，没有坐标的任务不臆造位置。
 */
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { NavBar, Card, Tag, Empty, showLoadingToast, closeToast, showToast } from 'vant'
import { fetchMyTasks, taskStatusOf, type DmsTaskRow } from '@/api/dms'

const router = useRouter()

interface DeliveryPoint {
  id: string
  taskNo: string
  customerName: string
  address: string
  location: { lat: number; lng: number } | null
  status: number
}

const deliveryPoints = ref<DeliveryPoint[]>([])
const loading = ref(false)

const loadDeliveryPoints = async () => {
  loading.value = true
  showLoadingToast({ message: '加载中...', forbidClick: true })
  try {
    const { records } = await fetchMyTasks({ statusList: '1,2,3,4', size: 100 })
    deliveryPoints.value = records.map((t: DmsTaskRow) => {
      const lat = Number(t.customerLat)
      const lng = Number(t.customerLng)
      const hasLocation = Number.isFinite(lat) && Number.isFinite(lng) && lat !== 0 && lng !== 0
      return {
        id: String(t.id),
        taskNo: t.taskNo,
        customerName: t.customerName || '-',
        address: t.customerAddress || '-',
        location: hasLocation ? { lat, lng } : null,
        status: Number(t.status),
      }
    })
  } catch (e: any) {
    deliveryPoints.value = []
    showToast(e?.message || '加载配送任务失败')
  } finally {
    loading.value = false
    closeToast()
  }
}

onMounted(loadDeliveryPoints)

const handlePointClick = (point: DeliveryPoint) => router.push(`/delivery/${point.id}`)

const handleNavigate = (point: DeliveryPoint) => {
  if (!point.location) {
    showToast('该任务没有客户坐标，无法导航')
    return
  }
  router.push({
    path: '/navigation',
    query: { orderId: point.id, lat: point.location.lat, lng: point.location.lng, address: point.address },
  })
}

const pendingCount = () => deliveryPoints.value.filter(p => p.status === 1).length
const inProgressCount = () => deliveryPoints.value.filter(p => p.status >= 2 && p.status <= 4).length
</script>

<template>
  <div class="map-page">
    <NavBar title="配送地图" />
    
    <div class="map-container">
      <div class="map-placeholder">
        <div class="map-info">
          <div class="map-title">配送路线总览</div>
          <div class="map-desc">点击下方任务卡片查看详情或导航</div>
        </div>
        
        <div class="map-stats">
          <div class="stat-item">
            <div class="stat-value">{{ deliveryPoints.length }}</div>
            <div class="stat-label">配送点</div>
          </div>
          <div class="stat-item">
            <div class="stat-value">{{ pendingCount() }}</div>
            <div class="stat-label">待接单</div>
          </div>
          <div class="stat-item">
            <div class="stat-value">{{ inProgressCount() }}</div>
            <div class="stat-label">进行中</div>
          </div>
        </div>
      </div>
    </div>
    
    <div class="delivery-list">
      <div class="list-header">
        <span class="header-title">配送任务列表</span>
      </div>
      
      <Empty v-if="deliveryPoints.length === 0 && !loading" description="暂无配送任务" />
      
      <Card 
        v-for="point in deliveryPoints"
        :key="point.id"
        class="point-card"
        @click="handlePointClick(point)"
      >
        <template #title>
          <div class="point-header">
            <span class="point-no">{{ point.taskNo }}</span>
            <Tag :color="taskStatusOf(point.status).color">
              {{ taskStatusOf(point.status).label }}
            </Tag>
          </div>
        </template>
        
        <template #desc>
          <div class="point-info">
            <div class="info-row">
              <span class="label">客户:</span>
              <span class="value">{{ point.customerName }}</span>
            </div>
            <div class="info-row">
              <span class="label">地址:</span>
              <span class="value">{{ point.address }}</span>
            </div>
          </div>
        </template>
        
        <template #footer>
          <div class="point-actions">
            <button class="action-btn primary" @click.stop="handleNavigate(point)">
              导航
            </button>
            <button class="action-btn" @click.stop="handlePointClick(point)">
              详情
            </button>
          </div>
        </template>
      </Card>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.map-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
  padding-bottom: 60px;
}

.map-container {
  height: 200px;
  background: linear-gradient(135deg, var(--brand-500, #2f6bff), #4facfe);
  
  .map-placeholder {
    height: 100%;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    color: #fff;
    
    .map-info {
      text-align: center;
      
      .map-title {
        font-size: 18px;
        font-weight: 600;
      }
      
      .map-desc {
        font-size: 14px;
        margin-top: 8px;
        opacity: 0.8;
      }
    }
    
    .map-stats {
      display: flex;
      gap: 24px;
      margin-top: 16px;
      
      .stat-item {
        text-align: center;
        
        .stat-value {
          font-size: 24px;
          font-weight: 600;
        }
        
        .stat-label {
          font-size: 12px;
          margin-top: 4px;
          opacity: 0.8;
        }
      }
    }
  }
}

.delivery-list {
  padding: 12px;
  
  .list-header {
    margin-bottom: 12px;
    
    .header-title {
      font-size: 16px;
      font-weight: 600;
      color: var(--text-1, #0f172a);
    }
  }
}

.point-card {
  margin-bottom: 12px;
  
  .point-header {
    display: flex;
    align-items: center;
    gap: 8px;
    
    .point-no {
      font-size: 14px;
      font-weight: 600;
    }
  }
  
  .point-info {
    .info-row {
      display: flex;
      margin-top: 4px;
      
      .label {
        width: 50px;
        color: var(--text-3, #64748b);
      }
      
      .value {
        color: var(--text-1, #0f172a);
      }
    }
  }
  
  .point-actions {
    display: flex;
    gap: 8px;
    justify-content: flex-end;
    
    .action-btn {
      padding: 4px 12px;
      font-size: 12px;
      border-radius: 4px;
      background: var(--surface, #fff);
      border: 1px solid var(--border-default, #e2e8f0);
      color: var(--text-1, #0f172a);
      
      &.primary {
        background: var(--brand-500, #2f6bff);
        border-color: var(--brand-500, #2f6bff);
        color: #fff;
      }
    }
  }
}
</style>