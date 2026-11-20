<script setup lang="ts">
/**
 * 配送地图总览 —— 真实高德地图 + 当前司机未完结任务（状态 1~4）。
 *
 * 坐标只认真实值：`DmsTask.customerLat/customerLng` 缺失、非数字或 (0,0) 一律视为
 * 「无客户坐标」，不上图、不臆造位置，仅在列表中提示。
 * Key 来自 `VITE_AMAP_KEY`；未配置或脚本加载失败时地图区显示可读的降级说明，
 * 任务列表与统计不受影响，避免白屏。
 */
import { computed, nextTick, onActivated, onBeforeUnmount, onDeactivated, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { NavBar, Card, Tag, Empty, Icon, showLoadingToast, closeToast, showToast } from 'vant'
import { fetchMyTasks, taskStatusOf, type DmsTaskRow } from '@/api/dms'
import { hasAMapKey, loadAMap } from '@/utils/amap'

interface GeoPoint {
  lat: number
  lng: number
}

interface DeliveryPoint {
  id: string
  taskNo: string
  customerName: string
  address: string
  location: GeoPoint | null
  status: number
}

type MapStatus = 'loading' | 'ready' | 'no-task' | 'no-coords' | 'no-key' | 'task-error' | 'error'

/** 地图初始视口（随后一定 setFitView 到真实任务点，仅作为加载时的占位中心）。 */
const DEFAULT_CENTER: [number, number] = [116.397428, 39.90923]

const router = useRouter()

const deliveryPoints = ref<DeliveryPoint[]>([])
const loading = ref(false)
const taskError = ref('')
const mapStatus = ref<MapStatus>('loading')
const mapError = ref('')
const mapEl = ref<HTMLElement | null>(null)
const activePointId = ref('')
const pageActive = ref(false)
const taskLoaded = ref(false)

let mapInstance: any = null
let infoWindow: any = null
let amapNs: any = null
let markers: any[] = []
let loadSeq = 0
let unmounted = false

const locatedPoints = computed(() => deliveryPoints.value.filter((p) => p.location))
const missingCoordCount = computed(() => deliveryPoints.value.length - locatedPoints.value.length)
const pendingCount = computed(() => deliveryPoints.value.filter((p) => p.status === 1).length)
const inProgressCount = computed(
  () => deliveryPoints.value.filter((p) => p.status >= 2 && p.status <= 4).length,
)

const fallbackIcon = computed(() => {
  switch (mapStatus.value) {
    case 'loading':
      return 'clock-o'
    case 'no-task':
      return 'todo-list-o'
    case 'no-coords':
      return 'location-o'
    default:
      return 'warning-o'
  }
})

const fallbackTitle = computed(() => {
  switch (mapStatus.value) {
    case 'loading':
      return '地图加载中'
    case 'no-task':
      return '暂无未完结任务'
    case 'no-coords':
      return '任务缺少客户坐标'
    case 'no-key':
      return '未配置高德 Key，地图不可用'
    case 'task-error':
      return '配送任务加载失败'
    case 'error':
      return '地图加载失败'
    default:
      return '地图未就绪'
  }
})

const fallbackDesc = computed(() => {
  switch (mapStatus.value) {
    case 'loading':
      return '正在读取任务并初始化地图...'
    case 'no-task':
      return '当前账号没有已分配 / 已接单 / 取货中 / 配送中的任务。'
    case 'no-coords':
      return `共 ${deliveryPoints.value.length} 个未完结任务，但客户坐标缺失，地图无法展示位置。请补全客户坐标后重试，列表仍可查看。`
    case 'no-key':
      return '请配置环境变量 VITE_AMAP_KEY（高德 Web 端 JS API Key）后重新构建。任务列表仍可查看，导航页也需要同一个 Key。'
    case 'task-error':
      return `${taskError.value}。请检查网络或重新登录后重试。`
    case 'error':
      return `高德地图脚本加载失败${mapError.value ? `：${mapError.value}` : ''}。请检查网络、Key 域名白名单或 VITE_AMAP_SECURITY_CODE；任务列表仍可查看。`
    default:
      return ''
  }
})

const seqOf = (point: DeliveryPoint): number | null => {
  if (!point.location) return null
  const index = locatedPoints.value.findIndex((p) => p.id === point.id)
  return index >= 0 ? index + 1 : null
}

const handlePointClick = (point: DeliveryPoint) => {
  router.push(`/delivery/${point.id}`)
}

const handleNavigate = (point: DeliveryPoint) => {
  if (!point.location) {
    showToast('该任务没有客户坐标，无法导航')
    return
  }
  router.push({
    path: '/navigation',
    query: {
      orderId: point.id,
      lat: point.location.lat,
      lng: point.location.lng,
      address: point.address,
    },
  })
}

const focusPoint = (point: DeliveryPoint) => {
  if (!point.location) {
    showToast('该任务没有客户坐标，无法在地图定位')
    return
  }
  if (!mapInstance) {
    showToast('地图当前不可用，可在下方列表查看任务')
    return
  }
  mapInstance.setZoomAndCenter(16, [point.location.lng, point.location.lat], false, 300)
  openInfo(point)
}

const buildMarkerContent = (point: DeliveryPoint, seq: number): HTMLElement => {
  const color = taskStatusOf(point.status).color
  const el = document.createElement('div')
  el.style.cssText = [
    'width:26px',
    'height:26px',
    'border-radius:50%',
    'border:2px solid #fff',
    `background:${color}`,
    'color:#fff',
    'font-size:12px',
    'font-weight:600',
    'line-height:22px',
    'text-align:center',
    'box-shadow:0 2px 6px rgba(15,23,42,.35)',
    'cursor:pointer',
    'user-select:none',
  ].join(';')
  el.textContent = String(seq)
  el.title = `${point.taskNo} ${point.customerName}`
  return el
}

const infoRow = (label: string, value: string): HTMLElement => {
  const row = document.createElement('div')
  row.style.cssText = 'display:flex;gap:6px;margin-top:4px;font-size:12px;line-height:1.5;'
  const labelEl = document.createElement('span')
  labelEl.style.cssText = 'color:#64748b;flex:0 0 auto;'
  labelEl.textContent = label
  const valueEl = document.createElement('span')
  valueEl.style.cssText = 'color:#0f172a;word-break:break-all;'
  valueEl.textContent = value || '-'
  row.append(labelEl, valueEl)
  return row
}

const infoButton = (text: string, primary: boolean, onClick: () => void): HTMLElement => {
  const btn = document.createElement('button')
  btn.type = 'button'
  btn.textContent = text
  btn.style.cssText = [
    'padding:4px 12px',
    'font-size:12px',
    'border-radius:4px',
    'cursor:pointer',
    `border:1px solid ${primary ? '#2f6bff' : '#dbe3ef'}`,
    `background:${primary ? '#2f6bff' : '#fff'}`,
    `color:${primary ? '#fff' : '#0f172a'}`,
  ].join(';')
  btn.addEventListener('click', onClick)
  return btn
}

const buildInfoContent = (point: DeliveryPoint): HTMLElement => {
  const wrap = document.createElement('div')
  wrap.style.cssText = 'min-width:200px;max-width:260px;padding:2px 0;'

  const title = document.createElement('div')
  title.style.cssText = 'font-size:14px;font-weight:600;color:#0f172a;'
  title.textContent = point.customerName || '-'
  wrap.appendChild(title)
  wrap.appendChild(infoRow('任务号', point.taskNo))
  wrap.appendChild(infoRow('地址', point.address))

  const actions = document.createElement('div')
  actions.style.cssText = 'display:flex;gap:8px;justify-content:flex-end;margin-top:10px;'
  actions.appendChild(infoButton('详情', false, () => handlePointClick(point)))
  if (point.location) {
    actions.appendChild(infoButton('导航', true, () => handleNavigate(point)))
  }
  wrap.appendChild(actions)
  return wrap
}

const openInfo = (point: DeliveryPoint) => {
  if (!mapInstance || !infoWindow || !point.location) return
  activePointId.value = point.id
  infoWindow.setContent(buildInfoContent(point))
  infoWindow.open(mapInstance, [point.location.lng, point.location.lat])
}

const clearMarkers = () => {
  if (mapInstance && markers.length) {
    try {
      mapInstance.remove(markers)
    } catch (e) {
      console.warn('[map] 清理旧标记失败', e)
    }
  }
  markers = []
}

const syncMarkers = () => {
  if (!mapInstance || !amapNs) return
  clearMarkers()
  const points = locatedPoints.value
  if (!points.length) return

  points.forEach((point, index) => {
    const marker = new amapNs.Marker({
      position: [point.location!.lng, point.location!.lat],
      zIndex: 100 + index,
      content: buildMarkerContent(point, index + 1),
      extData: { pointId: point.id },
    })
    marker.on('click', () => openInfo(point))
    marker.setMap(mapInstance)
    markers.push(marker)
  })

  // 自动包围所有真实任务点；单点时用 15 级视角，避免过度放大。
  if (points.length === 1) {
    const only = points[0].location!
    mapInstance.setZoomAndCenter(15, [only.lng, only.lat], false, 300)
  } else {
    mapInstance.setFitView(markers, false, [70, 70, 70, 70], 15)
  }
}

const destroyMap = () => {
  if (infoWindow) {
    try {
      infoWindow.close()
    } catch (e) {
      /* 实例可能已随地图销毁 */
    }
    infoWindow = null
  }
  if (mapInstance) {
    try {
      mapInstance.clearMap()
      mapInstance.destroy()
    } catch (e) {
      console.warn('[map] 销毁地图实例失败', e)
    }
    mapInstance = null
  }
  amapNs = null
  markers = []
  activePointId.value = ''
}

const initMap = async () => {
  if (!pageActive.value || !mapEl.value || mapInstance) return
  mapStatus.value = 'loading'
  mapError.value = ''
  // 容器在 loading 态也保持可见（上方由「地图加载中」提示覆盖），
  // 保证交给 AMap 时已有实际尺寸，同时不会出现空白区域。
  await nextTick()
  if (unmounted || !pageActive.value || !mapEl.value) return

  try {
    const AMap = await loadAMap()
    if (unmounted || !pageActive.value || !mapEl.value || mapInstance) return
    amapNs = AMap
    mapInstance = new AMap.Map(mapEl.value, {
      zoom: 11,
      center: DEFAULT_CENTER,
      viewMode: '2D',
      resizeEnable: true,
    })
    mapInstance.on('click', () => {
      activePointId.value = ''
    })
    infoWindow = new AMap.InfoWindow({
      offset: new AMap.Pixel(0, -14),
      closeWhenClickMap: true,
    })
    syncMarkers()
    mapStatus.value = 'ready'
  } catch (e: any) {
    console.error('[map] 高德地图加载失败', e)
    destroyMap()
    mapStatus.value = 'error'
    mapError.value = e?.message || '未知错误'
    showToast({ type: 'fail', message: '地图加载失败，可继续查看任务列表' })
  }
}

const applyMapState = async () => {
  if (unmounted || !pageActive.value) return
  if (taskError.value) {
    destroyMap()
    mapStatus.value = 'task-error'
    return
  }
  if (!deliveryPoints.value.length) {
    destroyMap()
    mapStatus.value = 'no-task'
    return
  }
  if (!hasAMapKey()) {
    destroyMap()
    mapStatus.value = 'no-key'
    return
  }
  if (!locatedPoints.value.length) {
    destroyMap()
    mapStatus.value = 'no-coords'
    return
  }
  if (mapInstance) {
    mapStatus.value = 'ready'
    syncMarkers()
    return
  }
  await initMap()
}

const normalizePoint = (task: DmsTaskRow): DeliveryPoint => {
  const lat = Number(task.customerLat)
  const lng = Number(task.customerLng)
  const hasLocation = Number.isFinite(lat) && Number.isFinite(lng) && lat !== 0 && lng !== 0
  return {
    id: String(task.id),
    taskNo: task.taskNo,
    customerName: task.customerName || '-',
    address: task.customerAddress || '-',
    location: hasLocation ? { lat, lng } : null,
    status: Number(task.status),
  }
}

const loadDeliveryPoints = async (silent = false) => {
  const seq = ++loadSeq
  taskError.value = ''
  if (!silent) {
    loading.value = true
    showLoadingToast({ message: '加载中...', forbidClick: true, duration: 0 })
  }

  let errorMessage = ''
  try {
    const { records } = await fetchMyTasks({ statusList: '1,2,3,4', size: 100 })
    if (seq !== loadSeq) return
    deliveryPoints.value = records.map(normalizePoint)
  } catch (e: any) {
    if (seq !== loadSeq) return
    deliveryPoints.value = []
    errorMessage = e?.message || '加载配送任务失败'
    taskError.value = errorMessage
  } finally {
    // 加载提示必须关掉（即使本次结果已被更新的请求取代，也不能留下常驻 Toast）
    if (!silent) closeToast()
    if (seq === loadSeq) {
      loading.value = false
      taskLoaded.value = true
      if (!silent && errorMessage) showToast(errorMessage)
    }
  }
}

const refreshMap = async (silent: boolean) => {
  // 没有可用地图实例时先回到「加载中」，避免容器短暂空白却显示“已就绪”。
  if (!mapInstance) mapStatus.value = 'loading'
  await loadDeliveryPoints(silent)
  await nextTick()
  if (unmounted || !pageActive.value) return
  await applyMapState()
}

const retryMap = async () => {
  if (!hasAMapKey()) {
    showToast('未配置高德 Key，请先配置 VITE_AMAP_KEY')
    return
  }
  await refreshMap(true)
}

onMounted(() => {
  pageActive.value = true
  void refreshMap(false)
})

onActivated(() => {
  pageActive.value = true
  // 首次挂载由 onMounted 负责；从其它 tab 切回时地图已在 deactivated 销毁，
  // 这里按最新任务数据重建，避免保留过期点位。
  if (!taskLoaded.value) return
  void refreshMap(true)
})

onDeactivated(() => {
  pageActive.value = false
  destroyMap()
})

onBeforeUnmount(() => {
  unmounted = true
  pageActive.value = false
  destroyMap()
})
</script>

<template>
  <div class="map-page">
    <NavBar title="配送地图" />

    <div class="map-panel">
      <div ref="mapEl" v-show="mapStatus === 'ready' || mapStatus === 'loading'" class="map-box"></div>

      <div v-if="mapStatus === 'ready'" class="map-overlay">
        点击地图标记查看客户信息，可跳详情或导航
      </div>

      <div v-if="mapStatus === 'ready' && missingCoordCount > 0" class="map-warn">
        {{ missingCoordCount }} 个任务缺少客户坐标，未在地图显示
      </div>

      <div v-if="mapStatus !== 'ready'" class="map-fallback">
        <Icon :name="fallbackIcon" size="32" class="fallback-icon" />
        <div class="fallback-title">{{ fallbackTitle }}</div>
        <div class="fallback-desc">{{ fallbackDesc }}</div>
        <button
          v-if="mapStatus === 'error' || mapStatus === 'no-coords'"
          type="button"
          class="retry-btn"
          @click="retryMap"
        >
          重试
        </button>
      </div>
    </div>

    <div class="map-stats-bar">
      <div class="stat-item">
        <span class="stat-value">{{ deliveryPoints.length }}</span>
        <span class="stat-label">任务</span>
      </div>
      <div class="stat-item">
        <span class="stat-value">{{ pendingCount }}</span>
        <span class="stat-label">待接单</span>
      </div>
      <div class="stat-item">
        <span class="stat-value">{{ inProgressCount }}</span>
        <span class="stat-label">进行中</span>
      </div>
      <div class="stat-item">
        <span class="stat-value">{{ locatedPoints.length }}</span>
        <span class="stat-label">已上图</span>
      </div>
    </div>

    <div class="delivery-list">
      <div class="list-header">
        <span class="header-title">配送任务列表</span>
        <span class="list-count">{{ deliveryPoints.length }} 个</span>
      </div>

      <Empty
        v-if="deliveryPoints.length === 0 && !loading"
        :description="taskError ? '任务加载失败' : '暂无配送任务'"
      />

      <Card
        v-for="point in deliveryPoints"
        :key="point.id"
        class="point-card"
        :class="{ active: activePointId === point.id }"
        @click="handlePointClick(point)"
      >
        <template #title>
          <div class="point-header">
            <span v-if="seqOf(point) !== null" class="point-seq">{{ seqOf(point) }}</span>
            <span class="point-no">{{ point.taskNo }}</span>
            <Tag :color="taskStatusOf(point.status).color">
              {{ taskStatusOf(point.status).label }}
            </Tag>
            <span v-if="!point.location" class="point-noloc">无坐标</span>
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
            <button
              v-if="point.location"
              type="button"
              class="action-btn"
              @click.stop="focusPoint(point)"
            >
              地图定位
            </button>
            <button
              type="button"
              class="action-btn primary"
              :class="{ disabled: !point.location }"
              :disabled="!point.location"
              @click.stop="handleNavigate(point)"
            >
              导航
            </button>
            <button type="button" class="action-btn" @click.stop="handlePointClick(point)">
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

.map-panel {
  position: relative;
  height: 46vh;
  min-height: 260px;
  max-height: 420px;
  background: #e9eef6;
  overflow: hidden;
}

.map-box {
  width: 100%;
  height: 100%;
}

.map-overlay {
  position: absolute;
  top: 10px;
  left: 10px;
  padding: 5px 10px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.95);
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.12);
  font-size: 11px;
  color: var(--text-3, #64748b);
  pointer-events: none;
}

.map-stats-bar {
  display: flex;
  align-items: center;
  justify-content: space-around;
  padding: 12px 8px;
  background: var(--surface, #fff);
  border-bottom: 1px solid var(--border-default, #eef2f7);

  .stat-item {
    display: flex;
    flex-direction: column;
    align-items: center;
    min-width: 56px;
  }

  .stat-value {
    font-size: 19px;
    font-weight: 600;
    color: var(--text-1, #0f172a);
    line-height: 1.2;
  }

  .stat-label {
    margin-top: 3px;
    font-size: 11px;
    color: var(--text-3, #64748b);
  }
}

.map-warn {
  position: absolute;
  left: 10px;
  right: 10px;
  bottom: 10px;
  padding: 6px 10px;
  border-radius: 8px;
  background: rgba(245, 158, 11, 0.95);
  color: #fff;
  font-size: 12px;
  line-height: 1.4;
  pointer-events: none;
}

.map-fallback {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 24px;
  text-align: center;
  background: linear-gradient(160deg, #f8fafc, #e9eef6);

  .fallback-icon {
    color: var(--brand-500, #2f6bff);
  }

  .fallback-title {
    margin-top: 10px;
    font-size: 15px;
    font-weight: 600;
    color: var(--text-1, #0f172a);
  }

  .fallback-desc {
    margin-top: 8px;
    max-width: 320px;
    font-size: 12px;
    line-height: 1.6;
    color: var(--text-3, #64748b);
  }

  .retry-btn {
    margin-top: 14px;
    padding: 6px 18px;
    font-size: 13px;
    color: #fff;
    background: var(--brand-500, #2f6bff);
    border: none;
    border-radius: 16px;
  }
}

.delivery-list {
  padding: 12px;

  .list-header {
    display: flex;
    align-items: baseline;
    justify-content: space-between;
    margin-bottom: 12px;

    .header-title {
      font-size: 16px;
      font-weight: 600;
      color: var(--text-1, #0f172a);
    }

    .list-count {
      font-size: 12px;
      color: var(--text-3, #64748b);
    }
  }
}

.point-card {
  margin-bottom: 12px;
  transition: box-shadow 0.2s ease;

  &.active {
    box-shadow: 0 0 0 2px var(--brand-500, #2f6bff);
  }

  .point-header {
    display: flex;
    align-items: center;
    gap: 8px;

    .point-seq {
      display: inline-flex;
      align-items: center;
      justify-content: center;
      width: 20px;
      height: 20px;
      border-radius: 50%;
      background: var(--brand-500, #2f6bff);
      color: #fff;
      font-size: 11px;
      font-weight: 600;
      flex: 0 0 auto;
    }

    .point-no {
      font-size: 14px;
      font-weight: 600;
    }

    .point-noloc {
      padding: 1px 6px;
      border-radius: 4px;
      background: #f1f5f9;
      color: var(--text-3, #64748b);
      font-size: 11px;
    }
  }

  .point-info {
    .info-row {
      display: flex;
      margin-top: 4px;

      .label {
        width: 50px;
        flex: 0 0 auto;
        color: var(--text-3, #64748b);
      }

      .value {
        color: var(--text-1, #0f172a);
        word-break: break-all;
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

      &.disabled {
        opacity: 0.45;
      }
    }
  }
}
</style>
