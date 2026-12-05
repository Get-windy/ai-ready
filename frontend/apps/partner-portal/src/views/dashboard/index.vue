<template>
  <div class="page">
    <div class="hero">
      <div>
        <div class="hero-eyebrow">PARTNER OVERVIEW</div>
        <h1 class="hero-title">{{ data?.partnerName || auth.partnerName }}</h1>
        <p class="hero-sub">
          {{ contractText }} · 结算方式 {{ data?.settlementCycle === 'QUARTERLY' ? '季结' : '月结' }}
        </p>
      </div>
      <router-link to="/materials">
        <a-button class="hero-btn" size="large">获取推广链接</a-button>
      </router-link>
    </div>

    <a-spin :spinning="loading">
      <div class="stat-grid">
        <div class="stat-card">
          <div class="stat-icon team"><TeamOutlined /></div>
          <div class="stat-body">
            <div class="stat-label">名下客户</div>
            <div class="stat-value">{{ data?.tenantCount ?? 0 }}<span class="unit">家</span></div>
            <div class="stat-foot">本月新增 {{ data?.newTenantsThisMonth ?? 0 }} 家</div>
          </div>
        </div>

        <div class="stat-card">
          <div class="stat-icon first"><GiftOutlined /></div>
          <div class="stat-body">
            <div class="stat-label">本年首年佣金</div>
            <div class="stat-value">¥{{ formatMoney(data?.firstYearCommissionThisYear) }}</div>
            <div class="stat-foot">按档位实收 50% 计</div>
          </div>
        </div>

        <div class="stat-card">
          <div class="stat-icon renewal"><SyncOutlined /></div>
          <div class="stat-body">
            <div class="stat-label">本年续费佣金</div>
            <div class="stat-value">¥{{ formatMoney(data?.renewalCommissionThisYear) }}</div>
            <div class="stat-foot">按续费实收 10% 计</div>
          </div>
        </div>

        <div class="stat-card">
          <div class="stat-icon pending"><ClockCircleOutlined /></div>
          <div class="stat-body">
            <div class="stat-label">待结算佣金</div>
            <div class="stat-value">¥{{ formatMoney(data?.unsettledCommission) }}</div>
            <div class="stat-foot">已结算 ¥{{ formatMoney(data?.paidCommission) }}</div>
          </div>
        </div>
      </div>

      <a-row :gutter="16" class="mt-16">
        <a-col :xs="24" :lg="14">
          <div class="panel panel-pad">
            <div class="panel-head">
              <div>
                <div class="panel-title">最近考核</div>
                <div class="panel-sub">季度目标与实际完成情况</div>
              </div>
              <router-link to="/assessments" class="link">查看全部</router-link>
            </div>

            <template v-if="assessment">
              <div class="assessment-top">
                <div>
                  <div class="period">{{ assessment.period }}</div>
                  <a-tag :color="resultMeta.color">{{ resultMeta.text }}</a-tag>
                </div>
                <div class="score">
                  <span class="score-value">{{ Number(assessment.score || 0).toFixed(1) }}</span>
                  <span class="score-unit">分</span>
                </div>
              </div>

              <div class="metric">
                <div class="metric-head">
                  <span>新增租户</span>
                  <span>{{ assessment.actualTenants || 0 }} / {{ assessment.targetTenants || 0 }}</span>
                </div>
                <a-progress
                  :percent="percent(assessment.actualTenants, assessment.targetTenants)"
                  :show-info="false"
                  stroke-color="#6366f1"
                />
              </div>

              <div class="metric">
                <div class="metric-head">
                  <span>实收金额</span>
                  <span>
                    ¥{{ formatMoney(assessment.actualRevenue) }} / ¥{{ formatMoney(assessment.targetRevenue) }}
                  </span>
                </div>
                <a-progress
                  :percent="percent(assessment.actualRevenue, assessment.targetRevenue)"
                  :show-info="false"
                  stroke-color="#8b5cf6"
                />
              </div>
            </template>
            <a-empty v-else description="暂无考核记录" />
          </div>
        </a-col>

        <a-col :xs="24" :lg="10">
          <div class="panel panel-pad guide">
            <div class="panel-title">做什么最有效</div>
            <div class="panel-sub">把专属链接发给目标企业，注册即自动归属</div>
            <div class="guide-list">
              <div class="guide-item">
                <span class="dot" />
                <div>
                  <div class="guide-name">首年租金分 50%</div>
                  <div class="guide-desc">客户首次购买档位，按含税实收计提</div>
                </div>
              </div>
              <div class="guide-item">
                <span class="dot" />
                <div>
                  <div class="guide-name">续费每年分 10%</div>
                  <div class="guide-desc">客户每年续费后自动入账，退款自动冲回</div>
                </div>
              </div>
              <div class="guide-item">
                <span class="dot" />
                <div>
                  <div class="guide-name">客户名称脱敏</div>
                  <div class="guide-desc">伙伴看不到客户业务数据，仅订阅与付款状态</div>
                </div>
              </div>
            </div>
            <router-link to="/materials">
              <a-button type="primary" block class="guide-btn">生成专属推广码</a-button>
            </router-link>
          </div>
        </a-col>
      </a-row>
    </a-spin>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  ClockCircleOutlined,
  GiftOutlined,
  SyncOutlined,
  TeamOutlined
} from '@ant-design/icons-vue'
import dayjs from 'dayjs'
import { partnerApi, formatMoney, ASSESSMENT_RESULT } from '@/api/partner'
import { useAuthStore } from '@/stores/auth'

defineOptions({ name: 'PartnerDashboard' })

const auth = useAuthStore()
const loading = ref(false)
const data = ref<any>(null)

const assessment = computed(() => data.value?.latestAssessment || null)

const resultMeta = computed(() => {
  const result = assessment.value?.result || 'PENDING'
  return ASSESSMENT_RESULT[result] || { text: result, color: 'default' }
})

const contractText = computed(() => {
  const end = data.value?.contractEnd
  if (!end) return '合同长期有效'
  const days = dayjs(end).diff(dayjs(), 'day')
  return days >= 0 ? `合同剩余 ${days} 天` : '合同已到期'
})

function percent(actual?: number, target?: number): number {
  if (!target || target <= 0) return 0
  return Math.min(100, Math.round(((actual || 0) / target) * 100))
}

async function load() {
  loading.value = true
  try {
    data.value = await partnerApi.dashboard()
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.hero {
  border-radius: 20px;
  padding: 26px 30px;
  color: #fff;
  background: linear-gradient(120deg, #312e81 0%, #4f46e5 45%, #7c3aed 100%);
  box-shadow: var(--shadow-md);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
}

.hero-eyebrow {
  font-size: 11px;
  letter-spacing: 0.18em;
  color: rgba(226, 232, 240, 0.7);
}

.hero-title {
  margin: 8px 0 6px;
  font-size: 26px;
  letter-spacing: -0.01em;
}

.hero-sub {
  margin: 0;
  font-size: 13px;
  color: rgba(226, 232, 240, 0.78);
}

.hero-btn {
  background: rgba(255, 255, 255, 0.14);
  border: 1px solid rgba(255, 255, 255, 0.32);
  color: #fff;
  border-radius: 10px;
}

.hero-btn:hover {
  background: rgba(255, 255, 255, 0.24) !important;
  border-color: rgba(255, 255, 255, 0.5) !important;
  color: #fff !important;
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
  margin-top: 18px;
}

.stat-card {
  background: #fff;
  border: 1px solid var(--border);
  border-radius: var(--radius);
  box-shadow: var(--shadow-sm);
  padding: 18px 18px 16px;
  display: flex;
  gap: 14px;
}

.stat-icon {
  width: 44px;
  height: 44px;
  border-radius: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 20px;
  flex: none;
}

.stat-icon.team {
  background: #eef2ff;
  color: #4f46e5;
}

.stat-icon.first {
  background: #fff7ed;
  color: #ea580c;
}

.stat-icon.renewal {
  background: #ecfdf5;
  color: #059669;
}

.stat-icon.pending {
  background: #eff6ff;
  color: #2563eb;
}

.stat-label {
  font-size: 12px;
  color: var(--text-3);
}

.stat-value {
  font-size: 23px;
  font-weight: 700;
  margin: 4px 0 2px;
  font-variant-numeric: tabular-nums;
}

.unit {
  font-size: 13px;
  font-weight: 500;
  color: var(--text-3);
  margin-left: 3px;
}

.stat-foot {
  font-size: 11px;
  color: var(--text-3);
}

.panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
}

.panel-title {
  font-size: 15px;
  font-weight: 700;
}

.panel-sub {
  font-size: 12px;
  color: var(--text-3);
  margin-top: 4px;
}

.link {
  font-size: 12px;
}

.assessment-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: 18px 0 14px;
}

.period {
  font-size: 18px;
  font-weight: 700;
  margin-bottom: 6px;
}

.score-value {
  font-size: 30px;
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

.guide-list {
  margin: 16px 0 18px;
  display: grid;
  gap: 14px;
}

.guide-item {
  display: flex;
  gap: 10px;
}

.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  margin-top: 6px;
  background: var(--brand-500);
  flex: none;
}

.guide-name {
  font-size: 13px;
  font-weight: 600;
}

.guide-desc {
  font-size: 12px;
  color: var(--text-3);
  margin-top: 2px;
  line-height: 1.6;
}

.guide-btn {
  border-radius: 10px;
  height: 40px;
}

@media (max-width: 1200px) {
  .stat-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 640px) {
  .stat-grid {
    grid-template-columns: 1fr;
  }

  .hero {
    flex-direction: column;
    align-items: flex-start;
  }
}
</style>
