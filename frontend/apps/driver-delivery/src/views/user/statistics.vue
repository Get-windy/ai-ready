<script setup lang="ts">
/**
 * 配送统计 —— 用真实 DMS 任务（status 5/6/7/8）在客户端聚合。
 *
 * 2026-11-15：删除 `/api/v1/delivery/statistics` 假接口与内置假数据。
 * 后端暂无司机维度统计端点，这里明确按「最近 500 单」聚合，不做全库承诺；
 * 用时/评分后端没有对应字段，页面不再展示。
 */
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { NavBar, Grid, GridItem, showLoadingToast, closeToast, showToast } from 'vant'
import { fetchMyTasks, type DmsTaskRow } from '@/api/dms'

const router = useRouter()

interface PeriodStat {
  deliveries: number
  completed: number
  failed: number
  income: number
  avgDistance: number
}

const emptyStat = (): PeriodStat => ({ deliveries: 0, completed: 0, failed: 0, income: 0, avgDistance: 0 })

const statistics = ref({
  today: emptyStat(),
  week: emptyStat(),
  month: emptyStat(),
  total: emptyStat()
})

const loading = ref(false)

const dayKey = (t: DmsTaskRow) =>
  String(t.completedTime || t.deliveryTime || '').slice(0, 10)

const aggregate = (records: DmsTaskRow[]): PeriodStat => {
  const stat = emptyStat()
  if (records.length === 0) return stat
  let distanceSum = 0
  let distanceCount = 0
  for (const t of records) {
    stat.deliveries++
    if (t.status === 5 || t.status === 6) {
      stat.completed++
      stat.income += Number(t.deliveryFee || 0)
    }
    if (t.status === 8) stat.failed++
    const d = Number(t.estimatedDistance)
    if (Number.isFinite(d) && d > 0) {
      distanceSum += d
      distanceCount++
    }
  }
  stat.avgDistance = distanceCount > 0 ? distanceSum / distanceCount : 0
  stat.income = Number(stat.income.toFixed(2))
  return stat
}

const loadStatistics = async () => {
  loading.value = true
  showLoadingToast({ message: '加载中...', forbidClick: true })
  try {
    const { records } = await fetchMyTasks({ statusList: '5,6,7,8', size: 500 })
    const now = new Date()
    const todayKey = now.toISOString().slice(0, 10)
    const weekStart = new Date(now)
    weekStart.setDate(now.getDate() - 6)
    const weekKey = weekStart.toISOString().slice(0, 10)
    const monthKey = `${todayKey.slice(0, 7)}-01`

    statistics.value = {
      today: aggregate(records.filter(t => dayKey(t) === todayKey)),
      week: aggregate(records.filter(t => dayKey(t) >= weekKey)),
      month: aggregate(records.filter(t => dayKey(t) >= monthKey)),
      total: aggregate(records),
    }
  } catch (e: any) {
    statistics.value = { today: emptyStat(), week: emptyStat(), month: emptyStat(), total: emptyStat() }
    showToast(e?.message || '加载配送统计失败')
  } finally {
    loading.value = false
    closeToast()
  }
}

onMounted(loadStatistics)

const formatDistance = (km: number) => {
  if (!Number.isFinite(km) || km <= 0) return '-'
  if (km < 1) return `${Math.round(km * 1000)}m`
  return `${km.toFixed(1)}km`
}

const goBack = () => {
  router.back()
}
</script>

<template>
  <div class="statistics-page">
    <NavBar 
      title="配送统计"
      left-arrow
      @click-left="goBack"
    />
    
    <div class="statistics-content">
      <div class="section">
        <div class="section-title">今日统计</div>
        <Grid :column-num="3" :border="false">
          <GridItem>
            <div class="stat-item">
              <div class="stat-value">{{ statistics.today.deliveries }}</div>
              <div class="stat-label">配送单数</div>
            </div>
          </GridItem>
          <GridItem>
            <div class="stat-item">
              <div class="stat-value success">{{ statistics.today.completed }}</div>
              <div class="stat-label">完成单数</div>
            </div>
          </GridItem>
          <GridItem>
            <div class="stat-item">
              <div class="stat-value danger">{{ statistics.today.failed }}</div>
              <div class="stat-label">失败单数</div>
            </div>
          </GridItem>
          <GridItem>
            <div class="stat-item">
              <div class="stat-value income">¥{{ statistics.today.income }}</div>
              <div class="stat-label">今日收入</div>
            </div>
          </GridItem>
          <GridItem>
            <div class="stat-item">
              <div class="stat-value">{{ formatDistance(statistics.today.avgDistance) }}</div>
              <div class="stat-label">平均里程</div>
            </div>
          </GridItem>
        </Grid>
      </div>
      
      <div class="section">
        <div class="section-title">本周统计</div>
        <Grid :column-num="3" :border="false">
          <GridItem>
            <div class="stat-item">
              <div class="stat-value">{{ statistics.week.deliveries }}</div>
              <div class="stat-label">配送单数</div>
            </div>
          </GridItem>
          <GridItem>
            <div class="stat-item">
              <div class="stat-value success">{{ statistics.week.completed }}</div>
              <div class="stat-label">完成单数</div>
            </div>
          </GridItem>
          <GridItem>
            <div class="stat-item">
              <div class="stat-value income">¥{{ statistics.week.income }}</div>
              <div class="stat-label">本周收入</div>
            </div>
          </GridItem>
        </Grid>
      </div>
      
      <div class="section">
        <div class="section-title">本月统计</div>
        <Grid :column-num="3" :border="false">
          <GridItem>
            <div class="stat-item">
              <div class="stat-value">{{ statistics.month.deliveries }}</div>
              <div class="stat-label">配送单数</div>
            </div>
          </GridItem>
          <GridItem>
            <div class="stat-item">
              <div class="stat-value success">{{ statistics.month.completed }}</div>
              <div class="stat-label">完成单数</div>
            </div>
          </GridItem>
          <GridItem>
            <div class="stat-item">
              <div class="stat-value income">¥{{ statistics.month.income }}</div>
              <div class="stat-label">本月收入</div>
            </div>
          </GridItem>
        </Grid>
      </div>
      
      <div class="section total">
        <div class="section-title">累计统计</div>
        <Grid :column-num="3" :border="false">
          <GridItem>
            <div class="stat-item">
              <div class="stat-value">{{ statistics.total.deliveries }}</div>
              <div class="stat-label">总配送单</div>
            </div>
          </GridItem>
          <GridItem>
            <div class="stat-item">
              <div class="stat-value income">¥{{ statistics.total.income }}</div>
              <div class="stat-label">总收入</div>
            </div>
          </GridItem>
          <GridItem>
            <div class="stat-item">
              <div class="stat-value rating">{{ formatDistance(statistics.total.avgDistance) }}</div>
              <div class="stat-label">平均里程</div>
            </div>
          </GridItem>
        </Grid>
      </div>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.statistics-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
}

.statistics-content {
  padding: 12px;
}

.section {
  margin-bottom: 16px;
  background: var(--surface, #fff);
  border-radius: 8px;
  padding: 12px;
  
  .section-title {
    font-size: 16px;
    font-weight: 600;
    color: var(--text-1, #0f172a);
    margin-bottom: 12px;
  }
  
  .stat-item {
    text-align: center;
    
    .stat-value {
      font-size: 20px;
      font-weight: 600;
      color: var(--text-1, #0f172a);
      
      &.success {
        color: var(--success-500, #16a34a);
      }
      
      &.danger {
        color: var(--danger-500, #e5484d);
      }
      
      &.income {
        color: var(--danger-500, #e5484d);
      }
      
      &.rating {
        color: var(--warning-500, #f59e0b);
      }
    }
    
    .stat-label {
      font-size: 12px;
      color: var(--text-3, #64748b);
      margin-top: 4px;
    }
  }
  
  &.total {
    background: linear-gradient(135deg, var(--warning-500, #f59e0b), #ffb6c1);
    
    .section-title {
      color: #fff;
    }
    
    .stat-item {
      .stat-value {
        color: #fff;
        
        &.income, &.rating {
          color: #fff;
        }
      }
      
      .stat-label {
        color: rgba(255, 255, 255, 0.8);
      }
    }
  }
}
</style>