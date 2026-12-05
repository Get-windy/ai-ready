<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">考核结果</h1>
        <p class="page-subtitle">平台按季度评估新增客户与实收完成率；连续不达标可能进入观察期或终止合作。</p>
      </div>
      <a-button :loading="loading" @click="load">刷新</a-button>
    </div>

    <a-spin :spinning="loading">
      <div v-if="records.length" class="card-grid">
        <div v-for="item in records" :key="item.id" class="assess-card panel">
          <div class="assess-head">
            <div>
              <div class="period">{{ item.period }}</div>
              <div class="range">{{ item.periodStart }} ~ {{ item.periodEnd }}</div>
            </div>
            <a-tag :color="resultMeta(item.result).color">{{ resultMeta(item.result).text }}</a-tag>
          </div>

          <div class="score-row">
            <span class="score">{{ Number(item.score || 0).toFixed(1) }}</span>
            <span class="score-unit">分</span>
          </div>

          <div class="metric">
            <div class="metric-head">
              <span>新增租户</span>
              <span>{{ item.actualTenants || 0 }} / {{ item.targetTenants || 0 }}</span>
            </div>
            <a-progress
              :percent="percent(item.actualTenants, item.targetTenants)"
              :show-info="false"
              stroke-color="#6366f1"
            />
          </div>

          <div class="metric">
            <div class="metric-head">
              <span>实收金额</span>
              <span>¥{{ formatMoney(item.actualRevenue) }} / ¥{{ formatMoney(item.targetRevenue) }}</span>
            </div>
            <a-progress
              :percent="percent(item.actualRevenue, item.targetRevenue)"
              :show-info="false"
              stroke-color="#8b5cf6"
            />
          </div>

          <div v-if="item.remark" class="remark">{{ item.remark }}</div>
        </div>
      </div>
      <a-empty v-else description="暂无考核记录" />
    </a-spin>

    <div v-if="total > query.size" class="pager">
      <a-pagination
        v-model:current="query.page"
        :page-size="query.size"
        :total="total"
        show-less-items
        @change="load"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { partnerApi, formatMoney, ASSESSMENT_RESULT } from '@/api/partner'

defineOptions({ name: 'PartnerAssessments' })

const loading = ref(false)
const records = ref<any[]>([])
const total = ref(0)
const query = reactive({ page: 1, size: 12 })

function resultMeta(result?: string) {
  return ASSESSMENT_RESULT[result || 'PENDING'] || { text: result || '-', color: 'default' }
}

function percent(actual?: number, target?: number): number {
  if (!target || target <= 0) return 0
  return Math.min(100, Math.round(((actual || 0) / target) * 100))
}

async function load() {
  loading.value = true
  try {
    const res: any = await partnerApi.assessments({ page: query.page, size: query.size })
    records.value = res?.records || []
    total.value = Number(res?.total || 0)
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.card-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px;
}

.assess-card {
  padding: 20px;
}

.assess-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
}

.period {
  font-size: 18px;
  font-weight: 700;
}

.range {
  font-size: 11px;
  color: var(--text-3);
  margin-top: 3px;
}

.score-row {
  margin: 14px 0 4px;
}

.score {
  font-size: 32px;
  font-weight: 800;
  color: var(--brand-600);
}

.score-unit {
  font-size: 12px;
  color: var(--text-3);
  margin-left: 4px;
}

.metric {
  margin-top: 14px;
}

.metric-head {
  display: flex;
  justify-content: space-between;
  font-size: 12px;
  color: var(--text-2);
  margin-bottom: 6px;
}

.remark {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px dashed var(--border);
  font-size: 12px;
  color: var(--text-3);
  line-height: 1.6;
}

.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 18px;
}

@media (max-width: 1200px) {
  .card-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 720px) {
  .card-grid {
    grid-template-columns: 1fr;
  }
}
</style>
