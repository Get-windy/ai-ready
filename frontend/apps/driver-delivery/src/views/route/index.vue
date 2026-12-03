<script setup lang="ts">
/**
 * 路线优化页 —— 候选点来自真实 DMS 任务（`/dms/task/page`）。
 *
 * 2026-11-15：删除 `/api/v1/delivery/orders` 假接口。这里只做「按优先级 + 配送里程」
 * 的本地排序建议；真正的路线规划/ETA 走后端 `/delivery/route/*`（见 my-route.vue）。
 */
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { showToast } from 'vant'
import { fetchMyTasks, taskStatusOf, type DmsTaskRow } from '@/api/dms'

const router = useRouter()

interface RoutePoint {
  task: DmsTaskRow
  sequence: number
  distanceFromPrev: number
}

const orders = ref<DmsTaskRow[]>([])
const optimizedRoute = ref<RoutePoint[]>([])
const loading = ref(false)
const optimizing = ref(false)
const currentLocation = ref({ latitude: 0, longitude: 0 })
const totalDistance = ref(0)

const distanceOf = (task: DmsTaskRow): number => {
  const d = Number(task.estimatedDistance)
  return Number.isFinite(d) && d > 0 ? d : 0
}

const coordOf = (task: DmsTaskRow) => {
  const lat = Number(task.customerLat)
  const lng = Number(task.customerLng)
  return Number.isFinite(lat) && Number.isFinite(lng) && lat !== 0 && lng !== 0 ? { lat, lng } : null
}

onMounted(() => {
  loadOrders()
  getCurrentLocation()
})

const loadOrders = async () => {
  loading.value = true
  try {
    const { records } = await fetchMyTasks({ statusList: '1,2,3,4', size: 100 })
    orders.value = records
  } catch (e: any) {
    orders.value = []
    showToast(e?.message || '加载配送任务失败')
  } finally {
    loading.value = false
  }
}

const handleNavigate = (task: DmsTaskRow) => {
  const coord = coordOf(task)
  if (!coord) {
    showToast('该任务没有客户坐标，无法导航')
    return
  }
  router.push({ path: '/navigation', query: { lat: coord.lat, lng: coord.lng, orderId: task.id, address: task.customerAddress } })
}

const handleViewDetail = (task: DmsTaskRow) => {
  router.push(`/delivery/${task.id}`)
}

const getCurrentLocation = () => {
  if (!navigator.geolocation) return
  navigator.geolocation.getCurrentPosition(
    (position) => {
      currentLocation.value = {
        latitude: position.coords.latitude,
        longitude: position.coords.longitude
      }
    },
    () => { /* 定位失败不阻塞页面，保持 0/0 由界面提示 */ }
  )
}

const optimizeRoute = () => {
  optimizing.value = true
  try {
    const candidates = orders.value.filter(o => o.status === 1 || o.status === 2 || o.status === 3 || o.status === 4)
    // 优先级高（数值大）优先；同优先级按配送里程从近到远，减少空驶
    const sorted = [...candidates].sort((a, b) => {
      const p = Number(b.priority || 0) - Number(a.priority || 0)
      return p !== 0 ? p : distanceOf(a) - distanceOf(b)
    })
    optimizedRoute.value = sorted.map((task, index) => ({
      task,
      sequence: index + 1,
      distanceFromPrev: distanceOf(task),
    }))
    totalDistance.value = optimizedRoute.value.reduce((sum, p) => sum + p.distanceFromPrev, 0)
  } finally {
    optimizing.value = false
  }
}

const startNavigation = (point: RoutePoint) => handleNavigate(point.task)

const handleSignature = (task: DmsTaskRow) => {
  router.push(`/delivery/${task.id}/sign`)
}

const refreshLocation = () => getCurrentLocation()

const formatDistance = (distance: number): string => {
  return distance < 1 ? `${Math.round(distance * 1000)}米` : `${distance.toFixed(1)}公里`
}

const qty = (v: any) => (v == null || v === '' ? '0' : String(Number(v)))
</script>

<template>
  <div class="route-page">
    <div class="page-header">
      <h1>路线优化</h1>
      <button class="refresh-btn" @click="refreshLocation">
        <svg viewBox="0 0 24 24" width="20" height="20">
          <path fill="currentColor" d="M12 8c-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4-1.79-4-4-4zm8.94 3A8.994 8.994 0 0013 3.06V1h-2v2.06A8.994 8.994 0 003.06 11H1v2h2.06A8.994 8.994 0 0011 20.94V23h2v-2.06A8.994 8.994 0 0020.94 13H23v-2h-2.06zM12 19c-3.87 0-7-3.13-7-7s3.13-7 7-7 7 3.13 7 7-3.13 7-7 7z"/>
        </svg>
        定位
      </button>
    </div>
    
    <div class="location-info">
      <div class="current-location">
        <svg viewBox="0 0 24 24" width="16" height="16">
          <path fill="#2f6bff" d="M12 2C8.13 2 5 5.13 5 9c0 5.25 7 13 7 13s7-7.75 7-13c0-3.87-3.13-7-7-7zm0 9.5c-1.38 0-2.5-1.12-2.5-2.5s1.12-2.5 2.5-2.5 2.5 1.12 2.5 2.5-1.12 2.5-2.5 2.5z"/>
        </svg>
        <span>当前位置: {{ currentLocation.latitude.toFixed(4) }}°N, {{ currentLocation.longitude.toFixed(4) }}°E</span>
      </div>
      <div class="order-count">
        待处理任务: <strong>{{ orders.length }}</strong> 个
      </div>
    </div>

    <div class="optimize-section" v-if="optimizedRoute.length === 0">
      <button
        class="optimize-btn"
        :disabled="optimizing || orders.length === 0"
        @click="optimizeRoute"
      >
        <svg v-if="!optimizing" viewBox="0 0 24 24" width="24" height="24">
          <path fill="currentColor" d="M19 11h-6V5h-2v6H5v2h6v6h2v-6h6z"/>
        </svg>
        <div v-if="optimizing" class="spinner"></div>
        {{ optimizing ? '正在优化...' : '开始路线优化' }}
      </button>
      
      <div class="tips">
        <p>
          <van-icon name="info-o" class="tips-icon" aria-hidden="true" />
          <span>提示：系统将根据订单优先级、距离和时间自动规划最优配送路线</span>
        </p>
      </div>
    </div>
    
    <div class="route-result" v-if="optimizedRoute.length > 0">
      <div class="route-summary">
        <div class="summary-item">
          <span class="label">总距离</span>
          <span class="value">{{ formatDistance(totalDistance) }}</span>
        </div>
        <div class="summary-item">
          <span class="label">配送点数</span>
          <span class="value">{{ optimizedRoute.length }}个</span>
        </div>
      </div>
      
      <div class="route-list">
        <div
          v-for="point in optimizedRoute"
          :key="point.task.id"
          class="route-point"
        >
          <div class="point-header">
            <span class="sequence">{{ point.sequence }}</span>
            <span class="order-no">{{ point.task.taskNo }}</span>
            <span class="priority" v-if="Number(point.task.priority) > 0">优先</span>
          </div>

          <div class="point-body">
            <div class="customer-info">
              <span class="name">{{ point.task.customerName || '-' }}</span>
              <span class="phone">{{ point.task.customerPhone || '' }}</span>
            </div>

            <div class="address-info">
              <svg viewBox="0 0 24 24" width="14" height="14">
                <path style="fill: var(--text-4)" d="M12 2C8.13 2 5 5.13 5 9c0 5.25 7 13 7 13s7-7.75 7-13c0-3.87-3.13-7-7-7z"/>
              </svg>
              <span>{{ point.task.customerAddress || '-' }}</span>
            </div>

            <div class="items-info">
              数量: {{ qty(point.task.totalQuantity) }} · 状态: {{ taskStatusOf(point.task.status).label }}
            </div>

            <div class="time-info">
              <span>配送里程: {{ formatDistance(point.distanceFromPrev) }}</span>
            </div>
          </div>

          <div class="point-actions">
            <button class="nav-btn" @click="startNavigation(point)">
              <svg viewBox="0 0 24 24" width="16" height="16">
                <path fill="currentColor" d="M12 2L4.5 20.29l.71.71L12 18l6.79 3 .71-.71z"/>
              </svg>
              导航
            </button>
            <button class="sign-btn" @click="handleSignature(point.task)">
              <svg viewBox="0 0 24 24" width="16" height="16">
                <path fill="currentColor" d="M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04c.39-.39.39-1.02 0-1.41l-2.34-2.34c-.39-.39-1.02-.39-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z"/>
              </svg>
              签收
            </button>
          </div>
        </div>
      </div>
      
      <button class="reoptimize-btn" @click="optimizedRoute = []">
        重新规划
      </button>
    </div>
    
    <div class="order-list" v-if="!loading && optimizedRoute.length === 0">
      <h3>待处理任务</h3>
      <div
        v-for="task in orders"
        :key="task.id"
        class="order-card"
      >
        <div class="order-header">
          <span class="order-no">{{ task.taskNo }}</span>
          <span class="priority-badge" v-if="Number(task.priority) > 0">优先配送</span>
        </div>

        <div class="order-body" @click="handleViewDetail(task)">
          <div class="customer">{{ task.customerName || '-' }} - {{ task.customerPhone || '' }}</div>
          <div class="address">{{ task.customerAddress || '-' }}</div>
          <div class="items">{{ qty(task.totalQuantity) }} 件商品 · {{ taskStatusOf(task.status).label }}</div>
          <div class="distance" v-if="distanceOf(task) > 0">配送里程: {{ formatDistance(distanceOf(task)) }}</div>
        </div>
      </div>
    </div>
    
    <div class="loading-state" v-if="loading">
      <div class="spinner"></div>
      <p>加载订单...</p>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.route-page {
  padding: 16px;
  background: var(--surface-sunken);
  min-height: 100vh;
  min-height: 100dvh;
}

.page-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 16px;
  
  h1 {
    font-size: 18px;
    font-weight: 600;
    color: var(--text-1);
  }
  
  .refresh-btn {
    display: flex;
    align-items: center;
    gap: 4px;
    /* 触控目标 ≥44×44px */
    min-height: 44px;
    min-width: 44px;
    padding: 8px 14px;
    background: var(--surface);
    border: 1px solid var(--border-default);
    border-radius: var(--radius-control);
    color: var(--text-1);
    cursor: pointer;
    font-size: 13px;
  }
}

.location-info {
  background: var(--surface);
  padding: 12px 16px;
  border-radius: var(--radius-control);
  margin-bottom: 16px;
  
  .current-location {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 12px;
    color: var(--text-2);
    margin-bottom: 8px;
  }
  
  .order-count {
    font-size: 14px;
    color: var(--text-1);
    
    strong {
      color: var(--brand-500);
      font-size: 18px;
    }
  }
}

.optimize-section {
  text-align: center;
  padding: 40px 20px;
  
  .optimize-btn {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    padding: 16px 32px;
    background: var(--brand-500);
    color: #fff;
    border: none;
    border-radius: var(--radius-control);
    font-size: 16px;
    cursor: pointer;
    
    &:disabled {
      background: var(--text-4);
      cursor: not-allowed;
    }
    
    .spinner {
      width: 20px;
      height: 20px;
      border: 2px solid #fff;
      border-top-color: transparent;
      border-radius: 50%;
      animation: spin 1s linear infinite;
    }
  }
  
  .tips {
    margin-top: 16px;
    color: var(--text-3);
    font-size: 13px;

    p {
      display: flex;
      align-items: flex-start;
      gap: 6px;
      line-height: 1.5;
    }

    .tips-icon {
      flex: none;
      margin-top: 1px;
      font-size: 15px;
      color: var(--brand-500);
    }
  }
}

.route-result {
  .route-summary {
    display: flex;
    gap: 12px;
    margin-bottom: 16px;
    
    .summary-item {
      flex: 1;
      background: var(--surface);
      padding: 12px;
      border-radius: var(--radius-control);
      text-align: center;
      
      .label {
        font-size: 12px;
        color: var(--text-3);
      }
      
      .value {
        font-size: 16px;
        font-weight: 600;
        color: var(--brand-500);
        margin-top: 4px;
      }
    }
  }
  
  .route-list {
    .route-point {
      background: var(--surface);
      border-radius: var(--radius-control);
      margin-bottom: 12px;
      overflow: hidden;
      
      .point-header {
        display: flex;
        align-items: center;
        gap: 8px;
        padding: 12px 16px;
        background: var(--surface-sunken);
        
        .sequence {
          width: 24px;
          height: 24px;
          background: var(--brand-500);
          color: #fff;
          border-radius: 50%;
          display: flex;
          align-items: center;
          justify-content: center;
          font-size: 12px;
          font-weight: 600;
        }
        
        .order-no {
          font-size: 14px;
          font-weight: 600;
          color: var(--text-1);
        }
        
        .priority {
          padding: 2px 8px;
          background: var(--warning-500);
          color: #fff;
          font-size: 10px;
          border-radius: var(--radius-xs);
        }
      }
      
      .point-body {
        padding: 16px;
        
        .customer-info {
          margin-bottom: 8px;
          
          .name {
            font-size: 14px;
            font-weight: 600;
            color: var(--text-1);
          }
          
          .phone {
            font-size: 12px;
            color: var(--text-3);
            margin-left: 8px;
          }
        }
        
        .address-info {
          display: flex;
          align-items: center;
          gap: 4px;
          font-size: 12px;
          color: var(--text-2);
          margin-bottom: 8px;
        }
        
        .items-info {
          font-size: 12px;
          color: var(--text-3);
          margin-bottom: 8px;
        }
        
        .time-info {
          display: flex;
          gap: 16px;
          font-size: 12px;
          color: var(--brand-500);
        }
      }
      
      .point-actions {
        display: flex;
        gap: 8px;
        padding: 12px 16px;
        border-top: 1px solid var(--border-subtle);
        
        .nav-btn, .sign-btn {
          flex: 1;
          display: flex;
          align-items: center;
          justify-content: center;
          gap: 4px;
          min-height: 44px;
          padding: 10px;
          border: none;
          border-radius: var(--radius-control);
          font-size: 14px;
          cursor: pointer;
        }
        
        .nav-btn {
          background: var(--brand-500);
          color: #fff;
        }
        
        .sign-btn {
          background: var(--success-500);
          color: #fff;
        }
      }
    }
  }
  
  .reoptimize-btn {
    width: 100%;
    min-height: 44px;
    padding: 12px;
    background: var(--surface-sunken);
    border: 1px solid var(--border-default);
    border-radius: var(--radius-control);
    font-size: 14px;
    color: var(--text-2);
    cursor: pointer;
    margin-top: 16px;
  }
}

.order-list {
  h3 {
    font-size: 14px;
    color: var(--text-3);
    margin-bottom: 12px;
  }
  
  .order-card {
    background: var(--surface);
    border-radius: var(--radius-control);
    padding: 16px;
    margin-bottom: 12px;
    
    .order-header {
      display: flex;
      justify-content: space-between;
      margin-bottom: 12px;
      
      .order-no {
        font-size: 14px;
        font-weight: 600;
        color: var(--text-1);
      }
      
      .priority-badge {
        padding: 2px 8px;
        background: var(--warning-500);
        color: #fff;
        font-size: 10px;
        border-radius: var(--radius-xs);
      }
    }
    
    .order-body {
      font-size: 12px;
      color: var(--text-2);
      
      .customer { margin-bottom: 4px; }
      .address { margin-bottom: 4px; color: var(--text-3); }
      .items { margin-bottom: 4px; }
      .distance { color: var(--brand-500); }
    }
  }
}

.loading-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 40px;
  
  .spinner {
    width: 32px;
    height: 32px;
    border: 3px solid var(--border-subtle);
    border-top-color: var(--brand-500);
    border-radius: 50%;
    animation: spin 1s linear infinite;
  }
  
  p {
    margin-top: 12px;
    color: var(--text-3);
  }
}

@keyframes spin {
  to { transform: rotate(360deg); }
}
</style>