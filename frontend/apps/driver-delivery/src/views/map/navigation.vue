<script setup lang="ts">
/**
 * 导航页 —— 目标点来自真实 DMS 任务（`GET /api/dms/task/{id}`）。
 *
 * 兼容两个入口：
 *   · `/map/navigation/:id`（列表/详情进入，按任务取 customerLat/customerLng）
 *   · `/navigation?orderId=&lat=&lng=&address=`（路线页带坐标进入，不再二次请求）
 */
import { ref, onMounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { NavBar, Button, showToast, showLoadingToast, closeToast } from 'vant'
import AMapLoader from '@amap/amap-jsapi-loader'
import { dmsApi } from '@/api/dms'

const router = useRouter()
const route = useRoute()

const taskId = (route.params.id || route.query.orderId) as string | undefined
const task = ref<any>(null)
const map = ref<any>(null)
const currentLocation = ref<{ lat: number; lng: number } | null>(null)

const queryLat = Number(route.query.lat)
const queryLng = Number(route.query.lng)
const target = ref<{ lat: number; lng: number } | null>(
  Number.isFinite(queryLat) && Number.isFinite(queryLng) ? { lat: queryLat, lng: queryLng } : null,
)

const targetAddress = () => task.value?.customerAddress || String(route.query.address || '')

onMounted(async () => {
  showLoadingToast({ message: '加载中...', forbidClick: true })
  try {
    if (taskId) {
      const res: any = await dmsApi.getTaskDetail(taskId)
      task.value = res?.data ?? res ?? null
      const lat = Number(task.value?.customerLat)
      const lng = Number(task.value?.customerLng)
      if (Number.isFinite(lat) && Number.isFinite(lng) && lat !== 0 && lng !== 0) {
        target.value = { lat, lng }
      }
    }
    if (!target.value) {
      showToast('该任务没有客户坐标，无法导航')
      return
    }
    await initMap()
  } catch (e: any) {
    showToast(e?.message || '加载任务位置失败')
  } finally {
    closeToast()
  }
})

const initMap = async () => {
  try {
    const AMap = await AMapLoader.load({
      key: import.meta.env.VITE_AMAP_KEY || '',
      version: '2.0',
      plugins: ['AMap.Geolocation', 'AMap.Marker', 'AMap.Navigation']
    })

    map.value = new AMap.Map('map-container', {
      zoom: 15,
      center: [target.value!.lng, target.value!.lat],
    })

    const geolocation = new AMap.Geolocation({
      enableHighAccuracy: true,
      timeout: 10000
    })

    geolocation.getCurrentPosition((status: string, result: any) => {
      if (status === 'complete') {
        currentLocation.value = {
          lat: result.position.lat,
          lng: result.position.lng
        }

        new AMap.Marker({
          position: [result.position.lng, result.position.lat],
          title: '当前位置',
          icon: new AMap.Icon({
            size: new AMap.Size(25, 34),
            image: 'https://a.amap.com/jsapi_demos/static/demo-center/icons/poi-marker-red.png'
          })
        }).addTo(map.value)
      }
    })

    new AMap.Marker({
      position: [target.value!.lng, target.value!.lat],
      title: targetAddress(),
      icon: new AMap.Icon({
        size: new AMap.Size(25, 34),
        image: 'https://a.amap.com/jsapi_demos/static/demo-center/icons/poi-marker-default.png'
      })
    }).addTo(map.value)

    map.value.plugin('AMap.Navigation', () => {
      const navigation = new AMap.Navigation({
        target: [target.value!.lng, target.value!.lat],
        panel: 'navigation-panel'
      })
      map.value.addControl(navigation)
    })

  } catch (error) {
    console.error('地图加载失败:', error)
    showToast({ type: 'fail', message: '地图加载失败' })
  }
}

const handleStartNavigation = () => {
  if (!currentLocation.value || !target.value) {
    showToast({ type: 'fail', message: '无法获取位置信息' })
    return
  }

  const url = `https://uri.amap.com/navigation?from=${currentLocation.value.lng},${currentLocation.value.lat},当前位置&to=${target.value.lng},${target.value.lat},${targetAddress()}&mode=car&policy=1&src=企智连配送`

  window.open(url, '_blank')
}

const handleCallCustomer = () => {
  if (task.value?.customerPhone) {
    window.location.href = `tel:${task.value.customerPhone}`
  }
}
</script>

<template>
  <div class="navigation-page">
    <NavBar 
      title="导航" 
      left-arrow
      @click-left="router.back()"
    />
    
    <div id="map-container" class="map-container"></div>
    
    <div class="navigation-info">
      <div class="info-card">
        <div class="info-title">配送地址</div>
        <div class="info-address">{{ targetAddress() }}</div>
        <div class="info-customer">
          {{ task?.customerName || '-' }} - {{ task?.customerPhone || '-' }}
        </div>
      </div>
      
      <div class="action-buttons">
        <Button 
          type="primary" 
          size="large"
          icon="location-o"
          @click="handleStartNavigation"
        >
          开始导航
        </Button>
        <Button 
          type="default" 
          size="large"
          icon="phone-o"
          @click="handleCallCustomer"
        >
          联系客户
        </Button>
      </div>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.navigation-page {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
}

.map-container {
  flex: 1;
  min-height: 300px;
}

.navigation-info {
  background: var(--surface, #fff);
  padding: 16px;
  
  .info-card {
    padding: 12px;
    background: var(--surface-sunken, #f5f7fb);
    border-radius: 8px;
    
    .info-title {
      font-size: 14px;
      color: var(--text-3, #64748b);
    }
    
    .info-address {
      font-size: 16px;
      color: var(--text-1, #0f172a);
      margin-top: 8px;
    }
    
    .info-customer {
      font-size: 14px;
      color: var(--brand-500, #2f6bff);
      margin-top: 4px;
    }
  }
  
  .action-buttons {
    display: flex;
    gap: 12px;
    margin-top: 16px;
  }
}
</style>